package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.delivery.DeliveryEconomicsService;
import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Stores generation jobs, versioned shapes and supervisor publications. Network calls stay outside
 * transactions.
 */
@Service
@RequiredArgsConstructor
public class ZoneGenerationService {
    private final JdbcTemplate jdbc;
    private final RoadTopologySettings settings;
    private final DeliveryEconomicsService economics;

    static final String BRANCH_INPUT =
            """
concat_ws('|', b.latitude, b.longitude, b.active, ?::text)
""";

    private static final String VALID_BRANCH =
            """
b.latitude BETWEEN -90 AND 90 AND b.longitude BETWEEN -180 AND 180
""";

    private static final String NORMALIZE =
            """
coalesce(ST_Multi(ST_CollectionExtract(ST_ReducePrecision(ST_MakeValid(ST_SetSRID(ST_GeomFromGeoJSON(?::text),4326)),0.0000001),3)),ST_GeomFromText('MULTIPOLYGON EMPTY',4326))
""";

    /** Claimed immutable input. The worker has no authority to publish it. */
    public record Job(
            long branch,
            UUID claim,
            String revision,
            TopologyRouting.Point origin,
            boolean forceReset,
            boolean liveRenewal) {}

    /** Independent, directional evidence bounded to nearby branch points. */
    public record Neighbor(long branch, TopologyRouting.Point origin, double metres) {}

    /** Route evidence keeps nulls when either direction is unavailable. */
    public record Pair(Neighbor neighbor, Double metres, Double seconds) {}

    /** Supervisor-configured tier switches apply immediately, including during generation. */
    public record Tier(boolean enabled, BigDecimal fee, BigDecimal minimum, TierBaseline expected) {
        public Tier(boolean enabled, BigDecimal fee, BigDecimal minimum) {
            this(enabled, fee, minimum, null);
        }
    }

    /** Snapshot of the settings and pricing mode shown when a tier edit started. */
    public record TierBaseline(
            boolean enabled,
            BigDecimal fee,
            BigDecimal minimum,
            String pricingMode,
            UUID publishedVersion,
            Long pricingRevision) {}

    /** Confirmation ties publication and rollback to the draft the supervisor reviewed. */
    public record Publication(UUID expectedDraft, boolean rollback) {}

    /** Separates the configured pilot mode from coverage currently eligible for checkout. */
    public Map<String, Object> status(long branch) {
        long started = MethodTiming.start(ZoneGenerationService.class, "status(long)");
        try {
            requireSchema();
            var rows =
                    jdbc.queryForList(
                            """
SELECT j.state, j.draft_id, j.published_id, j.updated_at, v.previous_id,
       extract(epoch FROM v.expires_at) * 1000 AS published_expires_at_ms,
       (d.id IS NOT NULL AND d.expires_at>now() AND d.input_revision=(%s)
         AND EXISTS(SELECT 1 FROM branch_zones z WHERE z.version_id=d.id AND z.source<>'FALLBACK_BUFFER'))
         AS draft_has_verified_geometry,
       coalesce(p.mode,'SHADOW') AS mode, coalesce(p.max_ride_mins,30) AS max_ride_mins,
       coalesce(p.pricing_mode,'STRICT_COST') AS pricing_mode, coalesce(p.pricing_revision,0) AS pricing_revision, p.operating_zone_id,
       CASE
           WHEN p.mode IS DISTINCT FROM 'PILOT' THEN 'REVIEW_ONLY'
           WHEN NOT (b.active AND b.operational) THEN 'BRANCH_CLOSED'
           WHEN EXISTS (SELECT 1 FROM delivery_checkout_pauses d WHERE d.branch_id=b.id AND d.paused)
             OR EXISTS (SELECT 1 FROM branch_order_acceptance_settings a WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
               THEN 'PAUSED'
           WHEN v.expires_at<=now() THEN 'EXPIRED'
           WHEN NOT ? OR v.id IS NULL OR v.input_revision IS DISTINCT FROM (%s) THEN 'UNVERIFIED'
           WHEN NOT EXISTS (
               SELECT 1 FROM branch_zones z
               LEFT JOIN branch_zone_tiers t ON t.branch_id=b.id AND t.tier=z.tier
               WHERE z.version_id=v.id AND z.source<>'FALLBACK_BUFFER' AND coalesce(t.enabled,true)
           ) THEN 'NO_ENABLED_TIERS'
           ELSE 'ACTIVE'
       END AS coverage_status
FROM branches b LEFT JOIN branch_zone_jobs j ON j.branch_id=b.id
LEFT JOIN branch_zone_versions v ON v.id=j.published_id
LEFT JOIN branch_zone_versions d ON d.id=j.draft_id
LEFT JOIN branch_zone_policy p ON p.branch_id=b.id WHERE b.id=?
"""
                                    .formatted(BRANCH_INPUT, BRANCH_INPUT),
                            settings.revision(),
                            settings.verified(),
                            settings.revision(),
                            branch);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var status = rows.getFirst();
            status.put("routing_configured", !settings.routingUrl().isBlank());
            status.put("routing_verified", settings.verified());
            return status;
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "status(long)");
        }
    }

    /**
     * Coalesces implicit branch changes and schedules expired coverage refresh without requiring an
     * Admin write.
     */
    @Transactional
    public void observe() {
        long started = MethodTiming.start(ZoneGenerationService.class, "observe()");
        try {
            boolean branchChanged =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS (
    SELECT 1 FROM branches b LEFT JOIN branch_zone_jobs j ON j.branch_id=b.id
    WHERE ((%s) OR j.branch_id IS NOT NULL)
    AND j.input_revision IS DISTINCT FROM (%s))
"""
                                            .formatted(VALID_BRANCH, BRANCH_INPUT),
                                    Boolean.class,
                                    settings.revision()));
            if (branchChanged) {
                // Branch moves share the publication lock so the graph is swapped as one version.
                jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
                int changed =
                        jdbc.update(
                                """
INSERT INTO branch_zone_jobs(branch_id,input_revision,state,due_at)
SELECT b.id, %s,'QUEUED',now()+interval '5 seconds'
FROM branches b WHERE (%s) OR EXISTS(SELECT 1 FROM branch_zone_jobs j WHERE j.branch_id=b.id)
ON CONFLICT (branch_id) DO UPDATE SET input_revision=excluded.input_revision,state='QUEUED',
  due_at=excluded.due_at, claim=NULL, lease_until=NULL, updated_at=now(),
  reset_overrides=false,live_renewal=false,renewal_due_at='-infinity'
WHERE branch_zone_jobs.input_revision IS DISTINCT FROM excluded.input_revision
"""
                                        .formatted(BRANCH_INPUT, VALID_BRANCH),
                                settings.revision());
                if (changed > 0) rebuildNetwork();
            }
            // Only the published version and the renewal retry deadline determine when a
            // pilot needs fresh evidence. Editing or resetting a draft never delays this scan.
            if (settings.verified()) {
                jdbc.update(
                        """
UPDATE branch_zone_jobs j SET state='QUEUED',due_at=now(),updated_at=now(),live_renewal=true
FROM branch_zone_versions live, branch_zone_policy p, branches b
WHERE live.id=j.published_id AND p.branch_id=j.branch_id AND b.id=j.branch_id
AND p.mode='PILOT' AND b.active AND j.state='READY'
AND live.input_revision=j.input_revision
AND live.expires_at<=now()+interval '1 hour' AND j.renewal_due_at<=now()
""");
            }
            jdbc.update(
                    """
UPDATE branch_zone_jobs j SET state='QUEUED',due_at=now(),updated_at=now(),live_renewal=false
FROM branch_zone_versions v, branches b
WHERE v.id=j.draft_id AND b.id=j.branch_id AND b.active
AND (j.published_id IS NULL OR NOT j.reset_overrides)
AND j.state='READY' AND (v.expires_at<=now()
    OR (NOT j.reset_overrides AND v.created_at<now()-interval '5 minutes'
        AND NOT EXISTS (SELECT 1 FROM branch_zones WHERE version_id=v.id AND source='AUTO_ISOCHRONE')))
""");
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "observe()");
        }
    }

    /**
     * Schedules one branch and records explicit resets, which take effect only on supervisor
     * publication.
     */
    @Transactional
    public void enqueue(long branch, boolean force, String actor) {
        long started =
                MethodTiming.start(ZoneGenerationService.class, "enqueue(long,boolean,String)");
        try {
            requireSchema();
            int changed =
                    jdbc.update(
                            """
INSERT INTO branch_zone_jobs(branch_id,input_revision,state,due_at,reset_overrides)
SELECT b.id,%s,'QUEUED',now()+interval '2 seconds',? FROM branches b WHERE b.id=?
ON CONFLICT (branch_id) DO UPDATE SET input_revision=excluded.input_revision,state='QUEUED',
    due_at=excluded.due_at,reset_overrides=excluded.reset_overrides,claim=NULL,lease_until=NULL,updated_at=now(),live_renewal=false
"""
                                    .formatted(BRANCH_INPUT),
                            settings.revision(),
                            force,
                            branch);
            if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            audit(branch, force ? "RESET_REQUESTED" : "REGENERATION_REQUESTED", actor, null);
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "enqueue(long,boolean,String)");
        }
    }

    /** Atomically borrows at most one job with a recoverable lease. */
    public Job claim() {
        long started = MethodTiming.start(ZoneGenerationService.class, "claim()");
        try {
            UUID claim = UUID.randomUUID();
            var claimed =
                    jdbc.query(
                            """
WITH next AS (
  SELECT j.branch_id FROM branch_zone_jobs j
  WHERE j.due_at<=now() AND (j.state='QUEUED' OR (j.state='RUNNING' AND j.lease_until<=now())
    OR j.state='UNAVAILABLE')
  ORDER BY j.due_at,j.branch_id LIMIT 1 FOR UPDATE SKIP LOCKED
)
UPDATE branch_zone_jobs j SET state='RUNNING', lease_until=now()+interval '4 minutes',
   claim=?,updated_at=now()
FROM next, branches b WHERE next.branch_id=j.branch_id AND b.id=j.branch_id
RETURNING j.branch_id,j.input_revision,b.latitude,b.longitude,
          b.active AND (%s) AS routable,j.reset_overrides,j.live_renewal
"""
                                    .formatted(VALID_BRANCH),
                            (rs, n) ->
                                    new Job(
                                            rs.getLong(1),
                                            claim,
                                            rs.getString(2),
                                            rs.getBoolean(5)
                                                    ? new TopologyRouting.Point(
                                                            rs.getDouble(3), rs.getDouble(4))
                                                    : null,
                                            rs.getBoolean(6),
                                            rs.getBoolean(7)),
                            claim);
            return claimed.isEmpty() ? null : claimed.getFirst();
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "claim()");
        }
    }

    /** Finds indexed candidate branch points within the two-wheeler pairing search envelope. */
    public List<Neighbor> neighbors(Job job) {
        long started = MethodTiming.start(ZoneGenerationService.class, "neighbors(Job)");
        try {
            return jdbc.query(
                    """
SELECT b.id,b.latitude,b.longitude,
       ST_Distance(ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326)::geography,p.g) AS metres
FROM branches b, (SELECT ST_SetSRID(ST_MakePoint(?,?),4326)::geography AS g) p
WHERE b.id<>? AND b.active AND (%s)
AND ST_DWithin(ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326)::geography,p.g,50000)
ORDER BY metres,b.id
"""
                            .formatted(VALID_BRANCH),
                    (rs, i) ->
                            new Neighbor(
                                    rs.getLong(1),
                                    new TopologyRouting.Point(rs.getDouble(2), rs.getDouble(3)),
                                    rs.getDouble(4)),
                    job.origin().longitude(),
                    job.origin().latitude(),
                    job.branch());
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "neighbors(Job)");
        }
    }

    /** Commits a complete draft only if its lease and branch snapshot are still current. */
    @Transactional
    public void finish(Job job, Map<Integer, String> contours, List<Pair> pairs) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class, "finish(Job,Map<Integer,String>,List<Pair>)");
        try {
            // Match publication's lock order before checking the claim or renewing coverage.
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            var jobs =
                    jdbc.queryForList(
                            """
SELECT j.draft_id,j.published_id FROM branch_zone_jobs j JOIN branches b ON b.id=j.branch_id
WHERE j.branch_id=? AND j.claim=? AND j.input_revision=(%s) FOR UPDATE OF j
"""
                                    .formatted(BRANCH_INPUT),
                            job.branch(),
                            job.claim(),
                            settings.revision());
            if (jobs.isEmpty()) return;
            if (job.origin() == null) {
                jdbc.update(
                        """
UPDATE branch_zone_jobs SET state='READY',draft_id=NULL,claim=NULL,lease_until=NULL,updated_at=now(),live_renewal=false
WHERE branch_id=?
""",
                        job.branch());
                return;
            }
            UUID published = (UUID) jobs.getFirst().get("published_id");
            UUID draft = (UUID) jobs.getFirst().get("draft_id");
            boolean resetDraft = job.forceReset() && !job.liveRenewal();
            boolean preserveResetDraft = job.forceReset() && job.liveRenewal();
            // Compare routing with published overrides only. A supervisor's unpublished border
            // belongs to the draft and cannot prevent equivalent live coverage from renewing.
            UUID basis =
                    published != null && !contours.isEmpty()
                            ? published
                            : (draft == null ? published : draft);
            boolean keepPublished =
                    contours.isEmpty()
                            && !resetDraft
                            && published != null
                            && Boolean.TRUE.equals(
                                    jdbc.queryForObject(
                                            """
SELECT EXISTS(SELECT 1 FROM branch_zone_versions
WHERE id=? AND input_revision=? AND expires_at>now())
""",
                                            Boolean.class,
                                            published,
                                            job.revision()));
            if (contours.isEmpty() && (job.liveRenewal() || keepPublished)) {
                defer(job);
                return;
            }
            if (!contours.isEmpty()
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT NOT ST_IsEmpty(%s) AND NOT ST_IsEmpty(%s) AND NOT ST_IsEmpty(%s)"
                                            .formatted(NORMALIZE, NORMALIZE, NORMALIZE),
                                    Boolean.class,
                                    contours.get(1),
                                    contours.get(2),
                                    contours.get(3)))) {
                throw new IllegalStateException("Routing must provide all three usable contours.");
            }
            // A disconnected or incorrectly centred provider result must never be published.
            // Preserve the existing live version while a corrected draft is generated.
            if (!contours.isEmpty()
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
WITH core AS (SELECT %s AS geom), point AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326) AS g)
SELECT ST_Covers(core.geom,point.g) OR (
 ST_DWithin(core.geom::geography,point.g::geography,%d)
 AND NOT EXISTS (SELECT 1 FROM ST_Dump(core.geom) AS part
                 WHERE ST_Covers(ST_MakePolygon(ST_ExteriorRing(part.geom)),point.g)))
FROM core CROSS JOIN point
"""
                                            .formatted(
                                                    NORMALIZE,
                                                    ValhallaTopologyRouting.MAX_ACCESS_METRES),
                                    Boolean.class,
                                    contours.get(1),
                                    job.origin().longitude(),
                                    job.origin().latitude())))
                throw new IllegalStateException(
                        "The generated core does not cover the branch origin.");
            UUID version = UUID.randomUUID();
            jdbc.update(
                    """
INSERT INTO branch_zone_versions(id,branch_id,origin,profile,input_revision,expires_at,previous_id)
VALUES (?,?,ST_SetSRID(ST_MakePoint(?,?),4326),?,?,now()+interval '24 hours',?)
""",
                    version,
                    job.branch(),
                    job.origin().longitude(),
                    job.origin().latitude(),
                    settings.revision(),
                    job.revision(),
                    published);
            for (int tier = 1; tier <= 3; tier++) {
                if (!resetDraft
                        && basis != null
                        && jdbc.update(
                                        """
INSERT INTO branch_zones(version_id,tier,source,geom)
SELECT ?,tier,source,geom FROM branch_zones WHERE version_id=? AND tier=? AND source='MANUAL_OVERRIDE'
""",
                                        version,
                                        basis,
                                        tier)
                                == 1) continue;
                if (contours.isEmpty()) {
                    int[] radii = {0, 3000, 6500, 10000};
                    jdbc.update(
                            """
WITH centre AS (SELECT origin::geography AS g FROM branch_zone_versions WHERE id=?),
rings AS (SELECT ST_ReducePrecision(ST_Buffer(g,?)::geometry,0.0000001) AS outer_shape,
                 ST_ReducePrecision(ST_Buffer(g,?)::geometry,0.0000001) AS inner_shape FROM centre)
INSERT INTO branch_zones(version_id,tier,source,geom)
SELECT ?,?,'FALLBACK_BUFFER',ST_Multi(ST_CollectionExtract(ST_Difference(outer_shape,inner_shape,0.0000001),3))
FROM rings
""",
                            version,
                            radii[tier],
                            radii[tier - 1],
                            version,
                            tier);
                } else {
                    // Generalized isochrones can cross. Give priority to every faster contour
                    // and take only points present in this provider contour for the slower tier.
                    jdbc.update(
                            """
WITH contour AS (SELECT %s AS g, %s AS faster_core, %s AS faster_extended),
ring AS (
    SELECT ST_Multi(ST_CollectionExtract(
        ST_Difference(g,ST_Union(faster_core,faster_extended,0.0000001),0.0000001),3)) AS g
    FROM contour
)
INSERT INTO branch_zones(version_id,tier,source,geom)
SELECT ?,?,'AUTO_ISOCHRONE',g FROM ring WHERE NOT ST_IsEmpty(g)
"""
                                    .formatted(NORMALIZE, NORMALIZE, NORMALIZE),
                            contours.get(tier),
                            tier > 1 ? contours.get(1) : null,
                            tier > 2 ? contours.get(2) : null,
                            version,
                            tier);
                }
            }
            for (Pair pair : pairs) {
                var other = pair.neighbor();
                jdbc.update(
                        """
INSERT INTO branch_zone_pair_evidence(version_id,other_branch,other_origin,straight_metres,road_metres,ride_seconds,measured_at)
VALUES (?,?,ST_SetSRID(ST_MakePoint(?,?),4326),?,?,?,CASE WHEN ?::double precision IS NULL THEN NULL ELSE now() END)
""",
                        version,
                        other.branch(),
                        other.origin().longitude(),
                        other.origin().latitude(),
                        other.metres(),
                        pair.metres(),
                        pair.seconds(),
                        pair.seconds());
            }
            boolean renewed =
                    published != null
                            && !resetDraft
                            && !contours.isEmpty()
                            && renewApprovedCoverage(job.branch(), published, version);
            UUID nextDraft = renewed ? published : version;
            if (preserveResetDraft) {
                nextDraft = draft;
            } else if (!resetDraft
                    && published != null
                    && draft != null
                    && !draft.equals(published)
                    && !contours.isEmpty()) {
                nextDraft = keepDraftOverrides(draft, version, nextDraft, renewed);
            }
            if (jdbc.queryForObject(
                            "SELECT count(*) FROM branch_zones WHERE version_id=?",
                            Integer.class,
                            preserveResetDraft ? version : nextDraft)
                    == 0)
                throw new IllegalStateException("Isochrone contours do not provide coverage.");
            jdbc.update(
                    """
UPDATE branch_zone_jobs SET state='READY',draft_id=?,claim=NULL,lease_until=NULL,updated_at=now(),
    renewal_due_at=CASE WHEN live_renewal THEN now()+interval '15 minutes' ELSE renewal_due_at END,
    live_renewal=false
WHERE branch_id=?
""",
                    nextDraft,
                    job.branch());
            if (renewed) {
                rebuildNetwork();
                audit(job.branch(), "COVERAGE_RENEWED", "topology-worker", published);
            }
        } finally {
            MethodTiming.finish(
                    started,
                    ZoneGenerationService.class,
                    "finish(Job,Map<Integer,String>,List<Pair>)");
        }
    }

    /**
     * Preserves the editable draft after a live renewal. If the draft is stale or the provider's
     * contours changed, carries its manual borders into the new draft after the live comparison.
     */
    private UUID keepDraftOverrides(UUID draft, UUID generated, UUID nextDraft, boolean renewed) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class, "keepDraftOverrides(UUID,UUID,UUID,boolean)");
        try {
            if (renewed
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS (
    SELECT 1 FROM branch_zone_versions pending, branch_zone_versions fresh
    WHERE pending.id=? AND fresh.id=? AND pending.expires_at>now()
      AND pending.input_revision=fresh.input_revision
      AND EXISTS (SELECT 1 FROM branch_zones z WHERE z.version_id=pending.id AND z.source='MANUAL_OVERRIDE')
)
""",
                                    Boolean.class,
                                    draft,
                                    generated))) return draft;
            int copied =
                    jdbc.update(
                            """
INSERT INTO branch_zones(version_id,tier,source,geom)
SELECT ?,tier,source,geom FROM branch_zones WHERE version_id=? AND source='MANUAL_OVERRIDE'
ON CONFLICT (version_id,tier) DO UPDATE SET source=excluded.source,geom=excluded.geom
""",
                            generated,
                            draft);
            return copied > 0 ? generated : nextDraft;
        } finally {
            MethodTiming.finish(
                    started,
                    ZoneGenerationService.class,
                    "keepDraftOverrides(UUID,UUID,UUID,boolean)");
        }
    }

    /**
     * Extends existing approval only when verified routing reproduces the same nonempty tiers. A
     * changed tier, boundary or override requires review. Keeping the published ID stable preserves
     * quotes prepared before renewal.
     */
    private boolean renewApprovedCoverage(long branch, UUID published, UUID generated) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class, "renewApprovedCoverage(long,UUID,UUID)");
        try {
            if (!settings.verified()) return false;
            int renewed =
                    jdbc.update(
                            """
UPDATE branch_zone_versions live SET expires_at=fresh.expires_at
FROM branch_zone_versions fresh, branch_zone_policy policy
WHERE live.id=? AND fresh.id=? AND policy.branch_id=? AND policy.mode='PILOT'
  AND live.branch_id=fresh.branch_id AND live.branch_id=policy.branch_id
  AND live.input_revision=fresh.input_revision AND live.expires_at<fresh.expires_at
  AND EXISTS (SELECT 1 FROM branch_zones WHERE version_id=fresh.id)
  AND NOT EXISTS (
    SELECT 1 FROM (SELECT * FROM branch_zones WHERE version_id=live.id) old
    FULL JOIN (SELECT * FROM branch_zones WHERE version_id=fresh.id) latest USING (tier)
    WHERE old.id IS NULL OR latest.id IS NULL OR old.source IS DISTINCT FROM latest.source
       OR latest.source='FALLBACK_BUFFER' OR NOT ST_Equals(old.geom,latest.geom)
  )
""",
                            published,
                            generated,
                            branch);
            if (renewed == 0) return false;
            jdbc.update("DELETE FROM branch_zone_pair_evidence WHERE version_id=?", published);
            jdbc.update(
                    """
INSERT INTO branch_zone_pair_evidence
SELECT ?,other_branch,other_origin,straight_metres,road_metres,ride_seconds,measured_at
FROM branch_zone_pair_evidence WHERE version_id=?
""",
                    published,
                    generated);
            return true;
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "renewApprovedCoverage(long,UUID,UUID)");
        }
    }

    /** A provider or geometry failure leaves the currently published coverage untouched. */
    public void defer(Job job) {
        long started = MethodTiming.start(ZoneGenerationService.class, "defer(Job)");
        try {
            jdbc.update(
                    """
UPDATE branch_zone_jobs
SET state=CASE WHEN live_renewal THEN 'READY' ELSE 'UNAVAILABLE' END,
    due_at=now()+interval '5 minutes',
    renewal_due_at=CASE WHEN live_renewal THEN now()+interval '5 minutes' ELSE renewal_due_at END,
    live_renewal=false,claim=NULL,lease_until=NULL,updated_at=now()
WHERE branch_id=? AND claim=?
""",
                    job.branch(),
                    job.claim());
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "defer(Job)");
        }
    }

    /** Copies the last draft to a new version and substitutes validated, user-drawn geometry. */
    @Transactional
    public UUID override(long branch, int tier, String geoJson, UUID expected, String actor) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class, "override(long,int,String,UUID,String)");
        try {
            requireSchema();
            if (tier < 1 || tier > 3 || geoJson.length() > 100_000)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Invalid tier or polygon size.");
            UUID version = UUID.randomUUID();
            var rows =
                    jdbc.queryForList(
                            """
SELECT j.published_id FROM branch_zone_jobs j JOIN branch_zone_versions v ON v.id=j.draft_id
JOIN branches b ON b.id=j.branch_id
WHERE j.branch_id=? AND j.draft_id=? AND v.input_revision=(%s) AND v.expires_at>now()
FOR UPDATE OF j
"""
                                    .formatted(BRANCH_INPUT),
                            branch,
                            expected,
                            settings.revision());
            if (rows.isEmpty())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Reload the current draft.");
            jdbc.update(
                    """
INSERT INTO branch_zone_versions(id,branch_id,origin,profile,input_revision,expires_at,previous_id)
SELECT ?,branch_id,origin,profile,input_revision,expires_at,? FROM branch_zone_versions WHERE id=?
""",
                    version,
                    rows.getFirst().get("published_id"),
                    expected);
            try {
                int count =
                        jdbc.update(
                                """
WITH input AS (SELECT ST_SetSRID(ST_GeomFromGeoJSON(?::text),4326) AS g)
INSERT INTO branch_zones(version_id,tier,source,geom)
SELECT ?,?,'MANUAL_OVERRIDE',ST_Multi(ST_ReducePrecision(g,0.0000001))
FROM input WHERE GeometryType(g) IN ('POLYGON','MULTIPOLYGON') AND NOT ST_IsEmpty(g)
AND ST_IsValid(g) AND ST_NPoints(g)<=2000
AND ST_XMin(g)>=-180 AND ST_XMax(g)<=180 AND ST_YMin(g)>=-90 AND ST_YMax(g)<=90
""",
                                geoJson,
                                version,
                                tier);
                if (count != 1)
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "Draw a valid polygon with at most 2,000 points.");
            } catch (org.springframework.dao.DataAccessException invalid) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Draw a valid GeoJSON area without crossing edges.");
            }
            jdbc.update(
                    """
                    INSERT INTO branch_zones(version_id,tier,source,geom)
                    SELECT ?,tier,source,geom FROM branch_zones WHERE version_id=? AND tier<>?
                    """,
                    version,
                    expected,
                    tier);
            jdbc.update(
                    """
INSERT INTO branch_zone_pair_evidence
SELECT ?,other_branch,other_origin,straight_metres,road_metres,ride_seconds,measured_at
FROM branch_zone_pair_evidence WHERE version_id=?
""",
                    version,
                    expected);
            jdbc.update(
                    """
UPDATE branch_zone_jobs SET draft_id=?,state='READY',claim=NULL,lease_until=NULL,updated_at=now(),live_renewal=false
WHERE branch_id=?
""",
                    version,
                    branch);
            audit(branch, "OVERRIDE_DRAFT", actor, version);
            return version;
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "override(long,int,String,UUID,String)");
        }
    }

    /**
     * Publishes a reviewed draft or reinstates its predecessor, rebuilding the graph in the same
     * transaction.
     */
    @Transactional
    public UUID publish(long branch, Publication command, String actor) {
        long started =
                MethodTiming.start(ZoneGenerationService.class, "publish(long,Publication,String)");
        try {
            requireSchema();
            if (!command.rollback() && !settings.verified())
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Verify the road routing profile before publishing.");
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            var rows =
                    jdbc.queryForList(
                            """
                            SELECT j.draft_id,j.published_id,p.previous_id FROM branch_zone_jobs j
                            LEFT JOIN branch_zone_versions p ON p.id=j.published_id
                            WHERE j.branch_id=? FOR UPDATE OF j
                            """,
                            branch);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var row = rows.getFirst();
            UUID reviewed = (UUID) row.get(command.rollback() ? "published_id" : "draft_id");
            UUID target = command.rollback() ? (UUID) row.get("previous_id") : reviewed;
            if (reviewed == null || !reviewed.equals(command.expectedDraft()) || target == null)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Reload the version before publishing.");
            int changed =
                    jdbc.update(
                            """
UPDATE branch_zone_jobs j SET published_id=?,reset_overrides=false,updated_at=now(),
    state=CASE WHEN j.live_renewal THEN 'READY' ELSE j.state END,
    claim=CASE WHEN j.live_renewal THEN NULL ELSE j.claim END,
    lease_until=CASE WHEN j.live_renewal THEN NULL ELSE j.lease_until END,
    live_renewal=false,renewal_due_at='-infinity'
FROM branch_zone_versions v JOIN branches b ON b.id=v.branch_id
WHERE v.id=? AND j.branch_id=b.id AND b.id=? AND b.active AND b.operational
AND v.input_revision=(%s) AND v.expires_at>now()
AND EXISTS(SELECT 1 FROM branch_zones z WHERE z.version_id=v.id AND z.source<>'FALLBACK_BUFFER')
"""
                                    .formatted(BRANCH_INPUT),
                            target,
                            target,
                            branch,
                            settings.revision());
            if (changed != 1)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "The version expired, the branch changed, or coverage is unverified.");
            jdbc.update(
                    """
INSERT INTO branch_zone_policy(branch_id,pricing_revision) VALUES (?,1)
ON CONFLICT(branch_id) DO UPDATE SET pricing_revision=branch_zone_policy.pricing_revision+1
""",
                    branch);
            rebuildNetwork();
            audit(
                    branch,
                    command.rollback() ? "COVERAGE_ROLLED_BACK" : "COVERAGE_PUBLISHED",
                    actor,
                    target);
            return target;
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "publish(long,Publication,String)");
        }
    }

    /** Replaces partitions and links within the caller's advisory-locked transaction. */
    private void rebuildNetwork() {
        long started = MethodTiming.start(ZoneGenerationService.class, "rebuildNetwork()");
        try {
            jdbc.query("SELECT rebuild_delivery_zone_partitions()", rs -> {});
            jdbc.update("DELETE FROM branch_pairs");
            jdbc.update(
                    """
INSERT INTO branch_pairs(branch_a,branch_b,straight_metres,road_metres,ride_seconds,paired,verified_at)
SELECT DISTINCT ON (least(j.branch_id,e.other_branch),greatest(j.branch_id,e.other_branch))
 least(j.branch_id,e.other_branch),greatest(j.branch_id,e.other_branch),
 e.straight_metres,e.road_metres,e.ride_seconds,
 e.straight_metres<=12000 OR coalesce(e.ride_seconds<=900,false),e.measured_at
FROM branch_zone_pair_evidence e JOIN branch_zone_jobs j ON j.published_id=e.version_id
JOIN branch_zone_versions v ON v.id=e.version_id
JOIN branches a ON a.id=j.branch_id AND a.active
JOIN branches b ON b.id=e.other_branch AND b.active
WHERE v.input_revision=j.input_revision AND v.expires_at>now()
  AND v.origin=ST_SetSRID(ST_MakePoint(a.longitude,a.latitude),4326)
  AND e.other_origin=ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326)
ORDER BY least(j.branch_id,e.other_branch),greatest(j.branch_id,e.other_branch),e.measured_at DESC NULLS LAST
""");
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "rebuildNetwork()");
        }
    }

    /** Applies rain/rush-hour switches without making a new geometry version. */
    @Transactional
    public void tier(long branch, int tier, Tier input, String actor, boolean owner) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class, "tier(long,int,Tier,String,boolean)");
        try {
            requireSchema();
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            if (tier < 1
                    || tier > 3
                    || input == null
                    || input.fee() == null
                    || input.minimum() == null
                    || input.fee().signum() < 0
                    || input.minimum().signum() < 0
                    || input.fee().compareTo(new BigDecimal("100000")) > 0
                    || input.minimum().compareTo(new BigDecimal("100000")) > 0
                    || input.fee().scale() > 2
                    || input.minimum().scale() > 2)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a valid tier, fee and minimum.");
            var current =
                    jdbc.queryForObject(
                            """
SELECT coalesce(t.enabled,true),coalesce(t.fee,0),coalesce(t.min_order,0),
       coalesce(p.pricing_mode,'STRICT_COST'),j.published_id,coalesce(p.pricing_revision,0)
FROM branches b LEFT JOIN branch_zone_policy p ON p.branch_id=b.id
LEFT JOIN branch_zone_jobs j ON j.branch_id=b.id
LEFT JOIN branch_zone_tiers t ON t.branch_id=b.id AND t.tier=?
WHERE b.id=?
""",
                            (rs, n) ->
                                    new TierBaseline(
                                            rs.getBoolean(1),
                                            rs.getBigDecimal(2),
                                            rs.getBigDecimal(3),
                                            rs.getString(4),
                                            rs.getObject(5, UUID.class),
                                            rs.getLong(6)),
                            tier,
                            branch);
            boolean fixed = "PUBLISHED_TIER".equals(current.pricingMode());
            // Fixed pricing must not be changed by a manager or a stale form, even in shadow mode.
            if (fixed
                    && !owner
                    && (input.fee().compareTo(current.fee()) != 0
                            || input.minimum().compareTo(current.minimum()) != 0))
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN,
                        "Only the owner can edit approved fees and minimums.");
            var expected = input.expected();
            if (expected == null
                    || current.publishedVersion() == null
                    || !current.publishedVersion().equals(expected.publishedVersion())
                    || !current.pricingRevision().equals(expected.pricingRevision())
                    || expected.enabled() != current.enabled()
                    || expected.fee() == null
                    || expected.minimum() == null
                    || expected.fee().compareTo(current.fee()) != 0
                    || expected.minimum().compareTo(current.minimum()) != 0
                    || !current.pricingMode().equals(expected.pricingMode()))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Tier settings changed. Refresh and review again.");
            var surcharge = DeliveryEconomicsService.branchSurcharge(jdbc, branch);
            if (!fixed
                    && input.enabled()
                    && "PILOT".equals(status(branch).get("mode"))
                    && "READY".equals(economics.configurationStatus(surcharge))
                    && (!current.enabled() || input.fee().compareTo(current.fee()) > 0)
                    && !economics.strictTierFeeCompatible(input.fee(), surcharge))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "The fee exceeds strict pricing limits. Review costs or approve published"
                                + " tier pricing first.");
            jdbc.update(
                    """
INSERT INTO branch_zone_tiers(branch_id,tier,enabled,fee,min_order) VALUES (?,?,?,?,?)
ON CONFLICT(branch_id,tier) DO UPDATE SET enabled=excluded.enabled,fee=excluded.fee,min_order=excluded.min_order
""",
                    branch,
                    tier,
                    input.enabled(),
                    input.fee(),
                    input.minimum());
            jdbc.update(
                    """
UPDATE branch_zone_jobs SET state='QUEUED',claim=NULL,lease_until=NULL,due_at=now()+interval '5 seconds'
WHERE branch_id=? AND state='RUNNING'
""",
                    branch);
            jdbc.update(
                    """
INSERT INTO branch_zone_policy(branch_id,pricing_revision) VALUES (?,1)
ON CONFLICT(branch_id) DO UPDATE SET pricing_revision=branch_zone_policy.pricing_revision+1
""",
                    branch);
            audit(branch, "TIER_" + tier + "_UPDATED", actor, null);
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "tier(long,int,Tier,String,boolean)");
        }
    }

    /**
     * Opts a reviewed branch into routed checkout or switches it back to shadow without editing
     * accepted orders.
     */
    @Transactional
    public void rollout(
            long branch,
            boolean pilot,
            int rideMins,
            String actor,
            Long expectedRevision,
            UUID expectedPublished,
            Long requestedOperatingZone) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class,
                        "rollout(long,boolean,int,String,Long,UUID,Long)");
        try {
            requireSchema();
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            var current = status(branch);
            if (expectedRevision == null
                    || expectedRevision != ((Number) current.get("pricing_revision")).longValue()
                    || !java.util.Objects.equals(expectedPublished, current.get("published_id")))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Checkout settings changed. Refresh and review again.");
            if (rideMins < 1 || rideMins > 30)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "The ride cap must be between 1 and 30 minutes.");
            if (pilot
                    && (!settings.verified()
                            || !Boolean.TRUE.equals(
                                    jdbc.queryForObject(
                                            """
SELECT EXISTS(SELECT 1 FROM branch_zone_jobs j JOIN branch_zone_versions v ON v.id=j.published_id
JOIN branches b ON b.id=j.branch_id
WHERE j.branch_id=? AND v.input_revision=(%s) AND v.expires_at>now()
  AND b.active AND b.operational)
"""
                                                    .formatted(BRANCH_INPUT),
                                            Boolean.class,
                                            branch,
                                            settings.revision()))))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Publish current coverage and verify the routing profile first.");
            Long operatingZone =
                    requestedOperatingZone == null
                            ? (Long) current.get("operating_zone_id")
                            : requestedOperatingZone == 0 ? null : requestedOperatingZone;
            if (operatingZone != null
                    && (pilot
                            || !java.util.Objects.equals(
                                    operatingZone, current.get("operating_zone_id")))
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_zones WHERE id=?"
                                            + " AND branch_id=? AND active)",
                                    Boolean.class,
                                    operatingZone,
                                    branch)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Choose an active operating zone for this branch.");
            jdbc.update(
                    """
INSERT INTO branch_zone_policy(branch_id,mode,max_ride_mins,pricing_revision,operating_zone_id)
VALUES (?,?,?,1,?)
ON CONFLICT(branch_id) DO UPDATE SET mode=excluded.mode,max_ride_mins=excluded.max_ride_mins,
pricing_revision=branch_zone_policy.pricing_revision+1,operating_zone_id=excluded.operating_zone_id
""",
                    branch,
                    pilot ? "PILOT" : "SHADOW",
                    rideMins,
                    operatingZone);
            audit(branch, pilot ? "PILOT_ENABLED" : "SWITCHBACK", actor, null);
        } finally {
            MethodTiming.finish(
                    started,
                    ZoneGenerationService.class,
                    "rollout(long,boolean,int,String,Long,UUID,Long)");
        }
    }

    /** The exact enabled state, fee and minimum an owner reviewed for one tier. */
    public record ReviewedTier(int tier, boolean enabled, BigDecimal fee, BigDecimal minimum) {}

    /** Owner reviews the saved prices and may replace them atomically when approving fixed fees. */
    public record PricingPolicy(
            String mode,
            List<ReviewedTier> tiers,
            Long expectedRevision,
            List<ReviewedTier> replacementTiers) {
        public PricingPolicy(String mode, List<ReviewedTier> tiers, Long expectedRevision) {
            this(mode, tiers, expectedRevision, null);
        }
    }

    /** Owner approval is bound to the actual saved tier prices, under the same lock as checkout. */
    @Transactional
    public void pricing(long branch, PricingPolicy input, String actor) {
        long started =
                MethodTiming.start(
                        ZoneGenerationService.class, "pricing(long,PricingPolicy,String)");
        try {
            requireSchema();
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            if (input == null
                    || input.mode() == null
                    || !List.of("STRICT_COST", "PUBLISHED_TIER").contains(input.mode()))
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a pricing policy.");
            var current = status(branch);
            if (input.expectedRevision() == null
                    || input.expectedRevision()
                            != ((Number) current.get("pricing_revision")).longValue())
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Pricing settings changed. Refresh and review again.");
            if ("STRICT_COST".equals(input.mode())) {
                if (input.replacementTiers() != null)
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "Restore strict pricing without editing fees.");
                if (!"READY"
                                .equals(
                                        economics.configurationStatus(
                                                DeliveryEconomicsService.branchSurcharge(
                                                        jdbc, branch)))
                        || !economics.strictTierFeeCompatible(
                                BigDecimal.ZERO,
                                DeliveryEconomicsService.branchSurcharge(jdbc, branch))
                        || !incompatibleStrictTiers(branch).isEmpty())
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Strict pricing is not ready. Review cost inputs and enabled tier"
                                    + " fees.");
            }
            if ("PUBLISHED_TIER".equals(input.mode())) {
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS (SELECT 1 FROM branch_zone_policy p JOIN branch_zone_jobs j ON j.branch_id=p.branch_id
 WHERE p.branch_id=? AND p.mode='PILOT' AND j.published_id IS NOT NULL)
""",
                                Boolean.class,
                                branch)))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Publish coverage and enable road-based checkout first.");
                var tiers =
                        jdbc.query(
                                """
SELECT slot.tier,coalesce(t.enabled,true),coalesce(t.fee,0),coalesce(t.min_order,0)
FROM generate_series(1,3) AS slot(tier)
LEFT JOIN branch_zone_tiers t ON t.branch_id=? AND t.tier=slot.tier ORDER BY slot.tier
""",
                                (rs, n) ->
                                        new ReviewedTier(
                                                rs.getInt(1),
                                                rs.getBoolean(2),
                                                rs.getBigDecimal(3),
                                                rs.getBigDecimal(4)),
                                branch);
                if (input.tiers() == null
                        || input.tiers().size() != tiers.size()
                        || tiers.stream()
                                .anyMatch(
                                        t ->
                                                input.tiers().stream()
                                                        .noneMatch(
                                                                r ->
                                                                        r != null
                                                                                && r.tier()
                                                                                        == t.tier()
                                                                                && r.enabled()
                                                                                        == t
                                                                                                .enabled()
                                                                                && r.fee() != null
                                                                                && r.minimum()
                                                                                        != null
                                                                                && r.fee()
                                                                                                .compareTo(
                                                                                                        t
                                                                                                                .fee())
                                                                                        == 0
                                                                                && r.minimum()
                                                                                                .compareTo(
                                                                                                        t
                                                                                                                .minimum())
                                                                                        == 0)))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Tier prices changed. Review the saved prices again.");
                if (input.replacementTiers() != null) {
                    var replacements = input.replacementTiers();
                    if (replacements.size() != tiers.size())
                        throw new ResponseStatusException(
                                HttpStatus.BAD_REQUEST, "Enter prices for every tier.");
                    for (var saved : tiers) {
                        var matching =
                                replacements.stream()
                                        .filter(r -> r != null && r.tier() == saved.tier())
                                        .toList();
                        if (matching.size() != 1
                                || matching.getFirst().enabled() != saved.enabled()
                                || !validTierPrice(matching.getFirst().fee())
                                || !validTierPrice(matching.getFirst().minimum()))
                            throw new ResponseStatusException(
                                    HttpStatus.BAD_REQUEST, "Enter valid fees and minimums.");
                    }
                    for (var tier : replacements)
                        jdbc.update(
                                """
INSERT INTO branch_zone_tiers(branch_id,tier,enabled,fee,min_order) VALUES (?,?,?,?,?)
ON CONFLICT(branch_id,tier) DO UPDATE SET fee=excluded.fee,min_order=excluded.min_order
""",
                                branch,
                                tier.tier(),
                                tier.enabled(),
                                tier.fee(),
                                tier.minimum());
                    jdbc.update(
                            """
UPDATE branch_zone_jobs SET state='QUEUED',claim=NULL,lease_until=NULL,due_at=now()+interval '5 seconds'
WHERE branch_id=? AND state='RUNNING'
""",
                            branch);
                }
            }
            jdbc.update(
                    """
INSERT INTO branch_zone_policy(branch_id,pricing_mode,pricing_revision) VALUES (?,?,1)
ON CONFLICT(branch_id) DO UPDATE SET pricing_mode=excluded.pricing_mode,pricing_revision=branch_zone_policy.pricing_revision+1
""",
                    branch,
                    input.mode());
            audit(branch, "PRICING_" + input.mode(), actor, null);
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "pricing(long,PricingPolicy,String)");
        }
    }

    /** Checks currency input without imposing the strict-cost fee cap on approved fixed prices. */
    private static boolean validTierPrice(BigDecimal amount) {
        long started =
                MethodTiming.start(ZoneGenerationService.class, "validTierPrice(BigDecimal)");
        try {
            return amount != null
                    && amount.signum() >= 0
                    && amount.scale() <= 2
                    && amount.compareTo(new BigDecimal("100000")) <= 0;
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "validTierPrice(BigDecimal)");
        }
    }

    /** Lists enabled published tiers whose fees cannot satisfy strict pricing. */
    public List<Integer> incompatibleStrictTiers(long branch) {
        long started =
                MethodTiming.start(ZoneGenerationService.class, "incompatibleStrictTiers(long)");
        try {
            return jdbc
                    .queryForList(
                            """
SELECT DISTINCT z.tier,coalesce(t.fee,0) AS fee
FROM branch_zone_jobs j JOIN branch_zones z ON z.version_id=j.published_id
LEFT JOIN branch_zone_tiers t ON t.branch_id=j.branch_id AND t.tier=z.tier
WHERE j.branch_id=? AND z.source<>'FALLBACK_BUFFER' AND coalesce(t.enabled,true)
ORDER BY z.tier
""",
                            branch)
                    .stream()
                    .filter(
                            t ->
                                    !economics.strictTierFeeCompatible(
                                            (BigDecimal) t.get("fee"),
                                            DeliveryEconomicsService.branchSurcharge(jdbc, branch)))
                    .map(t -> ((Number) t.get("tier")).intValue())
                    .toList();
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "incompatibleStrictTiers(long)");
        }
    }

    /** Rejects spatial operations until the opt-in schema has finished migrating. */
    public void requireSchema() {
        long started = MethodTiming.start(ZoneGenerationService.class, "requireSchema()");
        try {
            if (!settings.ready())
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Spatial delivery is disabled.");
        } finally {
            MethodTiming.finish(started, ZoneGenerationService.class, "requireSchema()");
        }
    }

    /** Records who requested changes to coverage and rollout. */
    private void audit(long branch, String action, String actor, UUID version) {
        long started =
                MethodTiming.start(ZoneGenerationService.class, "audit(long,String,String,UUID)");
        try {
            jdbc.update(
                    "INSERT INTO branch_zone_audit(branch_id,action,actor,version_id) VALUES"
                            + " (?,?,?,?)",
                    branch,
                    action,
                    actor,
                    version);
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationService.class, "audit(long,String,String,UUID)");
        }
    }
}
