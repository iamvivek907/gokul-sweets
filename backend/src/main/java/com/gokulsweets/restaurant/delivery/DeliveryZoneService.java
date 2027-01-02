package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.validation.constraints.*;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Time;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Coordinates delivery zone operations. */
@Service
@RequiredArgsConstructor
public class DeliveryZoneService {

    private final EnhancementProperties flags;

    private final JdbcTemplate jdbc;

    private final BranchRepository branches;

    /**
     * Returns whether the configured prerequisites for this feature are enabled.
     *
     * @return the value of {@code flags.isDeliveryZones() && flags.isDeliveryLocalityCheck() &&
     *     flags.isCustomerConsentControls() && flags.isCustomerOtpIdentity()}
     */
    public boolean enabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneService.class, "enabled()");
        try {
            return flags.isDeliveryZones()
                    && flags.isDeliveryLocalityCheck()
                    && flags.isCustomerConsentControls()
                    && flags.isCustomerOtpIdentity();
        } finally {
            MethodTiming.finish(__gokulMethodStartedNanos, DeliveryZoneService.class, "enabled()");
        }
    }

    /** Minimal branch product information for the delivery zone selector. */
    public record EligibleProduct(long productId, String productName) {}

    /** Returns active branch products using the same eligibility criteria as zone saves. */
    @Transactional(readOnly = true)
    public List<EligibleProduct> eligibleProducts(long branchId) {
        final long started =
                MethodTiming.start(DeliveryZoneService.class, "eligibleProducts(long)");
        try {
            return jdbc.query(
                    """
SELECT p.id,p.name FROM branch_products bp JOIN products p ON p.id=bp.product_id
JOIN categories c ON c.id=p.category_id
WHERE bp.branch_id=? AND bp.available AND p.active AND c.active ORDER BY lower(p.name),p.id
""",
                    (rs, row) -> new EligibleProduct(rs.getLong(1), rs.getString(2)),
                    branchId);
        } finally {
            MethodTiming.finish(started, DeliveryZoneService.class, "eligibleProducts(long)");
        }
    }

    /**
     * Configures delivery zone data and returns the {@code Zone} result.
     *
     * <p>Writes {@code delivery_zone_products}, {@code delivery_zones}.
     *
     * @param branchId the branch id supplied to this method
     * @param input the input supplied to this method
     * @return the {@code Zone} result
     * @throws IllegalArgumentException when the method rejects the request with {@code Closing time
     *     must follow opening time.}; {@code Duplicate product IDs.}; {@code Products must be
     *     active on this branch menu.}; {@code Unknown branch.}
     * @throws IllegalStateException when the method rejects the request with {@code Delivery
     *     configuration is disabled.}
     */
    @Transactional
    public Zone configure(long branchId, Configuration input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneService.class, "configure(long,Configuration)");
        try {
            return write(branchId, input, null, false);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryZoneService.class,
                    "configure(long,Configuration)");
        }
    }

    /** Creates a new zone identity, even when a historical zone used the same name. */
    @Transactional
    public Zone create(long branchId, Configuration input) {
        long started = MethodTiming.start(DeliveryZoneService.class, "create(long,Configuration)");
        try {
            return write(branchId, input, null, true);
        } finally {
            MethodTiming.finish(started, DeliveryZoneService.class, "create(long,Configuration)");
        }
    }

    /** Edits only the identified live zone; stale edits cannot affect a replacement zone. */
    @Transactional
    public Zone edit(long branchId, long zoneId, Configuration input) {
        long started =
                MethodTiming.start(DeliveryZoneService.class, "edit(long,long,Configuration)");
        try {
            return write(branchId, input, zoneId, false);
        } finally {
            MethodTiming.finish(
                    started, DeliveryZoneService.class, "edit(long,long,Configuration)");
        }
    }

    /** Validates and serializes zone identity changes with archiving and topology rollout. */
    private Zone write(long branchId, Configuration input, Long expectedZone, boolean create) {
        long started =
                MethodTiming.start(
                        DeliveryZoneService.class, "write(long,Configuration,Long,boolean)");
        try {
            if (!enabled()) throw new IllegalStateException("Delivery configuration is disabled.");
            if (branches.findById(branchId).isEmpty())
                throw new IllegalArgumentException("Unknown branch.");
            if (!input.closesAt().isAfter(input.opensAt()))
                throw new IllegalArgumentException("Closing time must follow opening time.");
            var productIds = input.productIds().stream().distinct().toList();
            if (productIds.size() != input.productIds().size())
                throw new IllegalArgumentException("Duplicate product IDs.");
            if (!productIds.isEmpty()) {
                Long count =
                        jdbc.queryForObject(
                                """
SELECT count(*) FROM branch_products bp JOIN products p ON p.id = bp.product_id
JOIN categories c ON c.id = p.category_id
WHERE bp.branch_id = ? AND bp.product_id IN (%s) AND bp.available AND p.active AND c.active
"""
                                        .formatted(
                                                String.join(
                                                        ",",
                                                        Collections.nCopies(
                                                                productIds.size(), "?"))),
                                Long.class,
                                concat(branchId, productIds));
                if (count == null || count != productIds.size())
                    throw new IllegalArgumentException(
                            "Products must be active on this branch menu.");
            }
            String locality = canonical(input.locality());
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            if (expectedZone != null
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_zones WHERE id=? AND"
                                        + " branch_id=? AND locality_key=? AND postal_code=? AND"
                                        + " archived_at IS NULL)",
                                    Boolean.class,
                                    expectedZone,
                                    branchId,
                                    locality,
                                    input.postalCode())))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "This zone was removed or changed. Refresh delivery zones.");
            if (!create
                    && expectedZone == null
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_zones WHERE branch_id=?"
                                        + " AND locality_key=? AND postal_code=? AND archived_at IS"
                                        + " NOT NULL)",
                                    Boolean.class,
                                    branchId,
                                    locality,
                                    input.postalCode())))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "This zone was removed. Refresh and use New zone to recreate it.");
            // Require the exact revision for every existing zone, including the legacy upsert.
            if (!create) {
                var revisions =
                        jdbc.queryForList(
                                "SELECT revision FROM delivery_zones WHERE branch_id=? AND"
                                    + " locality_key=? AND postal_code=? AND archived_at IS NULL",
                                Long.class,
                                branchId,
                                locality,
                                input.postalCode());
                if (!revisions.isEmpty() && !revisions.getFirst().equals(input.expectedRevision()))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Delivery zone settings changed. Refresh and review before saving.");
            }
            var zoneIds =
                    jdbc.queryForList(
                            """
INSERT INTO delivery_zones (branch_id, locality_key, postal_code, opens_at, closes_at, active, rider_paused)
VALUES (?, ?, ?, ?, ?, ?, ?)
ON CONFLICT (branch_id, locality_key, postal_code) WHERE archived_at IS NULL DO UPDATE SET
    opens_at = EXCLUDED.opens_at, closes_at = EXCLUDED.closes_at,
    active = EXCLUDED.active, rider_paused = EXCLUDED.rider_paused,
    updated_at = CURRENT_TIMESTAMP, revision = delivery_zones.revision + 1
WHERE NOT ? AND (?::bigint IS NULL OR delivery_zones.id=?)
RETURNING id
""",
                            Long.class,
                            branchId,
                            locality,
                            input.postalCode(),
                            Time.valueOf(input.opensAt()),
                            Time.valueOf(input.closesAt()),
                            input.active(),
                            input.riderPaused(),
                            create,
                            expectedZone,
                            expectedZone);
            if (zoneIds.isEmpty())
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "A live zone already exists with this name and PIN. Refresh and edit that"
                                + " zone.");
            Long zoneId = zoneIds.getFirst();
            jdbc.update("DELETE FROM delivery_zone_products WHERE zone_id = ?", zoneId);
            jdbc.batchUpdate(
                    "INSERT INTO delivery_zone_products (zone_id, product_id) VALUES (?, ?)",
                    productIds,
                    250,
                    (statement, productId) -> {
                        statement.setLong(1, zoneId);
                        statement.setLong(2, productId);
                    });
            return new Zone(
                    zoneId,
                    branchId,
                    locality,
                    input.postalCode(),
                    input.opensAt(),
                    input.closesAt(),
                    input.active(),
                    input.riderPaused(),
                    productIds,
                    jdbc.queryForObject(
                            "SELECT revision FROM delivery_zones WHERE id=?", Long.class, zoneId));
        } finally {
            MethodTiming.finish(
                    started, DeliveryZoneService.class, "write(long,Configuration,Long,boolean)");
        }
    }

    /**
     * Removes a duplicate from operational setup without deleting historical foreign-key targets.
     * Serialize with topology rollout, zone edits, window generation and reservations.
     */
    @Transactional
    public void archive(long branchId, long zoneId, Long expectedRevision) {
        long started = MethodTiming.start(DeliveryZoneService.class, "archive(long,long,Long)");
        try {
            if (!enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            jdbc.query("SELECT pg_advisory_xact_lock(4872048)", rs -> {});
            var zones =
                    jdbc.queryForList(
                            "SELECT revision FROM delivery_zones WHERE branch_id=? AND id=? AND"
                                    + " archived_at IS NULL FOR NO KEY UPDATE",
                            Long.class,
                            branchId,
                            zoneId);
            if (zones.isEmpty())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Zone not found.");
            if (expectedRevision == null || !zones.getFirst().equals(expectedRevision))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Delivery zone settings changed. Refresh before removing.");
            // The topology schema is optional; baseline delivery must work without it.
            if (Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT to_regclass('branch_zone_policy') IS NOT NULL AND"
                                        + " EXISTS (SELECT 1 FROM information_schema.columns WHERE"
                                        + " table_schema=current_schema() AND"
                                        + " table_name='branch_zone_policy' AND"
                                        + " column_name='operating_zone_id')",
                                    Boolean.class))
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM branch_zone_policy WHERE"
                                            + " branch_id=? AND operating_zone_id=?)",
                                    Boolean.class,
                                    branchId,
                                    zoneId)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Select another operating zone in Checkout settings before removing this"
                                + " zone.");
            // Lock future/current windows before testing reservations. Hold creation locks the same
            // row.
            jdbc.queryForList(
                    """
SELECT id FROM delivery_capacity_windows WHERE zone_id=?
 AND service_date + ends_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Kolkata')
 ORDER BY id FOR UPDATE
""",
                    Long.class,
                    zoneId);
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_capacity_windows w WHERE w.zone_id=?
 AND ((w.service_date + w.ends_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Kolkata') AND w.reserved_count>0)
 OR EXISTS(SELECT 1 FROM delivery_pilot_assignments a
     WHERE a.window_id=w.id AND a.state IN ('ASSIGNED','DISPATCHED'))
 OR EXISTS(SELECT 1 FROM orders o WHERE o.delivery_window_id=w.id
     AND o.order_status IN ('PENDING_PAYMENT','CONFIRMED','PREPARING','READY_FOR_DELIVERY','OUT_FOR_DELIVERY'))))
""",
                            Boolean.class,
                            zoneId)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "This zone has upcoming reservations or active deliveries. Remove it after"
                                + " they finish.");
            jdbc.update(
                    "UPDATE delivery_recurring_windows SET active=false, revision=revision+1 WHERE"
                            + " zone_id=?",
                    zoneId);
            jdbc.update(
                    """
UPDATE delivery_capacity_windows SET paused=true WHERE zone_id=?
 AND service_date + ends_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Kolkata')
""",
                    zoneId);
            jdbc.update(
                    """
UPDATE delivery_zones SET archived_at=CURRENT_TIMESTAMP, active=false, rider_paused=true,
 updated_at=CURRENT_TIMESTAMP WHERE branch_id=? AND id=?
""",
                    branchId,
                    zoneId);
        } finally {
            MethodTiming.finish(started, DeliveryZoneService.class, "archive(long,long,Long)");
        }
    }

    /**
     * Returns list information for delivery zone.
     *
     * <p>Reads {@code delivery_zone_products}, {@code delivery_zones}.
     *
     * @param branchId the branch id supplied to this method
     * @return the {@code List<Zone>} result
     * @throws IllegalArgumentException when the method rejects the request with {@code Unknown
     *     branch.}
     * @throws IllegalStateException when the method rejects the request with {@code Delivery
     *     configuration is disabled.}
     */
    @Transactional(readOnly = true)
    public List<Zone> list(long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneService.class, "list(long)");
        try {
            if (!enabled()) throw new IllegalStateException("Delivery configuration is disabled.");
            if (branches.findById(branchId).isEmpty())
                throw new IllegalArgumentException("Unknown branch.");
            return jdbc.query(
                    """
SELECT id, locality_key, postal_code, opens_at, closes_at, active, rider_paused, revision,
    ARRAY(SELECT product_id FROM delivery_zone_products WHERE zone_id=delivery_zones.id
          ORDER BY product_id) AS product_ids
FROM delivery_zones WHERE branch_id = ? AND archived_at IS NULL
ORDER BY locality_key, postal_code
""",
                    (rs, row) ->
                            new Zone(
                                    rs.getLong("id"),
                                    branchId,
                                    rs.getString("locality_key"),
                                    rs.getString("postal_code"),
                                    rs.getTime("opens_at").toLocalTime(),
                                    rs.getTime("closes_at").toLocalTime(),
                                    rs.getBoolean("active"),
                                    rs.getBoolean("rider_paused"),
                                    java.util.Arrays.asList(
                                            (Long[]) rs.getArray("product_ids").getArray()),
                                    rs.getLong("revision")),
                    branchId);
        } finally {
            MethodTiming.finish(__gokulMethodStartedNanos, DeliveryZoneService.class, "list(long)");
        }
    }

    /**
     * Returns coverage information for delivery zone.
     *
     * <p>Reads {@code branch_products}, {@code branches}, {@code categories}, {@code
     * delivery_zone_products}, {@code delivery_zones}, {@code products}.
     *
     * @param locality the locality supplied to this method
     * @param postalCode the postal code supplied to this method
     * @return the {@code Coverage} result
     * @throws IllegalStateException when the method rejects the request with {@code Delivery
     *     coverage is disabled.}
     */
    @Transactional(readOnly = true)
    public Coverage coverage(String locality, String postalCode) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneService.class, "coverage(String,String)");
        try {
            if (!enabled()) throw new IllegalStateException("Delivery coverage is disabled.");
            var matches =
                    jdbc.query(
                            """
SELECT z.branch_id, b.name, z.opens_at, z.closes_at FROM delivery_zones z
JOIN branches b ON b.id = z.branch_id
WHERE z.locality_key = ? AND z.postal_code = ? AND z.active
  AND NOT z.rider_paused AND b.active AND b.operational
  AND NOT EXISTS (SELECT 1 FROM branch_order_acceptance_settings a
      WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
  AND EXISTS (SELECT 1 FROM delivery_zone_products zp JOIN branch_products bp
      ON bp.product_id = zp.product_id AND bp.branch_id = z.branch_id
      JOIN products p ON p.id = zp.product_id
      JOIN categories c ON c.id = p.category_id
      WHERE zp.zone_id = z.id AND bp.available AND p.active AND c.active)
ORDER BY b.name
""",
                            (rs, row) ->
                                    new Area(
                                            rs.getLong("branch_id"),
                                            rs.getString("name"),
                                            rs.getTime("opens_at").toLocalTime(),
                                            rs.getTime("closes_at").toLocalTime()),
                            canonical(locality),
                            postalCode);
            // Until a delivery capacity/reservation path exists, coverage cannot promise a slot.
            return new Coverage(
                    matches, false, "Coverage is provisional. Delivery ordering is not open yet.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryZoneService.class,
                    "coverage(String,String)");
        }
    }

    /**
     * Trims locality text, collapses whitespace and lowercases it with the root locale for
     * comparison.
     *
     * @param locality the locality supplied to this method
     * @return the {@code String} result
     */
    static String canonical(String locality) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneService.class, "canonical(String)");
        try {
            return locality.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryZoneService.class, "canonical(String)");
        }
    }

    /**
     * Returns concat information for delivery zone.
     *
     * @param branchId the branch id supplied to this method
     * @param ids the ids supplied to this method
     * @return the value of {@code params}
     */
    private static Object[] concat(long branchId, List<Long> ids) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneService.class, "concat(long,List<Long>)");
        try {
            Object[] params = new Object[ids.size() + 1];
            params[0] = branchId;
            for (int i = 0; i < ids.size(); i++) params[i + 1] = ids.get(i);
            return params;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryZoneService.class,
                    "concat(long,List<Long>)");
        }
    }

    /**
     * Immutable configuration data contract.
     *
     * @param locality the locality
     * @param postalCode the postal code
     * @param opensAt the opens at
     * @param closesAt the closes at
     * @param active the active
     * @param riderPaused the rider paused
     * @param productIds the product ids
     */
    public record Configuration(
            @NotBlank @Size(min = 2, max = 120) String locality,
            @NotBlank @Pattern(regexp = "[0-9]{6}") String postalCode,
            @NotNull LocalTime opensAt,
            @NotNull LocalTime closesAt,
            boolean active,
            boolean riderPaused,
            @NotNull @Size(max = 5000) List<@NotNull @Positive Long> productIds,
            @PositiveOrZero Long expectedRevision) {

        public Configuration(
                String locality,
                String postalCode,
                LocalTime opensAt,
                LocalTime closesAt,
                boolean active,
                boolean riderPaused,
                List<Long> productIds) {
            this(locality, postalCode, opensAt, closesAt, active, riderPaused, productIds, null);
        }
    }

    /**
     * Immutable zone data contract.
     *
     * @param id the id
     * @param branchId the branch id
     * @param locality the locality
     * @param postalCode the postal code
     * @param opensAt the opens at
     * @param closesAt the closes at
     * @param active the active
     * @param riderPaused the rider paused
     * @param productIds the product ids
     */
    public record Zone(
            Long id,
            long branchId,
            String locality,
            String postalCode,
            LocalTime opensAt,
            LocalTime closesAt,
            boolean active,
            boolean riderPaused,
            List<Long> productIds,
            long revision) {}

    /**
     * Immutable area data contract.
     *
     * @param branchId the branch id
     * @param branchName the branch name
     * @param opensAt the opens at
     * @param closesAt the closes at
     */
    public record Area(long branchId, String branchName, LocalTime opensAt, LocalTime closesAt) {}

    /**
     * Immutable coverage data contract.
     *
     * @param configuredAreas the configured areas
     * @param orderable the orderable
     * @param notice the notice
     */
    public record Coverage(List<Area> configuredAreas, boolean orderable, String notice) {}
}
