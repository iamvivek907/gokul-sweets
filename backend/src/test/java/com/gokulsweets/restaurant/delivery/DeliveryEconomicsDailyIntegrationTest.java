package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest
@Transactional
class DeliveryEconomicsDailyIntegrationTest {
    @Autowired JdbcTemplate jdbc;

    @Test
    void reportsManualWorkAndPaidCancellationsWithSeparateForecastAndPromiseDenominators() {
        var tag = UUID.randomUUID().toString().substring(0, 8);
        var date = LocalDate.of(2026, 10, 1);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES (?,'Report branch') RETURNING id",
                        Long.class,
                        "REPORT-" + tag);
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
VALUES (?,'hazratganj','226001','10:00','20:00',true,false) RETURNING id
""",
                        Long.class,
                        branch);
        long window =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count)
VALUES (?,?,'10:00','12:00',10,4) RETURNING id
""",
                        Long.class,
                        zone,
                        date);
        long manual = order(branch, window, tag + "-manual", "DELIVERED");
        long grouped = order(branch, window, tag + "-grouped", "DELIVERED");
        long latePartner = order(branch, window, tag + "-late-partner", "DELIVERED");
        long onTimePartner = order(branch, window, tag + "-early-partner", "DELIVERED");
        long cancelled = order(branch, window, tag + "-cancelled", "CANCELLED");
        order(branch, window, tag + "-unpaid", "CANCELLED");
        jdbc.update(
                """
INSERT INTO payments(order_id,provider,amount,payment_status,refund_amount)
VALUES (?,'RAZORPAY',100,'REFUNDED',40)
""",
                cancelled);
        long staff =
                jdbc.queryForObject(
                        """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
SELECT ?, 'fixture-only','Dispatch test',id FROM roles WHERE name='OWNER_ADMIN' RETURNING id
""",
                        Long.class,
                        tag + "-dispatch");
        jdbc.update(
                """
INSERT INTO delivery_partner_fallback(order_id,booking_key,reference,state,updated_by)
VALUES (?,?,?,'DELIVERED',?),(?,?,?,'DELIVERED',?)
""",
                latePartner,
                UUID.randomUUID(),
                tag + "-late",
                staff,
                onTimePartner,
                UUID.randomUUID(),
                tag + "-early",
                staff);
        jdbc.update(
                """
INSERT INTO delivery_operations_audit(branch_id,order_id,actor_id,action,reason,occurred_at)
VALUES (?,?,?,'PARTNER_DELIVERED','Confirmed','2026-10-01 06:45Z'),
       (?,?,?,'PARTNER_DELIVERED','Confirmed','2026-10-01 06:15Z')
""",
                branch,
                latePartner,
                staff,
                branch,
                onTimePartner,
                staff);

        long rider =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,'Report rider') RETURNING id
""",
                        Long.class,
                        branch);
        var trip = UUID.randomUUID();
        jdbc.update(
                """
INSERT INTO delivery_trips(id,branch_id,rider_id,state,offer_expires_at,depart_at,return_at,
    distance_metres,estimated_cost,estimated_payout)
VALUES (?,?,?,'COMPLETED','2026-10-01 05:00Z','2026-10-01 05:40Z','2026-10-01 06:55Z',2000,31,30)
""",
                trip,
                branch,
                rider);
        jdbc.update(
                """
INSERT INTO delivery_trip_stops(trip_id,order_id,sequence,eta)
VALUES (?,?,1,'2026-10-01 06:10Z')
""",
                trip,
                grouped);
        jdbc.update(
                """
INSERT INTO delivery_custody_events(order_id,state,rider_id,trip_id,recorded_at) VALUES
    (?,'DISPATCHED',?,NULL,'2026-10-01 04:30Z'),
    (?,'DELIVERED',?,NULL,'2026-10-01 05:10Z'),
    (?,'DISPATCHED',?,?,'2026-10-01 05:40Z'),
    (?,'DELIVERED',?,?,'2026-10-01 06:40Z')
""",
                manual,
                rider,
                manual,
                rider,
                grouped,
                rider,
                trip,
                grouped,
                rider,
                trip);

        var flags = new EnhancementProperties();
        flags.setDeliveryEconomics(true);
        var authorization = mock(StaffAuthorizationService.class);
        var body =
                new AdminDeliveryEconomicsController(flags, jdbc, authorization)
                        .daily(branch, date)
                        .getBody();

        verify(authorization).requireBranchAccess(branch);
        assertThat(body).isNotNull();
        var totals = (Map<?, ?>) body.get("branch");
        assertThat(((Number) totals.get("orders")).intValue()).isEqualTo(4);
        assertThat(((Number) totals.get("ordersWithCostSnapshot")).intValue()).isEqualTo(5);
        assertThat(((Number) totals.get("cancelledWithCostSnapshot")).intValue()).isEqualTo(1);
        assertThat(((Number) totals.get("missedPromises")).intValue()).isEqualTo(2);
        assertThat(((Number) totals.get("partnerDeliveries")).intValue()).isEqualTo(2);
        assertThat(((Number) totals.get("deliveredWithoutTimestamp")).intValue()).isZero();
        assertThat((BigDecimal) totals.get("contributionPerOrder")).isEqualByComparingTo("42");
        var riders = (List<?>) body.get("riders");
        assertThat(riders).hasSize(1);
        var row = (Map<?, ?>) riders.getFirst();
        assertThat(((Number) row.get("jobs")).intValue()).isEqualTo(2);
        assertThat((BigDecimal) row.get("averageActualMinutes")).isEqualByComparingTo("50");
        assertThat((BigDecimal) row.get("averageEstimatedMinutes")).isEqualByComparingTo("30");
        assertThat((BigDecimal) row.get("jobsPerActiveHour")).isEqualByComparingTo("1.20");
        assertThat((BigDecimal) row.get("estimatedNetPerActiveHour")).isEqualByComparingTo("24");
    }

    private long order(long branch, long window, String key, String state) {
        jdbc.update(
                """
INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,state,expires_at)
VALUES (?,? ,repeat('a',64),'COMMITTED',CURRENT_TIMESTAMP + INTERVAL '1 hour')
""",
                key,
                window);
        long id =
                jdbc.queryForObject(
                        """
INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,order_status,
    reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,
    delivery_address_line,delivery_locality,delivery_postal_code)
VALUES (?,?,'Customer','9999999999',?,CURRENT_TIMESTAMP + INTERVAL '15 minutes',
    'DELIVERY',?,?,'12 Main Road','Hazratganj','226001') RETURNING id
""",
                        Long.class,
                        key,
                        branch,
                        state,
                        window,
                        key);
        jdbc.update(
                """
INSERT INTO delivery_economics_snapshots(order_id,version,food_cost,packaging_cost,labour_cost,
    waste_cost,payment_cost,journey_cost,remedy_cost,delivery_fee,contribution)
VALUES (?,'test',0,0,0,0,0,15,0,0,50)
""",
                id);
        return id;
    }
}
