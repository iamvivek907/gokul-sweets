package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.config.EnhancementProperties;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@SpringBootTest
@Transactional
class RecurringDeliveryWindowsIntegrationTest {
    @Autowired JdbcTemplate jdbc;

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
        jdbc.update(
                "UPDATE branches SET opening_time=NULL, closing_time=NULL WHERE id=?", branch);
        assertThatThrownBy(() -> recurring.save(branch, zone, latePlan))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("branch business hours");
        recurring.materialize(late.id());
        assertThat(count(zone)).isEqualTo(7);
        jdbc.update(
                "UPDATE branches SET opening_time='09:00', closing_time='11:30' WHERE id=?", branch);
        assertThatThrownBy(() -> recurring.save(branch, zone, latePlan))
                .isInstanceOf(IllegalArgumentException.class);
        recurring.materialize(late.id());
        assertThat(count(zone)).isEqualTo(7);
        flags.setDeliveryDispatchPilot(false);
        assertThat(recurring.activeTemplateIds()).isEmpty();
    }

    private int count(long zone) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM delivery_capacity_windows WHERE zone_id=?",
                Integer.class,
                zone);
    }
}
