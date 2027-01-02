package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.DeliveryCapacityService;
import com.gokulsweets.restaurant.delivery.DeliveryEconomicsService;
import com.gokulsweets.restaurant.delivery.RoadDeliveryRecommendation;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Branch-authorized administration and an advisory public coverage check. */
@RestController
@RequiredArgsConstructor
public class RoadTopologyController {
    private static final String ADMIN = "/api/admin/branches/{branch}/zones";
    private final ZoneGenerationService generation;
    private final ZoneLookupService lookup;
    private final StaffAuthorizationService staff;
    private final JdbcTemplate jdbc;
    private final RoadDeliveryRecommendation recommendation;
    private final DeliveryEconomicsService economics;
    private final EnhancementProperties flags;

    /** Supports branch-authorized shadow comparisons without modifying checkout. */
    @PostMapping(ADMIN + "/compare")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public RoadDeliveryRecommendation.MapComparison compare(
            @PathVariable long branch,
            @Valid @RequestBody DeliveryCapacityService.QuoteRequest request) {
        long started =
                MethodTiming.start(
                        RoadTopologyController.class,
                        "compare(long,DeliveryCapacityService.QuoteRequest)");
        try {
            staff.requireBranchAccess(branch);
            generation.requireSchema();
            if (branch != request.branchId())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            return recommendation.compare(request);
        } finally {
            MethodTiming.finish(
                    started,
                    RoadTopologyController.class,
                    "compare(long,DeliveryCapacityService.QuoteRequest)");
        }
    }

    /** Returns the requested branch's current generation and publication state. */
    @GetMapping(ADMIN + "/generation")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public Map<String, Object> status(@PathVariable long branch) {
        long started = MethodTiming.start(RoadTopologyController.class, "status(long)");
        try {
            staff.requireBranchAccess(branch);
            var value = generation.status(branch);
            value.putAll(
                    lookup.recentRouteHealth(
                            branch, value.get("published_id"), value.get("coverage_status")));
            value.put(
                    "tiers",
                    jdbc.queryForList(
                            """
SELECT slot.tier,coalesce(t.enabled,true) AS enabled,coalesce(t.fee,0) AS fee,
       coalesce(t.min_order,0) AS minimum,z.id AS zone_id
FROM generate_series(1,3) AS slot(tier)
LEFT JOIN branch_zone_tiers t ON t.branch_id=? AND t.tier=slot.tier
LEFT JOIN LATERAL (
 SELECT id FROM branch_zones WHERE version_id=?::uuid AND tier=slot.tier ORDER BY id LIMIT 1
) z ON true
ORDER BY slot.tier
""",
                            branch,
                            value.get("published_id")));
            var surcharge = DeliveryEconomicsService.branchSurcharge(jdbc, branch);
            String costStatus = economics.configurationStatus(surcharge);
            boolean pilot = "PILOT".equals(value.get("mode"));
            boolean fixed = "PUBLISHED_TIER".equals(value.get("pricing_mode")) && pilot;
            boolean boundaryRequired = pilot || flags.isDeliveryAddressBoundaries();
            value.put("boundary_required", boundaryRequired);
            value.put(
                    "operating_zones",
                    jdbc.queryForList(
                            "SELECT id, locality_key, postal_code FROM delivery_zones"
                                    + " WHERE branch_id=? AND active ORDER BY locality_key,id",
                            branch));
            Long operatingZone = pilot ? (Long) value.get("operating_zone_id") : null;
            value.put("cost_status", costStatus);
            value.put("cost_snapshot_status", economics.costSnapshotStatus());
            boolean pricingReady =
                    flags.isDeliveryEconomics() ? fixed || "READY".equals(costStatus) : !pilot;
            List<Integer> incompatibleTiers = List.of();
            if ("READY".equals(costStatus)) {
                var publishedTiers =
                        jdbc.queryForList(
                                """
SELECT DISTINCT z.tier,coalesce(t.fee,0) AS fee
FROM branch_zone_jobs j JOIN branch_zones z ON z.version_id=j.published_id
LEFT JOIN branch_zone_tiers t ON t.branch_id=j.branch_id AND t.tier=z.tier
WHERE j.branch_id=? AND z.source<>'FALLBACK_BUFFER' AND coalesce(t.enabled,true)
ORDER BY z.tier
""",
                                branch);
                incompatibleTiers =
                        publishedTiers.stream()
                                .filter(
                                        t ->
                                                !economics.strictTierFeeCompatible(
                                                        (java.math.BigDecimal) t.get("fee"),
                                                        surcharge))
                                .map(t -> ((Number) t.get("tier")).intValue())
                                .toList();
                if (pilot && !fixed)
                    pricingReady =
                            incompatibleTiers.isEmpty()
                                    || incompatibleTiers.size() < publishedTiers.size();
            }
            value.put(
                    "strict_restore_ready",
                    "READY".equals(costStatus)
                            && economics.strictTierFeeCompatible(
                                    java.math.BigDecimal.ZERO, surcharge)
                            && incompatibleTiers.isEmpty());
            value.put("pricing_ready", pricingReady);
            value.put(
                    "incompatible_pricing_tiers", pilot && !fixed ? incompatibleTiers : List.of());
            value.put("checkout_enabled", flags.deliveryCheckoutReady());
            value.putAll(
                    jdbc.queryForMap(
                            """
WITH branch_state AS (
 SELECT b.*, (b.active AND b.operational
 AND NOT EXISTS (SELECT 1 FROM branch_order_acceptance_settings a WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
 AND NOT EXISTS (SELECT 1 FROM delivery_checkout_pauses d WHERE d.branch_id=b.id AND d.paused)) AS accepting
 FROM branches b WHERE b.id=?
), active_zones AS (
 SELECT z.id,z.opens_at,z.closes_at,b.opening_time,b.closing_time,b.accepting,z.rider_paused,
 EXISTS (SELECT 1 FROM delivery_zone_products zp
    JOIN branch_products bp ON bp.branch_id=b.id AND bp.product_id=zp.product_id AND bp.available
    JOIN products p ON p.id=zp.product_id AND p.active JOIN categories c ON c.id=p.category_id AND c.active
    WHERE zp.zone_id=z.id) AS has_products,
 (z.id=coalesce(?::bigint,-1) OR EXISTS (SELECT 1 FROM delivery_zone_boundaries d WHERE d.zone_id=z.id AND d.reviewed)) AS reviewed
 FROM delivery_zones z JOIN branch_state b ON b.id=z.branch_id WHERE z.active
 AND (?::bigint IS NULL OR z.id=?)
), configured AS (
 SELECT * FROM active_zones WHERE accepting AND NOT rider_paused AND has_products
), eligible AS (
 SELECT * FROM configured WHERE NOT ? OR reviewed
), clock AS (SELECT now() AT TIME ZONE 'Asia/Kolkata' AS local_now)
SELECT EXISTS (SELECT 1 FROM eligible) AS eligible_zone_ready,
 EXISTS (SELECT 1 FROM branch_state WHERE accepting) AS branch_accepting_orders,
 EXISTS (SELECT 1 FROM active_zones) AS active_zone_ready,
 EXISTS (SELECT 1 FROM active_zones WHERE NOT rider_paused) AS zone_unpaused_ready,
 EXISTS (SELECT 1 FROM active_zones WHERE has_products) AS products_ready,
 EXISTS (SELECT 1 FROM active_zones WHERE reviewed) AS boundary_ready,
 EXISTS (SELECT 1 FROM active_zones e CROSS JOIN clock c
    WHERE c.local_now::time>=e.opens_at AND c.local_now::time<e.closes_at
    AND c.local_now::time>=e.opening_time AND c.local_now::time<e.closing_time) AS within_hours,
 EXISTS (SELECT 1 FROM eligible e JOIN delivery_capacity_windows w ON w.zone_id=e.id CROSS JOIN clock c
    WHERE w.service_date=c.local_now::date AND NOT w.paused AND w.reserved_count<w.rider_capacity
    AND w.starts_at>=e.opens_at AND w.ends_at<=e.closes_at AND w.starts_at>=e.opening_time AND w.ends_at<=e.closing_time
    AND w.service_date+w.ends_at>c.local_now
    AND (NOT ? OR (SELECT count(*) FROM delivery_rider_availability a
      JOIN delivery_pilot_riders r ON r.id=a.rider_id AND r.active AND r.branch_id=?
      WHERE a.window_id=w.id AND a.available)>w.reserved_count)) AS capacity_today
""",
                            branch,
                            operatingZone,
                            operatingZone,
                            operatingZone,
                            boundaryRequired,
                            flags.isDeliveryDispatchPilot(),
                            branch));
            return value;
        } finally {
            MethodTiming.finish(started, RoadTopologyController.class, "status(long)");
        }
    }

    /** Queues regeneration, with explicit override reset restricted to the owner. */
    @PostMapping(ADMIN + "/regenerate")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<Map<String, Object>> regenerate(
            @PathVariable long branch, @RequestParam(defaultValue = "false") boolean forceReset) {
        long started = MethodTiming.start(RoadTopologyController.class, "regenerate(long,boolean)");
        try {
            staff.requireBranchAccess(branch);
            var actor = staff.getCurrentStaff();
            if (forceReset && !"OWNER_ADMIN".equals(actor.getRole().getName()))
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Only the owner can reset reviewed overrides.");
            generation.enqueue(branch, forceReset, actor.getUsername());
            return ResponseEntity.accepted().body(generation.status(branch));
        } finally {
            MethodTiming.finish(started, RoadTopologyController.class, "regenerate(long,boolean)");
        }
    }

    /** Manual edits create drafts; the active version remains until publication. */
    @PutMapping(ADMIN + "/{tier}/override")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public Map<String, UUID> override(
            @PathVariable long branch, @PathVariable int tier, @RequestBody Override input) {
        long started =
                MethodTiming.start(RoadTopologyController.class, "override(long,int,Override)");
        try {
            staff.requireBranchAccess(branch);
            if (input.geometry() == null || input.expectedDraft() == null)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a polygon and reviewed draft.");
            return Map.of(
                    "draftId",
                    generation.override(
                            branch,
                            tier,
                            input.geometry().toString(),
                            input.expectedDraft(),
                            staff.getCurrentStaff().getUsername()));
        } finally {
            MethodTiming.finish(
                    started, RoadTopologyController.class, "override(long,int,Override)");
        }
    }

    /** A reviewed draft reference and Polygon or MultiPolygon geometry. */
    public record Override(UUID expectedDraft, JsonNode geometry) {}

    /** Changes the live published version under the same lock as network partition updates. */
    @PostMapping(ADMIN + "/publish")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public Map<String, UUID> publish(
            @PathVariable long branch, @RequestBody ZoneGenerationService.Publication input) {
        long started =
                MethodTiming.start(
                        RoadTopologyController.class,
                        "publish(long,ZoneGenerationService.Publication)");
        try {
            staff.requireBranchAccess(branch);
            return Map.of(
                    "publishedId",
                    generation.publish(branch, input, staff.getCurrentStaff().getUsername()));
        } finally {
            MethodTiming.finish(
                    started,
                    RoadTopologyController.class,
                    "publish(long,ZoneGenerationService.Publication)");
        }
    }

    /** A branch can return to its baseline checkout independently of other branches. */
    @PutMapping(ADMIN + "/rollout")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public Map<String, Object> rollout(@PathVariable long branch, @RequestBody Rollout input) {
        long started = MethodTiming.start(RoadTopologyController.class, "rollout(long,Rollout)");
        try {
            staff.requireBranchAccess(branch);
            generation.rollout(
                    branch,
                    input.pilot(),
                    input.rideMins(),
                    staff.getCurrentStaff().getUsername(),
                    input.expectedRevision(),
                    input.expectedPublished(),
                    input.operatingZoneId());
            return generation.status(branch);
        } finally {
            MethodTiming.finish(started, RoadTopologyController.class, "rollout(long,Rollout)");
        }
    }

    /** Chooses a branch rollout mode and maximum transit time in minutes. */
    public record Rollout(
            boolean pilot,
            int rideMins,
            Long expectedRevision,
            java.util.UUID expectedPublished,
            Long operatingZoneId) {}

    /** Pricing mode changes require explicit owner approval of the current tier prices. */
    @PutMapping(ADMIN + "/pricing")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<Void> pricing(
            @PathVariable long branch, @RequestBody ZoneGenerationService.PricingPolicy input) {
        long started =
                MethodTiming.start(
                        RoadTopologyController.class,
                        "pricing(long,ZoneGenerationService.PricingPolicy)");
        try {
            staff.requireBranchAccess(branch);
            var actor = staff.getCurrentStaff();
            if (!"OWNER_ADMIN".equals(actor.getRole().getName()))
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Only the owner can approve a pricing policy.");
            if (input != null
                    && "PUBLISHED_TIER".equals(input.mode())
                    && !flags.isDeliveryEconomics())
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Enable the delivery economics feature before approving tier pricing.");
            generation.pricing(branch, input, actor.getUsername());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started,
                    RoadTopologyController.class,
                    "pricing(long,ZoneGenerationService.PricingPolicy)");
        }
    }

    /** Sets one SKU travel limit using only branch-authorized catalog choices. */
    @PutMapping(ADMIN + "/products/{product}/transit")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    @Transactional
    public ResponseEntity<Void> transit(
            @PathVariable long branch, @PathVariable long product, @RequestBody Transit input) {
        long started =
                MethodTiming.start(RoadTopologyController.class, "transit(long,long,Transit)");
        try {
            staff.requireBranchAccess(branch);
            generation.requireSchema();
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            if (input.minutes() < 1 || input.minutes() > 30)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a transit limit from 1 to 30 minutes.");
            if (jdbc.update(
                            """
INSERT INTO branch_zone_product_limits(branch_id,product_id,max_ride_mins)
SELECT branch_id,product_id,? FROM branch_products WHERE branch_id=? AND product_id=?
ON CONFLICT(branch_id,product_id) DO UPDATE SET max_ride_mins=excluded.max_ride_mins
""",
                            input.minutes(),
                            branch,
                            product)
                    != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            jdbc.update(
                    "INSERT INTO branch_zone_audit(branch_id,action,actor) VALUES (?,?,?)",
                    branch,
                    "PRODUCT_TRANSIT_" + product,
                    staff.getCurrentStaff().getUsername());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, RoadTopologyController.class, "transit(long,long,Transit)");
        }
    }

    /** Defines a maximum ride for the chosen catalog product. */
    public record Transit(int minutes) {}

    /** A tier switch follows its branch and tier through new generation versions. */
    @PatchMapping("/api/admin/zones/{zoneId}/status")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<Void> tier(
            @PathVariable long zoneId, @RequestBody ZoneGenerationService.Tier input) {
        long started =
                MethodTiming.start(
                        RoadTopologyController.class, "tier(long,ZoneGenerationService.Tier)");
        try {
            generation.requireSchema();
            var rows =
                    jdbc.queryForList(
                            """
SELECT v.branch_id,z.tier,z.version_id FROM branch_zones z JOIN branch_zone_versions v ON v.id=z.version_id
WHERE z.id=?
""",
                            zoneId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            long branch = ((Number) rows.getFirst().get("branch_id")).longValue();
            staff.requireBranchAccess(branch);
            var actor = staff.getCurrentStaff();
            if (input != null
                    && input.expected() != null
                    && !rows.getFirst()
                            .get("version_id")
                            .equals(input.expected().publishedVersion()))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Coverage changed. Refresh and review again.");
            generation.tier(
                    branch,
                    ((Number) rows.getFirst().get("tier")).intValue(),
                    input,
                    actor.getUsername(),
                    "OWNER_ADMIN".equals(actor.getRole().getName()));
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, RoadTopologyController.class, "tier(long,ZoneGenerationService.Tier)");
        }
    }

    /** Returns branch-authorized map features, with partitions filtered as whole faces. */
    @GetMapping(value = "/api/admin/topology/map", produces = "application/geo+json")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    @Transactional(readOnly = true)
    public ResponseEntity<String> map() {
        long started = MethodTiming.start(RoadTopologyController.class, "map()");
        try {
            generation.requireSchema();
            var actor = staff.getCurrentStaff();
            String allowed =
                    "OWNER_ADMIN".equals(actor.getRole().getName())
                            ? null
                            : "{"
                                    + String.join(
                                            ",",
                                            actor.getBranches().stream()
                                                    .map(b -> b.getId().toString())
                                                    .toList())
                                    + "}";
            String result =
                    jdbc.queryForObject(
                            """
WITH scope AS (SELECT ?::bigint[] AS ids),
visible AS (
  SELECT b.* FROM branches b CROSS JOIN scope WHERE ids IS NULL OR b.id=ANY(ids)
), shapes AS (
 SELECT ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326) AS geom,
        jsonb_build_object('kind','branch','branchId',b.id,'name',b.name,'active',b.active AND b.operational) AS props
 FROM visible b WHERE b.latitude BETWEEN -90 AND 90 AND b.longitude BETWEEN -180 AND 180
 UNION ALL
 SELECT z.geom, jsonb_build_object('kind','tier','zoneId',z.id,'branchId',b.id,'tier',z.tier,
   'source',z.source,'version',v.id,'profile',v.profile,'createdAt',v.created_at,'expiresAt',v.expires_at,
   'published',z.version_id=j.published_id,'enabled',coalesce(t.enabled,true),
   'fee',coalesce(t.fee,0),'minimum',coalesce(t.min_order,0))
 FROM branch_zones z JOIN branch_zone_versions v ON v.id=z.version_id
 JOIN branch_zone_jobs j ON j.branch_id=v.branch_id AND (j.published_id=v.id OR j.draft_id=v.id)
 JOIN visible b ON b.id=v.branch_id LEFT JOIN branch_zone_tiers t ON t.branch_id=b.id AND t.tier=z.tier
 UNION ALL
 SELECT p.geom,jsonb_build_object('kind','partition','branchIds',candidate.branches,'shared',cardinality(candidate.branches)>1)
 FROM branch_zone_partitions p CROSS JOIN scope
 CROSS JOIN LATERAL (
    SELECT array_agg(DISTINCT v.branch_id) AS branches, bool_and(b.active AND b.operational AND v.expires_at>now()) AS live
    FROM unnest(p.zone_ids) AS u(id) JOIN branch_zones z ON z.id=u.id
    JOIN branch_zone_versions v ON v.id=z.version_id JOIN branches b ON b.id=v.branch_id
 ) candidate WHERE candidate.live AND (ids IS NULL OR candidate.branches <@ ids)
 UNION ALL
 SELECT ST_SetSRID(ST_MakeLine(ST_MakePoint(a.longitude,a.latitude),ST_MakePoint(b.longitude,b.latitude)),4326),
   jsonb_build_object('kind','pair','branches',ARRAY[p.branch_a,p.branch_b],'paired',p.paired,
     'straightMetres',p.straight_metres,'roadMetres',p.road_metres,'rideSeconds',p.ride_seconds,'verifiedAt',p.verified_at)
 FROM branch_pairs p JOIN visible a ON a.id=p.branch_a JOIN visible b ON b.id=p.branch_b
 WHERE a.active AND b.active AND a.operational AND b.operational
)
SELECT jsonb_build_object('type','FeatureCollection','features',coalesce(jsonb_agg(
 jsonb_build_object('type','Feature','geometry',ST_AsGeoJSON(geom)::jsonb,'properties',props)
), '[]'::jsonb))::text FROM shapes
""",
                            String.class,
                            allowed);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
        } finally {
            MethodTiming.finish(started, RoadTopologyController.class, "map()");
        }
    }

    /** This unauthenticated result is advisory and cannot reserve capacity or relax cart policy. */
    @GetMapping("/api/zones/check")
    public ResponseEntity<ZoneLookupService.Result> check(
            @RequestParam Double lat,
            @RequestParam Double lng,
            @RequestParam(required = false) Integer maxTransitMins) {
        long started =
                MethodTiming.start(RoadTopologyController.class, "check(Double,Double,Integer)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(lookup.check(lat, lng, maxTransitMins, null, List.of()));
        } finally {
            MethodTiming.finish(
                    started, RoadTopologyController.class, "check(Double,Double,Integer)");
        }
    }
}
