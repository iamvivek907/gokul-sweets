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
        payouts.request("rider", request);
        payouts.save(
                "rider",
                new RiderPayoutController.Destination("UPI", "rider.new@bank", null, null, null));
        payouts.request("rider", request);
        assertThat(balances(payouts))
                .containsEntry("available", new BigDecimal("0.00"))
                .containsEntry("requested", amount);

        var start = new RiderPayoutController.Settlement("START", null);
        assertThatThrownBy(() -> payouts.settle(other, id, start))
                .hasMessageContaining("unavailable");
        payouts.settle(branch, id, start);
        assertThat(payouts.details(branch, id).getBody())
                .isEqualTo(Map.of("method", "UPI", "details", "rider.test@bank"));
        var second = new StaffUser();
        second.setId(202L);
        when(authorization.getCurrentStaff()).thenReturn(second);
        assertThatThrownBy(() -> payouts.details(branch, id))
                .hasMessageContaining("Start processing");
        when(authorization.getCurrentStaff()).thenReturn(actor);
        var paid = new RiderPayoutController.Settlement("PAID", "PAID-" + id);
        payouts.settle(branch, id, paid);
        payouts.settle(branch, id, paid);
        assertThat(balances(payouts))
                .containsEntry("available", new BigDecimal("0.00"))
                .containsEntry("paid", amount);
        verify(authorization, org.mockito.Mockito.atLeastOnce())
                .requirePermission(PermissionName.PAYROLL_MANAGE);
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
