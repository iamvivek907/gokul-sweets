package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;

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
 * Opt-in recurring windows. Materialization is insert-only: existing manual windows, pauses and
 * reservations are never modified, including on template edits or scheduler retries.
 */
@Service
@RequiredArgsConstructor
public class RecurringDeliveryWindows {
    private final JdbcTemplate jdbc;
    private final DeliveryCapacityService capacity;
    private final EnhancementProperties flags;
    private final Clock inventoryClock;

    public record Configuration(
            @NotNull LocalTime startsAt,
            @NotNull LocalTime endsAt,
            @Min(1) @Max(127) int weekdayMask,
            @Min(1) @Max(1000) int riderCapacity,
            boolean active,
            @NotEmpty @Size(max = 100) List<@NotNull @Positive Long> riderIds) {}

    public record Template(
            long id,
            long zoneId,
            LocalTime startsAt,
            LocalTime endsAt,
            int weekdayMask,
            int riderCapacity,
            boolean active,
            List<Long> riderIds) {}

    public boolean enabled() {
        return capacity.enabled() && flags.isDeliveryDispatchPilot();
    }

    private void requireEnabled() {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private LocalTime[] zoneHours(long branchId, long zoneId, boolean lock) {
        return jdbc
                .query(
                        "SELECT opens_at, closes_at FROM delivery_zones WHERE id=? AND branch_id=?"
                                + (lock ? " FOR UPDATE" : ""),
                        (rs, row) ->
                                new LocalTime[] {
                                    rs.getTime(1).toLocalTime(), rs.getTime(2).toLocalTime()
                                },
                        zoneId,
                        branchId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public List<Template> list(long branchId, long zoneId) {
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
    }

    @Transactional
    public Template save(long branchId, long zoneId, Configuration input) {
        requireEnabled();
        var hours = zoneHours(branchId, zoneId, true);
        if (!input.endsAt().isAfter(input.startsAt())
                || (input.active()
                        && (input.startsAt().isBefore(hours[0])
                                || input.endsAt().isAfter(hours[1])))
                || input.weekdayMask() < 1
                || input.weekdayMask() > 127)
            throw new IllegalArgumentException("Recurring hours must fit inside zone hours.");
        var riders = input.riderIds().stream().distinct().sorted().toList();
        if (riders.size() != input.riderIds().size()
                || riders.size() > 100
                || input.riderCapacity() < 1
                || input.riderCapacity() > riders.size())
            throw new IllegalArgumentException("Choose enough distinct riders for the capacity.");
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
    active=EXCLUDED.active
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
    }

    private Template read(long id, boolean lock) {
        return jdbc
                .query(
                        "SELECT * FROM delivery_recurring_windows WHERE id=?"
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
                                        List.of()),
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
                                                id)))
                .orElse(null);
    }

    public List<Long> activeTemplateIds() {
        if (!enabled()) return List.of();
        return jdbc.queryForList(
                "SELECT id FROM delivery_recurring_windows WHERE active ORDER BY id", Long.class);
    }

    /** Each template runs in its own transaction; row locks serialize concurrent workers. */
    @Transactional
    public void materialize(long templateId) {
        if (!enabled()) return;
        var t = read(templateId, true);
        if (t == null || !t.active()) return;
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
            var windows =
                    jdbc.queryForList(
                            """
INSERT INTO delivery_capacity_windows
    (zone_id, service_date, starts_at, ends_at, rider_capacity, paused)
SELECT z.id, ?, ?, ?, ?, false FROM delivery_zones z
WHERE z.id=? AND z.active AND NOT z.rider_paused AND z.opens_at<=? AND z.closes_at>=?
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
            // Do not restore manually removed availability, or attach riders to a manually
            // created/paused window. Only newly generated windows receive assignments.
            if (!windows.isEmpty()) {
                for (long rider : eligible)
                    jdbc.update(
                            "INSERT INTO delivery_rider_availability(rider_id,window_id,available)"
                                    + " VALUES (?,?,true)",
                            rider,
                            windows.getFirst());
            }
        }
    }
}
