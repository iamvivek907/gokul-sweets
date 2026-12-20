package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;
import com.gokulsweets.restaurant.staff.StaffUser;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest
@Transactional
class RiderPayoutIntegrationTest {
    @Autowired JdbcTemplate jdbc;

    @Test
    void paginatesOpenRequestsAndReadsSelectedPaymentIndependentlyOfThePage() {
        long branch = branch();
        long other = branch();
        var staff = new StaffUser();
        staff.setId(101L);
        var authorization = mock(StaffAuthorizationService.class);
        when(authorization.getCurrentStaff()).thenReturn(staff);
        var payouts = new RiderPayoutController(mock(RiderDevices.class), authorization, jdbc);
        ReflectionTestUtils.setField(payouts, "enabled", true);
        jdbc.update(
                """
WITH riders AS (
    INSERT INTO delivery_pilot_riders(branch_id,display_name)
    SELECT ?, 'Rider ' || n FROM generate_series(1,101) n RETURNING id,display_name
)
INSERT INTO rider_payout_requests(id,rider_id,branch_id,amount,method,requested_at)
SELECT gen_random_uuid(), id, ?, 25, 'CASH',
       CURRENT_TIMESTAMP + (substring(display_name from 7)::int * interval '1 second')
FROM riders
""",
                branch,
                branch);
        var last =
                jdbc.queryForObject(
                        "SELECT id FROM rider_payout_requests WHERE branch_id=? ORDER BY"
                                + " requested_at DESC LIMIT 1",
                        UUID.class,
                        branch);
        var first = (Map<?, ?>) payouts.queue(branch, 0).getBody();
        var second = (Map<?, ?>) payouts.queue(branch, 1).getBody();
        assertThat(first.get("hasNext")).isEqualTo(true);
        assertThat((List<?>) first.get("requests")).hasSize(100);
        assertThat(second.get("hasNext")).isEqualTo(false);
        assertThat((List<?>) second.get("requests")).hasSize(1);

        var attempt = UUID.randomUUID();
        payouts.settle(
                branch, last, new RiderPayoutController.Settlement("START", null, attempt, null));
        assertThat(((Map<?, ?>) payouts.payout(branch, last).getBody()).get("state"))
                .isEqualTo("PROCESSING");
        assertThatThrownBy(() -> payouts.payout(other, last)).hasMessageContaining("unavailable");
        payouts.settle(
                branch,
                last,
                new RiderPayoutController.Settlement("PAID", "CASH-RECEIPT", attempt, null));
        assertThat(((Map<?, ?>) payouts.payout(branch, last).getBody()).get("state"))
                .isEqualTo("PAID");
        assertThatThrownBy(() -> payouts.details(branch, last, attempt))
                .hasMessageContaining("no longer active");
    }

    @Test
    void confirmsEarningsReservesExactlyOnceAndKeepsTheRequestedDestination() {
        long branch = branch();
        long other = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Payout rider') RETURNING id",
                        Long.class,
                        branch);
        var trip = UUID.randomUUID();
        jdbc.update(
                """
INSERT INTO delivery_trips(id,branch_id,rider_id,state,offer_expires_at,depart_at,return_at,
    distance_metres,estimated_cost,estimated_payout)
VALUES (?,?,?,'COMPLETED',now(),now(),now(),1000,20,100)
""",
                trip,
                branch,
                rider);
        var actor = new StaffUser();
        actor.setId(101L);
        var authorization = mock(StaffAuthorizationService.class);
        when(authorization.getCurrentStaff()).thenReturn(actor);
        var devices = mock(RiderDevices.class);
        when(devices.workspace("rider"))
                .thenReturn(
                        new RiderDevices.Workspace(
                                rider, branch, "Payout rider", "PAUSED", List.of(), "OFF_SHIFT"));
        var payouts = new RiderPayoutController(devices, authorization, jdbc);
        ReflectionTestUtils.setField(payouts, "enabled", true);
        ReflectionTestUtils.setField(payouts, "password", "fixture-password-only");
        var id = UUID.randomUUID();
        var amount = new BigDecimal("50.00");

        assertThatThrownBy(
                        () ->
                                payouts.request(
                                        "rider",
                                        new RiderPayoutController.Request(
                                                id, amount, "CASH", null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("available earnings");
        payouts.credit(branch, trip, new RiderPayoutController.Credit(amount));
        payouts.credit(branch, trip, new RiderPayoutController.Credit(amount));
        payouts.save(
                "rider",
                new RiderPayoutController.Destination("UPI", "rider.test@bank", null, null, null));
        var destination =
                jdbc.queryForMap(
                        "SELECT version,encrypted_details FROM rider_payout_destinations WHERE"
                                + " rider_id=?",
                        rider);
        assertThat(destination.get("encrypted_details").toString())
                .doesNotContain("rider.test@bank");

        var request =
                new RiderPayoutController.Request(
                        id, amount, "UPI", (UUID) destination.get("version"));
        ReflectionTestUtils.setField(payouts, "password", "");
        assertThatThrownBy(() -> payouts.request("rider", request))
                .hasMessageContaining("Online payouts are unavailable");
        assertThat(balances(payouts))
                .containsEntry("available", amount)
                .containsEntry("requested", BigDecimal.ZERO);
        ReflectionTestUtils.setField(payouts, "password", "fixture-password-only");
        payouts.request("rider", request);
        payouts.save(
                "rider",
                new RiderPayoutController.Destination("UPI", "rider.new@bank", null, null, null));
        ReflectionTestUtils.setField(payouts, "password", "");
        payouts.request("rider", request);
        ReflectionTestUtils.setField(payouts, "password", "fixture-password-only");
        assertThat(balances(payouts))
                .containsEntry("available", new BigDecimal("0.00"))
                .containsEntry("requested", amount);

        var attempt = UUID.randomUUID();
        var start = new RiderPayoutController.Settlement("START", null, attempt, null);
        assertThatThrownBy(() -> payouts.settle(other, id, start))
                .hasMessageContaining("unavailable");
        payouts.settle(branch, id, start);
        payouts.settle(branch, id, start);
        var otherAttempt = UUID.randomUUID();
        assertThatThrownBy(
                        () ->
                                payouts.settle(
                                        branch,
                                        id,
                                        new RiderPayoutController.Settlement(
                                                "START", null, otherAttempt, null)))
                .hasMessageContaining("already being handled");
        assertThatThrownBy(() -> payouts.details(branch, id, otherAttempt))
                .hasMessageContaining("no longer active");
        assertThatThrownBy(
                        () ->
                                payouts.settle(
                                        branch,
                                        id,
                                        new RiderPayoutController.Settlement(
                                                "PAID", "WRONG-REF", otherAttempt, null)))
                .hasMessageContaining("current payout status");
        assertThat(payouts.details(branch, id, attempt).getBody())
                .isEqualTo(Map.of("method", "UPI", "details", "rider.test@bank"));
        var second = new StaffUser();
        second.setId(202L);
        when(authorization.getCurrentStaff()).thenReturn(second);
        assertThatThrownBy(() -> payouts.details(branch, id, attempt))
                .hasMessageContaining("no longer active");
        var recovered =
                new RiderPayoutController.Settlement(
                        "RECOVER_PAID", "PAID-" + id, null, "Verified the transfer receipt.");
        assertThatThrownBy(() -> payouts.settle(branch, id, recovered))
                .hasMessageContaining("current payout status");
        jdbc.update(
                "UPDATE rider_payout_requests SET processing_at=now()-interval '11 minutes' WHERE"
                        + " id=?",
                id);
        payouts.settle(branch, id, recovered);
        payouts.settle(branch, id, recovered);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT recovery_note FROM rider_payout_requests WHERE id=?",
                                String.class,
                                id))
                .isEqualTo("Verified the transfer receipt.");
        verify(authorization, org.mockito.Mockito.atLeastOnce())
                .requirePermission(PermissionName.BRANCH_MANAGE);
        assertThat(balances(payouts))
                .containsEntry("available", new BigDecimal("0.00"))
                .containsEntry("paid", amount);
        verify(authorization, org.mockito.Mockito.atLeastOnce())
                .requirePermission(PermissionName.PAYROLL_MANAGE);
    }

    @Test
    void confirmsRescueCompensationOnceForTheOriginalRider() {
        long branch = branch();
        long original = addRider(branch);
        long replacement = addRider(branch);
        UUID originalTrip = addTrip(branch, original, "RESCUED");
        UUID replacementTrip = addTrip(branch, replacement, "COMPLETED");
        long staffId =
                jdbc.queryForObject(
                        """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
SELECT ?, 'fixture-only','Payroll supervisor',id FROM roles WHERE name='OWNER_ADMIN' RETURNING id
""",
                        Long.class,
                        "payroll-" + UUID.randomUUID());
        jdbc.update(
                """
INSERT INTO delivery_trip_rescues(original_trip_id,replacement_trip_id,staff_id,original_compensation,replacement_compensation,reason)
VALUES (?,?,?,34.50,60,'Test recovery')
""",
                originalTrip,
                replacementTrip,
                staffId);
        var actor = new StaffUser();
        actor.setId(staffId);
        var auth = mock(StaffAuthorizationService.class);
        when(auth.getCurrentStaff()).thenReturn(actor);
        var devices = mock(RiderDevices.class);
        when(devices.workspace("rider"))
                .thenReturn(
                        new RiderDevices.Workspace(
                                original, branch, "Original", "PAUSED", List.of(), "OFF_SHIFT"));
        var payouts = new RiderPayoutController(devices, auth, jdbc);
        ReflectionTestUtils.setField(payouts, "enabled", true);
        ReflectionTestUtils.setField(payouts, "password", "");

        assertThatThrownBy(
                        () ->
                                payouts.credit(
                                        branch,
                                        originalTrip,
                                        new RiderPayoutController.Credit(new BigDecimal("35"))))
                .hasMessageContaining("compensation already recorded");
        var agreed = new RiderPayoutController.Credit(new BigDecimal("34.50"));
        payouts.credit(branch, originalTrip, agreed);
        payouts.credit(branch, originalTrip, agreed);
        assertThat(balances(payouts)).containsEntry("available", new BigDecimal("34.50"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM rider_confirmed_earnings WHERE trip_id=?",
                                Long.class,
                                replacementTrip))
                .isZero();
    }

    private long addRider(long branch) {
        return jdbc.queryForObject(
                "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,'Rescue"
                        + " rider') RETURNING id",
                Long.class,
                branch);
    }

    private UUID addTrip(long branch, long rider, String state) {
        UUID trip = UUID.randomUUID();
        jdbc.update(
                """
INSERT INTO delivery_trips(id,branch_id,rider_id,state,offer_expires_at,depart_at,return_at,
    distance_metres,estimated_cost,estimated_payout)
VALUES (?,?,?,?,now(),now(),now(),1000,20,100)
""",
                trip,
                branch,
                rider,
                state);
        return trip;
    }

    private long branch() {
        return jdbc.queryForObject(
                "INSERT INTO branches(code,name) VALUES (?,'Payout branch') RETURNING id",
                Long.class,
                "PAY-" + UUID.randomUUID().toString().substring(0, 8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BigDecimal> balances(RiderPayoutController payouts) {
        var body = (Map<String, Object>) payouts.dashboard("rider").getBody();
        return (Map<String, BigDecimal>) body.get("balances");
    }
}
