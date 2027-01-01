package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;
import com.gokulsweets.restaurant.staff.StaffUser;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

@SpringBootTest
@Transactional
class BranchOfferRolloutIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void branchStartsInShadowAndReturningToShadowKeepsAnAcceptedTrip() {
        var tag = UUID.randomUUID().toString().substring(0, 8);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES (?,'Shadow drill') RETURNING id",
                        Long.class,
                        "SHADOW-" + tag);
        long staffId =
                jdbc.queryForObject(
                        """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
SELECT ?, 'fixture-only','Drill supervisor',id FROM roles WHERE name='OWNER_ADMIN' RETURNING id
""",
                        Long.class,
                        "supervisor-" + tag);
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,'Drill"
                                + " rider') RETURNING id",
                        Long.class,
                        branch);
        UUID trip = UUID.randomUUID();
        jdbc.update(
                """
INSERT INTO delivery_trips(id,branch_id,rider_id,state,offer_expires_at,depart_at,return_at,
    distance_metres,estimated_cost,estimated_payout)
VALUES (?,?,?,'ACCEPTED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP+interval '1 hour',1000,20,20)
""",
                trip,
                branch,
                rider);

        var auth = mock(StaffAuthorizationService.class);
        var staff = new StaffUser();
        staff.setId(staffId);
        when(auth.getCurrentStaff()).thenReturn(staff);
        var flags = new EnhancementProperties();
        flags.setDeliveryDispatchPilot(true);
        flags.setDeliveryEconomics(true);
        var devices = mock(RiderDevices.class);
        when(devices.workspace("fixture"))
                .thenReturn(
                        new RiderDevices.Workspace(
                                rider, branch, "Drill rider", "ACTIVE", List.of(), "FRESH"));
        var service =
                new DeliveryTrips(
                        jdbc,
                        auth,
                        devices,
                        mock(TripOptimizer.class),
                        mock(DispatchTravelMatrix.class),
                        new TransactionTemplate(transactions),
                        flags,
                        mock(DeliveryTripPickupCodes.class));
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "automatic", true);

        assertThat(service.offerRollout(branch).automated()).isFalse();
        assertThatThrownBy(() -> service.findAvailableOffer("fixture"))
                .hasMessageContaining("Self-service offers are not enabled");
        service.offerAutomatically(branch);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trips WHERE branch_id=?",
                                Long.class,
                                branch))
                .isEqualTo(1L);

        assertThat(
                        service.changeOfferRollout(
                                        branch, true, "Reviewed test device and route ETA", false)
                                .automated())
                .isTrue();
        verify(auth).requirePermission(PermissionName.BRANCH_MANAGE);
        // An already assigned rider cannot generate another offer.
        assertThat(service.findAvailableOffer("fixture")).isFalse();
        when(devices.workspace("fixture"))
                .thenReturn(
                        new RiderDevices.Workspace(
                                rider, branch, "Drill rider", "ACTIVE", List.of(), "STALE"));
        assertThatThrownBy(() -> service.findAvailableOffer("fixture"))
                .hasMessageContaining("fresh location");

        assertThatThrownBy(() -> service.changeOfferRollout(branch, true, "Stale approval", false))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("Branch mode changed");
        assertThat(
                        service.changeOfferRollout(branch, false, "Simulated GPS outage", true)
                                .automated())
                .isFalse();
        service.offerAutomatically(branch);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, trip))
                .isEqualTo("ACCEPTED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT review_note FROM delivery_branch_offer_rollout WHERE"
                                        + " branch_id=?",
                                String.class,
                                branch))
                .isEqualTo("Simulated GPS outage");
    }
}
