package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.validation.constraints.*;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Opt-in recurring windows. Existing automatically managed windows can recover newly freed riders
 * after a zone is archived; manual windows, pauses and reservations are preserved.
 */
@Service
@RequiredArgsConstructor
public class RecurringDeliveryWindows {
    private final JdbcTemplate jdbc;
    private final DeliveryCapacityService capacity;
    private final EnhancementProperties flags;
    private final Clock inventoryClock;

    /** Input for one repeating zone/time range and the riders eligible to serve it. */
    public record Configuration(
            @NotNull LocalTime startsAt,
            @NotNull LocalTime endsAt,
            @Min(1) @Max(127) int weekdayMask,
            @Min(1) @Max(1000) int riderCapacity,
            boolean active,
            @NotEmpty @Size(max = 100) List<@NotNull @Positive Long> riderIds) {}

    /** Stored recurring window configuration and its assigned rider IDs. */
    public record Template(
            long id,
            long zoneId,
            LocalTime startsAt,
            LocalTime endsAt,
            int weekdayMask,
            int riderCapacity,
            boolean active,
            List<Long> riderIds,
            long revision) {}

    /** Returns whether both delivery capacity and pilot dispatch are enabled. */
    public boolean enabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "enabled()");
        try {
            return capacity.enabled() && flags.isDeliveryDispatchPilot();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, RecurringDeliveryWindows.class, "enabled()");
        }
    }

    /** Rejects access to the recurring-window service when its feature flags are off. */
    private void requireEnabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "requireEnabled()");
        try {
            if (!enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, RecurringDeliveryWindows.class, "requireEnabled()");
        }
    }

    /** Loads branch-scoped zone opening hours, optionally locking the zone for configuration. */
    private LocalTime[] zoneHours(long branchId, long zoneId, boolean lock) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "zoneHours(long,long,boolean)");
        try {
            return jdbc
                    .query(
                            """
SELECT CASE WHEN b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
            THEN greatest(z.opens_at,b.opening_time) END,
       CASE WHEN b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
            THEN least(z.closes_at,b.closing_time) END
FROM delivery_zones z JOIN branches b ON b.id=z.branch_id
WHERE z.id=? AND z.branch_id=? AND z.archived_at IS NULL
"""
                                    + (lock ? " FOR UPDATE OF z" : ""),
                            (rs, row) ->
                                    new LocalTime[] {
                                        rs.getObject(1, LocalTime.class),
                                        rs.getObject(2, LocalTime.class)
                                    },
                            zoneId,
                            branchId)
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    RecurringDeliveryWindows.class,
                    "zoneHours(long,long,boolean)");
        }
    }

    /** Lists recurring schedules for a zone owned by the specified branch. */
    @Transactional(readOnly = true)
    public List<Template> list(long branchId, long zoneId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "list(long,long)");
        try {
            requireEnabled();
            zoneHours(branchId, zoneId, false);
            return jdbc
                    .queryForList(
                            "SELECT id FROM delivery_recurring_windows WHERE zone_id=? ORDER BY"
                                    + " starts_at",
                            Long.class,
                            zoneId)
                    .stream()
                    .map(id -> read(id, false))
                    .toList();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, RecurringDeliveryWindows.class, "list(long,long)");
        }
    }

    /**
     * Validates and saves a recurring schedule and its rider roster for the given branch and zone.
     * Writes recurring templates and their rider links.
     */
    @Transactional
    public Template save(long branchId, long zoneId, Configuration input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "save(long,long,Configuration)");
        try {
            requireEnabled();
            var hours = zoneHours(branchId, zoneId, true);
            if (input.active() && (hours[0] == null || hours[1] == null))
                throw new IllegalArgumentException(
                        "Set branch business hours before enabling recurring delivery.");
            if (!input.endsAt().isAfter(input.startsAt())
                    || (input.active()
                            && (input.startsAt().isBefore(hours[0])
                                    || input.endsAt().isAfter(hours[1])))
                    || input.weekdayMask() < 1
                    || input.weekdayMask() > 127)
                throw new IllegalArgumentException(
                        "Recurring hours must fit inside branch and zone hours.");
            var riders = input.riderIds().stream().distinct().sorted().toList();
            if (riders.size() != input.riderIds().size()
                    || riders.size() > 100
                    || input.riderCapacity() < 1
                    || input.riderCapacity() > riders.size())
                throw new IllegalArgumentException(
                        "Choose enough distinct riders for the capacity.");
            for (long rider : riders) {
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT EXISTS(SELECT 1 FROM delivery_pilot_riders WHERE id=? AND"
                                        + " branch_id=? AND (active OR NOT ?))",
                                Boolean.class,
                                rider,
                                branchId,
                                input.active())))
                    throw new IllegalArgumentException("Choose active riders from this branch.");
            }
            var id =
                    jdbc.queryForObject(
                            """
INSERT INTO delivery_recurring_windows
    (zone_id, starts_at, ends_at, weekday_mask, rider_capacity, active)
VALUES (?, ?, ?, ?, ?, ?)
ON CONFLICT (zone_id, starts_at, ends_at) DO UPDATE SET
    weekday_mask=EXCLUDED.weekday_mask, rider_capacity=EXCLUDED.rider_capacity,
    active=EXCLUDED.active, revision=delivery_recurring_windows.revision+1
RETURNING id
""",
                            Long.class,
                            zoneId,
                            input.startsAt(),
                            input.endsAt(),
                            input.weekdayMask(),
                            input.riderCapacity(),
                            input.active());
            jdbc.update("DELETE FROM delivery_recurring_window_riders WHERE template_id=?", id);
            for (long rider : riders)
                jdbc.update(
                        "INSERT INTO delivery_recurring_window_riders(template_id,rider_id) VALUES"
                                + " (?,?)",
                        id,
                        rider);
            return read(id, false);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    RecurringDeliveryWindows.class,
                    "save(long,long,Configuration)");
        }
    }

    /** Reads a recurring template and its rider IDs, optionally locking the template row. */
    private Template read(long id, boolean lock) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "read(long,boolean)");
        try {
            return jdbc
                    .query(
                            "SELECT"
                                + " id,zone_id,starts_at,ends_at,weekday_mask,rider_capacity,active,revision"
                                + " FROM delivery_recurring_windows WHERE id=?"
                                    + (lock ? " FOR UPDATE" : ""),
                            (rs, row) ->
                                    new Template(
                                            rs.getLong("id"),
                                            rs.getLong("zone_id"),
                                            rs.getTime("starts_at").toLocalTime(),
                                            rs.getTime("ends_at").toLocalTime(),
                                            rs.getInt("weekday_mask"),
                                            rs.getInt("rider_capacity"),
                                            rs.getBoolean("active"),
                                            List.of(),
                                            rs.getLong("revision")),
                            id)
                    .stream()
                    .findFirst()
                    .map(
                            t ->
                                    new Template(
                                            t.id(),
                                            t.zoneId(),
                                            t.startsAt(),
                                            t.endsAt(),
                                            t.weekdayMask(),
                                            t.riderCapacity(),
                                            t.active(),
                                            jdbc.queryForList(
                                                    "SELECT rider_id FROM"
                                                        + " delivery_recurring_window_riders WHERE"
                                                        + " template_id=? ORDER BY rider_id",
                                                    Long.class,
                                                    id),
                                            t.revision()))
                    .orElse(null);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    RecurringDeliveryWindows.class,
                    "read(long,boolean)");
        }
    }

    /** Lists active templates for the scheduler when the feature is enabled. */
    public List<Long> activeTemplateIds() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "activeTemplateIds()");
        try {
            if (!enabled()) return List.of();
            return jdbc.queryForList(
                    "SELECT id FROM delivery_recurring_windows WHERE active ORDER BY id",
                    Long.class);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    RecurringDeliveryWindows.class,
                    "activeTemplateIds()");
        }
    }

    /**
     * Generates eligible future windows and reconciles archived-zone rider conflicts without
     * modifying manually managed windows, manual rider overrides or reservations.
     */
    @Transactional
    public void materialize(long templateId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindows.class, "materialize(long)");
        try {
            materializeWindows(templateId, false);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, RecurringDeliveryWindows.class, "materialize(long)");
        }
    }

    /** Explicit, branch-scoped recovery for future pre-provenance windows only. */
    @Transactional
    public int recoverLegacy(long branchId, long zoneId, long templateId, long expectedRevision) {
        long started =
                MethodTiming.start(
                        RecurringDeliveryWindows.class, "recoverLegacy(long,long,long,long)");
        try {
            requireEnabled();
            zoneHours(branchId, zoneId, true);
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM delivery_recurring_windows WHERE id=? AND"
                                    + " zone_id=?)",
                            Boolean.class,
                            templateId,
                            zoneId))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var current = read(templateId, true);
            if (current == null || !current.active() || current.revision() != expectedRevision)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "The recurring schedule changed. Review the latest schedule before"
                                + " recovering capacity.");
            return materializeWindows(templateId, true);
        } finally {
            MethodTiming.finish(
                    started, RecurringDeliveryWindows.class, "recoverLegacy(long,long,long,long)");
        }
    }

    /** Generates new windows or explicitly recovers older ones under the same locks. */
    private int materializeWindows(long templateId, boolean legacyOnly) {
        long started =
                MethodTiming.start(
                        RecurringDeliveryWindows.class, "materializeWindows(long,boolean)");
        try {
            if (!enabled()) return 0;
            // Match the editor's zone -> template -> rider lock order. The window insert
            // also needs a foreign-key lock on the zone.
            var zones =
                    jdbc.queryForList(
                            """
                            SELECT z.id FROM delivery_zones z
                            JOIN delivery_recurring_windows t ON t.zone_id=z.id
                            WHERE t.id=? FOR NO KEY UPDATE OF z
                            """,
                            Long.class,
                            templateId);
            if (zones.isEmpty()) return 0;
            var t = read(templateId, true);
            if (t == null || !t.active()) return 0;
            // Lock riders in stable order before checking overlaps. Manual rider assignment
            // also locks the rider row. Disabled riders are never counted by the automation.
            var riders =
                    jdbc.queryForList(
                            """
                            SELECT r.id FROM delivery_pilot_riders r
                            JOIN delivery_recurring_window_riders tr ON tr.rider_id=r.id
                            JOIN delivery_recurring_windows t ON t.id=tr.template_id
                            JOIN delivery_zones z ON z.id=t.zone_id AND z.branch_id=r.branch_id
                            WHERE t.id=? AND r.active ORDER BY r.id FOR UPDATE OF r
                            """,
                            Long.class,
                            templateId);
            int recovered = 0;
            LocalDate today = LocalDate.now(inventoryClock);
            LocalTime now = LocalTime.now(inventoryClock);
            for (int offset = 0; offset < 7; offset++) {
                LocalDate date = today.plusDays(offset);
                if ((t.weekdayMask() & (1 << (date.getDayOfWeek().getValue() - 1))) == 0
                        || (offset == 0 && !t.startsAt().isAfter(now))) continue;
                var eligible = new ArrayList<Long>();
                for (long rider : riders) {
                    if (!Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM delivery_rider_availability a
JOIN delivery_capacity_windows w ON w.id=a.window_id
JOIN delivery_zones existing ON existing.id=w.zone_id AND existing.archived_at IS NULL
WHERE a.rider_id=? AND a.available AND w.service_date=?
AND w.starts_at<? AND w.ends_at>?)
""",
                                    Boolean.class,
                                    rider,
                                    date,
                                    t.endsAt(),
                                    t.startsAt()))) eligible.add(rider);
                }
                if (eligible.isEmpty()) continue;
                if (legacyOnly) {
                    recovered += reconcileArchivedRiders(t, date, eligible, true);
                    continue;
                }
                var windows =
                        jdbc.queryForList(
                                """
INSERT INTO delivery_capacity_windows
    (zone_id, service_date, starts_at, ends_at, rider_capacity, paused, recurring_managed)
SELECT z.id, ?, ?, ?, ?, false, true FROM delivery_zones z
JOIN branches b ON b.id=z.branch_id
WHERE z.id=? AND z.active AND NOT z.rider_paused AND b.active AND b.operational
  AND b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
  AND greatest(z.opens_at,b.opening_time)<=? AND least(z.closes_at,b.closing_time)>=?
ON CONFLICT (zone_id, service_date, starts_at, ends_at) DO NOTHING
RETURNING id
""",
                                Long.class,
                                date,
                                t.startsAt(),
                                t.endsAt(),
                                Math.min(t.riderCapacity(), eligible.size()),
                                t.zoneId(),
                                t.startsAt(),
                                t.endsAt());
                if (!windows.isEmpty()) {
                    for (long rider : eligible)
                        jdbc.update(
                                "INSERT INTO"
                                    + " delivery_rider_availability(rider_id,window_id,available)"
                                    + " VALUES (?,?,true)",
                                rider,
                                windows.getFirst());
                } else {
                    reconcileArchivedRiders(t, date, eligible, false);
                }
            }
            return recovered;
        } finally {
            MethodTiming.finish(
                    started, RecurringDeliveryWindows.class, "materializeWindows(long,boolean)");
        }
    }

    /** Fills missing rider rows on future managed windows or explicitly approved legacy windows. */
    private int reconcileArchivedRiders(
            Template t, LocalDate date, List<Long> eligible, boolean legacyOnly) {
        long started =
                MethodTiming.start(
                        RecurringDeliveryWindows.class,
                        "reconcileArchivedRiders(Template,LocalDate,List<Long>,boolean)");
        try {
            var targets =
                    jdbc.queryForList(
                            """
SELECT w.id FROM delivery_capacity_windows w
JOIN delivery_zones z ON z.id=w.zone_id JOIN branches b ON b.id=z.branch_id
WHERE w.zone_id=? AND w.service_date=? AND w.starts_at=? AND w.ends_at=?
AND ((? AND w.recurring_legacy AND NOT w.recurring_managed) OR (NOT ? AND w.recurring_managed))
AND NOT w.paused AND z.active AND NOT z.rider_paused
AND z.archived_at IS NULL AND b.active AND b.operational
AND b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
AND greatest(z.opens_at,b.opening_time)<=w.starts_at AND least(z.closes_at,b.closing_time)>=w.ends_at
FOR NO KEY UPDATE OF w
""",
                            Long.class,
                            t.zoneId(),
                            date,
                            t.startsAt(),
                            t.endsAt(),
                            legacyOnly,
                            legacyOnly);
            if (targets.isEmpty()) return 0;
            long target = targets.getFirst();
            int added = 0;
            for (long rider : eligible) {
                // Only the archived overlap is reconciled. An explicit unavailable row must
                // never be overwritten, and manual windows have already been excluded.
                added +=
                        jdbc.update(
                                """
INSERT INTO delivery_rider_availability(rider_id,window_id,available)
SELECT ?,?,true WHERE EXISTS(
 SELECT 1 FROM delivery_rider_availability a
 JOIN delivery_capacity_windows w ON w.id=a.window_id
 JOIN delivery_zones z ON z.id=w.zone_id
 WHERE a.rider_id=? AND a.available AND z.archived_at IS NOT NULL
 AND w.service_date=? AND w.starts_at<? AND w.ends_at>?)
ON CONFLICT (rider_id,window_id) DO NOTHING
""",
                                rider,
                                target,
                                rider,
                                date,
                                t.endsAt(),
                                t.startsAt());
            }
            if (added > 0)
                jdbc.update(
                        """
UPDATE delivery_capacity_windows w SET
 rider_capacity=greatest(w.rider_capacity,least(?,(
 SELECT count(*)::integer FROM delivery_rider_availability a
 JOIN delivery_pilot_riders r ON r.id=a.rider_id
 WHERE a.window_id=w.id AND a.available AND r.active))),
 updated_at=CURRENT_TIMESTAMP
WHERE w.id=?
""",
                        t.riderCapacity(),
                        target);
            // Retain legacy provenance until the administrator explicitly edits the window.
            // Recovery remains idempotent and never converts it into an automatically managed
            // window.
            return added;
        } finally {
            MethodTiming.finish(
                    started,
                    RecurringDeliveryWindows.class,
                    "reconcileArchivedRiders(Template,LocalDate,List<Long>,boolean)");
        }
    }
}
