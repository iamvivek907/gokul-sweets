package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.config.EnhancementProperties;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@SpringBootTest
@Transactional
class RecurringDeliveryWindowsIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired BranchRepository branches;

    @Test
    void generatesRecurringWindowsWithoutOverwritingManualPausesOrDoubleBookingRiders() {
        var flags = new EnhancementProperties();
        flags.setDeliveryDispatchPilot(true);
        var capacity = mock(DeliveryCapacityService.class);
        when(capacity.enabled()).thenReturn(true);
        var recurring =
                new RecurringDeliveryWindows(
                        jdbc,
                        capacity,
                        flags,
                        Clock.fixed(
                                Instant.parse("2026-12-22T01:00:00Z"), ZoneId.of("Asia/Kolkata")));
        String key = UUID.randomUUID().toString().substring(0, 8);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,opening_time,closing_time)"
                                + " VALUES (?,?,'09:00','21:00') RETURNING id",
                        Long.class,
                        "R-" + key,
                        "Recurring delivery");
        long other =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,opening_time,closing_time)"
                                + " VALUES (?,?,'09:00','21:00') RETURNING id",
                        Long.class,
                        "O-" + key,
                        "Other branch");
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
VALUES (?,?,'274406','09:00','20:00',true,false) RETURNING id
""",
                        Long.class,
                        branch,
                        key);
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,?)"
                                + " RETURNING id",
                        Long.class,
                        branch,
                        "Recurring rider");
        var plan =
                new RecurringDeliveryWindows.Configuration(
                        LocalTime.of(10, 0), LocalTime.of(11, 0), 127, 1, true, List.of(rider));
        var saved = recurring.save(branch, zone, plan);
        assertThatThrownBy(() -> recurring.save(other, zone, plan))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        recurring.materialize(saved.id());
        assertThat(count(zone)).isEqualTo(7);
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT count(*) FROM delivery_rider_availability a
JOIN delivery_capacity_windows w ON w.id=a.window_id
WHERE w.zone_id=? AND a.rider_id=? AND a.available
""",
                                Integer.class,
                                zone,
                                rider))
                .isEqualTo(7);
        jdbc.update("UPDATE delivery_capacity_windows SET paused=true WHERE zone_id=?", zone);
        jdbc.update(
                "UPDATE delivery_rider_availability SET available=false WHERE rider_id=?", rider);
        recurring.materialize(saved.id());
        assertThat(count(zone)).isEqualTo(7);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_capacity_windows WHERE zone_id=?"
                                        + " AND NOT paused",
                                Integer.class,
                                zone))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_rider_availability WHERE rider_id=?"
                                        + " AND available",
                                Integer.class,
                                rider))
                .isZero();
        // An overlapping active plan is not allowed to count an already assigned rider.
        jdbc.update(
                "UPDATE delivery_rider_availability SET available=true WHERE rider_id=?", rider);
        var overlap =
                recurring.save(
                        branch,
                        zone,
                        new RecurringDeliveryWindows.Configuration(
                                LocalTime.of(10, 30),
                                LocalTime.of(11, 30),
                                127,
                                1,
                                true,
                                List.of(rider)));
        recurring.materialize(overlap.id());
        assertThat(count(zone)).isEqualTo(7);
        var latePlan =
                new RecurringDeliveryWindows.Configuration(
                        LocalTime.of(12, 0), LocalTime.of(13, 0), 127, 1, true, List.of(rider));
        var late = recurring.save(branch, zone, latePlan);
        jdbc.update("UPDATE branches SET opening_time=NULL, closing_time=NULL WHERE id=?", branch);
        assertThatThrownBy(() -> recurring.save(branch, zone, latePlan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("branch business hours");
        recurring.materialize(late.id());
        assertThat(count(zone)).isEqualTo(7);
        jdbc.update(
                "UPDATE branches SET opening_time='09:00', closing_time='11:30' WHERE id=?",
                branch);
        assertThatThrownBy(() -> recurring.save(branch, zone, latePlan))
                .isInstanceOf(IllegalArgumentException.class);
        recurring.materialize(late.id());
        assertThat(count(zone)).isEqualTo(7);
        flags.setDeliveryDispatchPilot(false);
        assertThat(recurring.activeTemplateIds()).isEmpty();
    }

    @Test
    void reconcilesArchivedOverlapWithoutChangingManualWindowsOrReservations() {
        var flags = new EnhancementProperties();
        flags.setDeliveryZones(true);
        flags.setDeliveryLocalityCheck(true);
        flags.setCustomerConsentControls(true);
        flags.setCustomerOtpIdentity(true);
        flags.setDeliveryCapacity(true);
        flags.setDeliveryDispatchPilot(true);
        var zoneService = new DeliveryZoneService(flags, jdbc, branches);
        var ist = ZoneId.of("Asia/Kolkata");
        var day = LocalDate.now(ist).plusDays(1);
        var clock = Clock.fixed(day.atStartOfDay(ist).toInstant(), ist);
        var capacity =
                new DeliveryCapacityService(
                        flags, zoneService, jdbc, clock, null, null, null, null, null);
        var recurring = new RecurringDeliveryWindows(jdbc, capacity, flags, clock);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,opening_time,closing_time)"
                                + " VALUES (?,'Archive recurring','09:00','21:00') RETURNING id",
                        Long.class,
                        "ARCH-R-" + UUID.randomUUID().toString().substring(0, 8));
        long oldZone =
                zoneService
                        .create(
                                branch,
                                new DeliveryZoneService.Configuration(
                                        "Old area",
                                        "274406",
                                        LocalTime.of(9, 0),
                                        LocalTime.of(20, 0),
                                        true,
                                        false,
                                        List.of()))
                        .id();
        long target =
                zoneService
                        .create(
                                branch,
                                new DeliveryZoneService.Configuration(
                                        "Replacement area",
                                        "274406",
                                        LocalTime.of(9, 0),
                                        LocalTime.of(20, 0),
                                        true,
                                        false,
                                        List.of()))
                        .id();
        long freed =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name)"
                                + " VALUES (?,'Freed rider') RETURNING id",
                        Long.class,
                        branch);
        long retained =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name)"
                                + " VALUES (?,'Retained rider') RETURNING id",
                        Long.class,
                        branch);
        var old =
                recurring.save(
                        branch,
                        oldZone,
                        new RecurringDeliveryWindows.Configuration(
                                LocalTime.of(10, 0),
                                LocalTime.of(11, 0),
                                127,
                                1,
                                true,
                                List.of(freed)));
        var replacement =
                recurring.save(
                        branch,
                        target,
                        new RecurringDeliveryWindows.Configuration(
                                LocalTime.of(10, 0),
                                LocalTime.of(11, 0),
                                127,
                                2,
                                true,
                                List.of(freed, retained)));
        recurring.materialize(old.id());
        recurring.materialize(replacement.id());
        var windows =
                jdbc.queryForList(
                        """
SELECT id FROM delivery_capacity_windows WHERE zone_id=? ORDER BY service_date
""",
                        Long.class,
                        target);
        assertThat(windows).hasSize(7);
        jdbc.update(
                "UPDATE delivery_capacity_windows SET reserved_count=1 WHERE id=?", windows.get(0));
        jdbc.update(
                "INSERT INTO delivery_rider_availability(rider_id,window_id,available)"
                        + " VALUES (?,?,false)",
                freed,
                windows.get(1));
        jdbc.update("UPDATE delivery_capacity_windows SET paused=true WHERE id=?", windows.get(2));
        capacity.configure(
                branch,
                target,
                new DeliveryCapacityService.WindowConfiguration(
                        day.plusDays(3), LocalTime.of(10, 0), LocalTime.of(11, 0), 1, false));
        // Simulates a window created before ownership provenance existed.
        jdbc.update(
                "UPDATE delivery_capacity_windows SET recurring_managed=false,"
                        + " recurring_legacy=true WHERE id=?",
                windows.get(4));

        zoneService.archive(
                branch,
                oldZone,
                zoneService.list(branch).stream()
                        .filter(z -> z.id() == oldZone)
                        .findFirst()
                        .orElseThrow()
                        .revision());
        recurring.materialize(replacement.id());
        recurring.materialize(replacement.id());
        assertThat(count(target)).isEqualTo(7);
        assertThat(
                        jdbc.queryForList(
                                "SELECT rider_capacity FROM delivery_capacity_windows"
                                        + " WHERE zone_id=? ORDER BY service_date",
                                Integer.class,
                                target))
                .containsExactly(2, 1, 1, 1, 1, 2, 2);
        assertThat(
                        jdbc.queryForList(
                                """
SELECT w.id FROM delivery_capacity_windows w JOIN delivery_rider_availability a ON a.window_id=w.id
WHERE w.zone_id=? AND a.rider_id=? AND a.available ORDER BY w.service_date
""",
                                Long.class,
                                target,
                                freed))
                .containsExactly(windows.get(0), windows.get(5), windows.get(6));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT reserved_count FROM delivery_capacity_windows WHERE id=?",
                                Integer.class,
                                windows.get(0)))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT available FROM delivery_rider_availability WHERE rider_id=? AND window_id=?
""",
                                Boolean.class,
                                freed,
                                windows.get(1)))
                .isFalse();
        var changed =
                recurring.save(
                        branch,
                        target,
                        new RecurringDeliveryWindows.Configuration(
                                replacement.startsAt(),
                                replacement.endsAt(),
                                replacement.weekdayMask(),
                                1,
                                true,
                                List.of(freed, retained)));
        assertThat(changed.revision()).isGreaterThan(replacement.revision());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                recurring.recoverLegacy(
                                        branch, target, replacement.id(), replacement.revision()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("The recurring schedule changed");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT rider_capacity FROM delivery_capacity_windows WHERE id=?",
                                Integer.class,
                                windows.get(4)))
                .isEqualTo(1);
        var reviewed =
                recurring.save(
                        branch,
                        target,
                        new RecurringDeliveryWindows.Configuration(
                                replacement.startsAt(),
                                replacement.endsAt(),
                                replacement.weekdayMask(),
                                2,
                                true,
                                List.of(freed, retained)));
        assertThat(recurring.recoverLegacy(branch, target, replacement.id(), reviewed.revision()))
                .isEqualTo(1);
        assertThat(recurring.recoverLegacy(branch, target, replacement.id(), reviewed.revision()))
                .isZero();
        assertThat(
                        jdbc.queryForList(
                                "SELECT rider_capacity FROM delivery_capacity_windows WHERE"
                                        + " zone_id=? ORDER BY service_date",
                                Integer.class,
                                target))
                .containsExactly(2, 1, 1, 1, 2, 2, 2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT recurring_managed FROM delivery_capacity_windows WHERE"
                                        + " id=?",
                                Boolean.class,
                                windows.get(4)))
                .isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> recurring.recoverLegacy(branch, target, old.id(), old.revision()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    private int count(long zone) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM delivery_capacity_windows WHERE zone_id=?",
                Integer.class,
                zone);
    }
}
