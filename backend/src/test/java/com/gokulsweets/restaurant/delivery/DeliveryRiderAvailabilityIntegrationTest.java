package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

@SpringBootTest
@Transactional
class DeliveryRiderAvailabilityIntegrationTest {
    @Autowired JdbcTemplate jdbc;

    @Test
    void enablesFutureWindowsAndRejectsEndedWindowsOnTheSameIndiaBusinessDate() {
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES (?,'Availability test') RETURNING"
                                + " id",
                        Long.class,
                        "WINDOW-" + UUID.randomUUID().toString().substring(0, 8));
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name)"
                                + " VALUES (?,'Test rider') RETURNING id",
                        Long.class,
                        branch);
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
VALUES (?,'test locality','274407','09:00','23:30',true,false) RETURNING id
""",
                        Long.class,
                        branch);
        long ended = window(zone, "10:00", "12:00");
        long open = window(zone, "12:00", "15:00");
        long overlapping = window(zone, "14:00", "16:00");
        long adjacent = window(zone, "15:00", "18:00");

        var flags = new EnhancementProperties();
        flags.setDeliveryDispatchPilot(true);
        flags.setDeliveryEconomics(true);
        var service =
                new DeliveryDispatchPilotService(
                        flags,
                        mock(StaffAuthorizationService.class),
                        jdbc,
                        Clock.fixed(
                                Instant.parse("2026-08-28T06:30:00Z"), ZoneId.of("Asia/Kolkata")),
                        mock(DeliveryTrips.class));

        assertThatThrownBy(() -> service.availability(branch, rider, ended, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("window is unavailable");
        service.availability(branch, rider, open, true);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT available FROM delivery_rider_availability WHERE rider_id=?"
                                        + " AND window_id=?",
                                Boolean.class,
                                rider,
                                open))
                .isTrue();

        // Repeating the same registration is safe; adjacent shifts do not overlap.
        service.availability(branch, rider, open, true);
        assertThatThrownBy(() -> service.availability(branch, rider, overlapping, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("overlapping delivery window");
        service.availability(branch, rider, adjacent, true);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_rider_availability WHERE rider_id=?"
                                        + " AND available",
                                Integer.class,
                                rider))
                .isEqualTo(2);

        jdbc.update("UPDATE delivery_zones SET rider_paused=true WHERE id=?", zone);
        assertThatThrownBy(() -> service.availability(branch, rider, open, true))
                .isInstanceOf(IllegalArgumentException.class);
        service.availability(branch, rider, open, false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT available FROM delivery_rider_availability WHERE rider_id=?"
                                        + " AND window_id=?",
                                Boolean.class,
                                rider,
                                open))
                .isFalse();
    }

    private long window(long zone, String starts, String ends) {
        return jdbc.queryForObject(
                """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,paused)
VALUES (?,date '2026-08-28',?::time,?::time,2,false) RETURNING id
""",
                Long.class,
                zone,
                starts,
                ends);
    }
}
