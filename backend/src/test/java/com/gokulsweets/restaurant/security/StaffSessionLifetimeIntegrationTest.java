package com.gokulsweets.restaurant.security;

import static org.assertj.core.api.Assertions.*;

import com.gokulsweets.restaurant.delivery.DeliveryDispatchPilotService;
import com.gokulsweets.restaurant.delivery.DeliveryTrips;
import com.gokulsweets.restaurant.delivery.RiderDevices;
import com.gokulsweets.restaurant.order.acceptance.OrderAcceptance.Command;
import com.gokulsweets.restaurant.order.acceptance.OrderAcceptance.Decision;
import com.gokulsweets.restaurant.order.acceptance.StaffDeviceOrderQueueController;
import com.gokulsweets.restaurant.staff.*;
import com.gokulsweets.restaurant.staff.notification.NativeStaffPush;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.*;
import java.util.*;

@SpringBootTest(
        properties = {
            "spring.datasource.hikari.maximum-pool-size=3",
            "spring.datasource.hikari.minimum-idle=0",
            "gokul.staff-device-sessions.enabled=true",
            "gokul.rider-devices.enabled=true",
            "gokul.delivery.trips.enabled=true",
            "gokul.delivery.trips.allow-estimates=true",
            "gokul.delivery.trips.max-ready-hold-minutes=40"
        })
@Import(StaffSessionLifetimeIntegrationTest.TimeConfiguration.class)
@org.springframework.test.annotation.DirtiesContext(
        classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class StaffSessionLifetimeIntegrationTest {
    @Autowired StaffSessionService sessions;
    @Autowired StaffDeviceSessions devices;
    @Autowired StaffDeviceOrderQueueController deviceQueue;
    @Autowired RiderDevices riderDevices;
    @Autowired com.gokulsweets.restaurant.delivery.RiderTripCompletion completion;
    @Autowired DeliveryTrips deliveryTrips;
    @Autowired com.gokulsweets.restaurant.delivery.DeliveryTripPickupCodes tripPickupCodes;
    @Autowired com.gokulsweets.restaurant.delivery.DeliveryTripController tripController;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.gokulsweets.restaurant.delivery.DispatchTravelMatrix routing;

    @Autowired DeliveryDispatchPilotService pilot;
    @Autowired NativeStaffPush nativePush;
    @Autowired com.gokulsweets.restaurant.staff.notification.NativePushTransport nativeTransport;
    @Autowired com.gokulsweets.restaurant.staff.notification.RiderOfferPush riderPush;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    StaffAuthorizationService deviceAuthorization;

    @Autowired StaffUserRepository staffUsers;
    @Autowired JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManager entities;
    @Autowired MutableClock clock;

    @Test
    @org.springframework.transaction.annotation.Transactional
    void deviceLoginBindsApprovalToOneInstallationAndExistingBranch() {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        long branch = queueFixture(owner.getId(), "DEVICE-LOGIN-" + UUID.randomUUID());
        var issued = devices.issue(branch, sessions.issue(owner).token());
        UUID installation = UUID.randomUUID();
        var wrong =
                new ApprovedDeviceLogin("different-staff", issued.token(), installation.toString());
        assertThatThrownBy(() -> devices.login(wrong))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var input =
                new ApprovedDeviceLogin(issued.username(), issued.token(), installation.toString());
        var session = devices.login(input);
        assertThat(session.token()).isNotEqualTo(issued.token());
        assertThat(devices.login(input)).isEqualTo(session);
        assertThat(devices.verify("Bearer " + session.token()).branchId()).isEqualTo(branch);
        assertThatThrownBy(() -> devices.verify("Bearer " + issued.token()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(
                        () ->
                                devices.login(
                                        new ApprovedDeviceLogin(
                                                issued.username(),
                                                issued.token(),
                                                UUID.randomUUID().toString())))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Approved') RETURNING id",
                        Long.class,
                        branch);
        var riderApproval = riderDevices.enroll(branch, rider);
        var riderInput =
                new ApprovedDeviceLogin(
                        riderApproval.username(), riderApproval.token(), installation.toString());
        var riderSession = riderDevices.login(riderInput);
        assertThat(riderDevices.login(riderInput)).isEqualTo(riderSession);
        assertThat(riderDevices.workspace("Bearer " + riderSession.token()).riderId())
                .isEqualTo(rider);
        assertThatThrownBy(
                        () ->
                                riderDevices.login(
                                        new ApprovedDeviceLogin(
                                                riderApproval.username(),
                                                riderApproval.token(),
                                                UUID.randomUUID().toString())))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        riderDevices.revoke(branch, rider, false);
        assertThatThrownBy(() -> riderDevices.login(riderInput))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @TestConfiguration
    static class TimeConfiguration {
        @Bean
        @Primary
        MutableClock sessionTestClock() {
            return new MutableClock();
        }
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-05T05:30:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Kolkata");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }

        void set(Instant value) {
            now = value;
        }
    }

    Object originalKey;

    @BeforeEach
    void setup() {
        originalKey = ReflectionTestUtils.getField(sessions, "encryptionKey");
        ReflectionTestUtils.setField(
                sessions, "encryptionKey", Base64.getEncoder().encodeToString(new byte[32]));
        time(Instant.parse("2026-10-05T05:30:00Z"));
    }

    @AfterEach
    void restore() {
        ReflectionTestUtils.setField(sessions, "encryptionKey", originalKey);
    }

    void time(Instant now) {
        clock.set(now);
    }

    StaffUser user(String roleName) {
        long roleId =
                jdbc.queryForObject("SELECT id FROM roles WHERE name=?", Long.class, roleName);
        var user = new StaffUser();
        user.setUsername("session-" + UUID.randomUUID());
        user.setId(
                jdbc.queryForObject(
                        "INSERT INTO staff_users(username,password_hash,full_name,role_id) VALUES"
                                + " (?,'test','Session test',?) RETURNING id",
                        Long.class,
                        user.getUsername(),
                        roleId));
        var role = new Role();
        role.setName(roleName);
        user.setRole(role);
        user.setUpdatedAt(
                jdbc.queryForObject(
                        "SELECT updated_at FROM staff_users WHERE id=?",
                        (r, n) -> r.getTimestamp(1).toLocalDateTime(),
                        user.getId()));
        return user;
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void staffRevisionLockSeesChangesMadeByAnotherWriter() {
        var user = user("COUNTER_STAFF");
        var initial = staffUsers.lockRevision(user.getId()).orElseThrow();
        jdbc.update(
                "UPDATE staff_users SET updated_at=updated_at+INTERVAL '1 second' WHERE id=?",
                user.getId());
        assertThat(staffUsers.lockRevision(user.getId())).contains(initial.plusSeconds(1));
    }

    @Test
    void staffAndAdminRemainSignedInAndRefreshCookiesAtMostDaily() {
        for (String role : java.util.List.of("KITCHEN_STAFF", "OWNER_ADMIN")) {
            var user = user(role);
            var login = sessions.issue(user);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT expires_at = TIMESTAMPTZ 'infinity' FROM staff_sessions"
                                            + " WHERE token_hash=?",
                                    Boolean.class,
                                    StaffSessionService.hash(login.token())))
                    .isTrue();
            time(clock.instant().plus(Duration.ofDays(500)));
            var verified = sessions.verify(login.token());
            assertThat(verified).isNotNull();
            assertThat(sessions.refreshCookie(verified, login.token())).isTrue();
            assertThat(sessions.refreshCookie(verified, login.token())).isFalse();
            sessions.revoke(login.token());
            assertThat(sessions.refreshCookie(verified, login.token())).isFalse();
            assertThat(sessions.verify(login.token())).isNull();
        }
    }

    @Test
    void profileChangesKeepAllDevicesSignedInButPasswordResetAndDeactivationRevokeThem() {
        var user = user("COUNTER_STAFF");
        var first = sessions.issue(user);
        var second = sessions.issue(user);
        jdbc.update(
                "UPDATE staff_users SET full_name='Updated',updated_at=updated_at+INTERVAL '1"
                        + " second' WHERE id=?",
                user.getId());
        assertThat(sessions.verify(first.token())).isNotNull();
        assertThat(sessions.verify(second.token())).isNotNull();
        sessions.revoke(first.token());
        assertThat(sessions.verify(first.token())).isNull();
        assertThat(sessions.verify(second.token())).isNotNull();
        jdbc.update("UPDATE staff_users SET password_hash='updated' WHERE id=?", user.getId());
        assertThat(sessions.verify(second.token())).isNull();
        user.setUpdatedAt(
                jdbc.queryForObject(
                        "SELECT updated_at FROM staff_users WHERE id=?",
                        java.time.LocalDateTime.class,
                        user.getId()));
        var third = sessions.issue(user);
        jdbc.update("UPDATE staff_users SET active=false WHERE id=?", user.getId());
        jdbc.update("UPDATE staff_users SET active=true WHERE id=?", user.getId());
        assertThat(sessions.verify(third.token())).isNull();
    }

    @Test
    void nativeSessionStaysWithinAccountAndBranchAndSupportsRevocation() {
        var owner = user("OWNER_ADMIN");
        var other = user("OWNER_ADMIN");
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES (?,'Native session branch')"
                                + " RETURNING id",
                        Long.class,
                        "native-" + UUID.randomUUID());
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        var root = sessions.issue(owner);
        var phone = devices.issue(branch, root.token());
        var backup = devices.issue(branch, root.token());
        String bearer = "Bearer " + phone.token();
        assertThat(devices.verify(bearer).staffId()).isEqualTo(owner.getId());
        assertThat(devices.renew(bearer).branchId()).isEqualTo(branch);
        assertThat(sessions.verify(phone.token())).isNull();
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(other);
        devices.revoke(phone.device().id());
        assertThat(devices.verify(bearer).id()).isEqualTo(phone.device().id());
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        devices.revoke(phone.device().id());
        assertThatThrownBy(() -> devices.verify(bearer))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(devices.verify("Bearer " + backup.token()).id()).isEqualTo(backup.device().id());
        sessions.revoke(root.token());
        assertThatThrownBy(() -> devices.renew("Bearer " + backup.token()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    void nativeSessionRejectsRemovedBranchAndExpiredCredentials() {
        var user = user("COUNTER_STAFF");
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES (?,'Native session branch')"
                                + " RETURNING id",
                        Long.class,
                        "native-" + UUID.randomUUID());
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(user);
        jdbc.update(
                "INSERT INTO staff_branch_access(staff_user_id,branch_id) VALUES (?,?)",
                user.getId(),
                branch);
        var root = sessions.issue(user);
        var phone = devices.issue(branch, root.token());
        String bearer = "Bearer " + phone.token();
        assertThat(devices.verify(bearer).branchId()).isEqualTo(branch);
        jdbc.update(
                "DELETE FROM staff_branch_access WHERE staff_user_id=? AND branch_id=?",
                user.getId(),
                branch);
        assertThatThrownBy(() -> devices.verify(bearer))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        jdbc.update(
                "INSERT INTO staff_branch_access(staff_user_id,branch_id) VALUES (?,?)",
                user.getId(),
                branch);
        jdbc.update(
                "UPDATE staff_device_sessions SET expires_at=clock_timestamp()-interval '1 second'"
                        + " WHERE id=?",
                phone.device().id());
        assertThatThrownBy(() -> devices.renew(bearer))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void nativeQueueReadsOnlyTheDeviceBranchAndStopsAfterRevocation() {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        var browserSession = sessions.issue(owner);
        String ownOrder = "NATIVE-" + UUID.randomUUID();
        String otherOrder = "NATIVE-" + UUID.randomUUID();
        long branch = queueFixture(owner.getId(), ownOrder);
        queueFixture(owner.getId(), otherOrder);
        var phone = devices.issue(branch, browserSession.token());
        String bearer = "Bearer " + phone.token();

        var response = deviceQueue.queue(bearer, 0, "", null, "pending");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody().branchId()).isEqualTo(branch);
        assertThat(response.getBody().orders())
                .extracting(Decision::orderNumber)
                .containsExactly(ownOrder);
        assertThatThrownBy(
                        () ->
                                deviceQueue.queue(
                                        "Bearer " + browserSession.token(), 0, "", null, "pending"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        devices.revoke(phone.device().id());
        assertThatThrownBy(() -> deviceQueue.queue(bearer, 0, "", null, "pending"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void nativeQueuePagesAndFindsOrdersBeyondTheFirstHundred() {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        String prefix = "BUSY-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        long branch = queueFixture(owner.getId(), prefix + "000");
        jdbc.update(
                """
WITH placed AS (
    INSERT INTO orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,
                       pickup_type,order_status,reservation_expires_at)
    SELECT ? || lpad(n::text,3,'0'),o.branch_id,o.pickup_slot_id,'Test customer','9999999999',
           'NORMAL','CONFIRMED',localtimestamp+interval '20 minutes'
    FROM orders o CROSS JOIN generate_series(1,125) n WHERE o.order_number=?
    RETURNING id,branch_id
)
INSERT INTO paid_order_acceptance(order_id,branch_id,opened_at,deadline,next_action_at,
                                  duty_lead_id,backup_id,manager_id)
SELECT id,branch_id,clock_timestamp(),clock_timestamp()+interval '3 minutes',
       clock_timestamp()+interval '1 minute',?,?,? FROM placed
""",
                prefix,
                prefix + "000",
                owner.getId(),
                owner.getId(),
                owner.getId());
        queueFixture(owner.getId(), "OTHER-" + prefix + "125");
        var phone = devices.issue(branch, sessions.issue(owner).token());
        String bearer = "Bearer " + phone.token();
        var first = deviceQueue.queue(bearer, 0, "", null, "pending").getBody();
        assertThat(first.total()).isEqualTo(126);
        assertThat(first.orders()).hasSize(25);
        var last = first;
        for (int page = 1; page <= 5; page++) {
            last = deviceQueue.queue(bearer, page, "", last.revision(), "pending").getBody();
        }
        assertThat(last.page()).isEqualTo(5);
        assertThat(last.orders()).hasSize(1);
        assertThat(last.revision()).isNull();
        assertThat(deviceQueue.queue(bearer, 0, prefix + "125", null, "all").getBody().orders())
                .extracting(Decision::orderNumber)
                .containsExactly(prefix + "125");
        var beforeNext = deviceQueue.queue(bearer, 1, "", first.revision(), "pending").getBody();
        String firstUnread = beforeNext.orders().getFirst().orderNumber();
        jdbc.update(
                """
UPDATE paid_order_acceptance SET state='ACCEPTED'
WHERE order_id=(SELECT id FROM orders WHERE order_number=?)
""",
                first.orders().getFirst().orderNumber());
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING' WHERE order_number=?",
                first.orders().getLast().orderNumber());
        var continued = deviceQueue.queue(bearer, 1, "", first.revision(), "pending").getBody();
        assertThat(continued.restarted()).isFalse();
        assertThat(continued.page()).isEqualTo(1);
        assertThat(continued.orders().getFirst().orderNumber()).isEqualTo(firstUnread);
        // Another shift can have many accepted orders still waiting for preparation.
        jdbc.update(
                """
UPDATE paid_order_acceptance SET state='ACCEPTED'
WHERE order_id IN (SELECT id FROM orders WHERE branch_id=? AND order_number LIKE ?
  AND order_status='CONFIRMED' ORDER BY id LIMIT 40)
""",
                branch,
                prefix + "%");
        var handled = deviceQueue.queue(bearer, 0, "", null, "handled").getBody();
        assertThat(handled.orders()).hasSize(25).allMatch(item -> item.state().equals("ACCEPTED"));
        var urgent = deviceQueue.queue(bearer, 0, "", null, "pending").getBody();
        assertThat(urgent.orders()).hasSize(25).allMatch(item -> item.state().equals("PENDING"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void nativeDecisionReplaysOneActorAndCannotCrossBranches() {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        var browser = sessions.issue(owner);
        String order = "NATIVE-" + UUID.randomUUID();
        String other = "NATIVE-" + UUID.randomUUID();
        long branch = queueFixture(owner.getId(), order);
        queueFixture(owner.getId(), other);
        var phone = devices.issue(branch, browser.token());
        var key = UUID.randomUUID();
        String bearer = "Bearer " + phone.token();
        var command = new Command("ACCEPT", "");
        assertThat(devices.list(branch))
                .extracting(StaffDeviceSessions.Device::id)
                .contains(phone.device().id());
        assertThatThrownBy(() -> deviceQueue.decision(bearer, other))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(deviceQueue.decide(bearer, order, key, command).getBody().state())
                .isEqualTo("ACCEPTED");
        assertThat(deviceQueue.decide(bearer, order, key, command).getBody().state())
                .isEqualTo("ACCEPTED");
        assertThat(deviceQueue.decision(bearer, order).getBody().state()).isEqualTo("ACCEPTED");
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT count(*) FROM paid_order_acceptance_decisions d JOIN orders o ON o.id=d.order_id
WHERE o.order_number=?
""",
                                Integer.class,
                                order))
                .isEqualTo(1);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void pushRegistrationMovesBetweenDevicesAndNeverReturnsProviderToken() {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        var browser = sessions.issue(owner);
        long branch = queueFixture(owner.getId(), "NATIVE-" + UUID.randomUUID());
        String first = "Bearer " + devices.issue(branch, browser.token()).token();
        String second = "Bearer " + devices.issue(branch, browser.token()).token();
        String token = "test-token-" + UUID.randomUUID();
        nativePush.register(first, "ANDROID", token);
        assertThat(nativePush.health(first).registered()).isTrue();
        nativePush.register(second, "ANDROID", token);
        assertThat(nativePush.health(first).registered()).isFalse();
        assertThat(nativePush.health(second).registered()).isTrue();
        nativePush.remove(second);
        assertThat(nativePush.health(second).registered()).isFalse();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void approvedRidersHaveIndependentPresenceAndReplacementCredentials() {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        long branch = queueFixture(owner.getId(), "NATIVE-" + UUID.randomUUID());
        long first =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'First') RETURNING id",
                        Long.class,
                        branch);
        long second =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Second') RETURNING id",
                        Long.class,
                        branch);
        String bearer = "Bearer " + riderDevices.enroll(branch, first).token();
        String other = "Bearer " + riderDevices.enroll(branch, second).token();
        riderDevices.shift(bearer, "ACTIVE");
        assertThat(riderDevices.workspace(bearer).shift()).isEqualTo("ACTIVE");
        assertThat(riderDevices.workspace(other).shift()).isEqualTo("OFF_DUTY");
        jdbc.update(
                "UPDATE rider_devices SET last_seen=clock_timestamp()-interval '3 minutes' WHERE"
                        + " rider_id=?",
                first);
        assertThat(riderDevices.workspace(bearer).shift()).isEqualTo("STALE");
        riderDevices.shift(bearer, "PAUSED");
        assertThat(riderDevices.workspace(bearer).shift()).isEqualTo("PAUSED");
        String replacement = "Bearer " + riderDevices.enroll(branch, first).token();
        assertThat(riderDevices.workspace(replacement).shift()).isEqualTo("OFF_DUTY");
        assertThatThrownBy(() -> riderDevices.workspace(bearer))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        riderDevices.revoke(branch, first, true);
        assertThatThrownBy(() -> riderDevices.workspace(replacement))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(riderDevices.workspace(other).riderId()).isEqualTo(second);
        assertThat(riderDevices.roster(branch))
                .extracting(RiderDevices.Roster::presence)
                .contains("SUSPENDED", "OFF_DUTY");
        riderDevices.reactivate(branch, first);
        assertThatThrownBy(() -> riderDevices.workspace(replacement))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var restored = "Bearer " + riderDevices.enroll(branch, first).token();
        assertThat(riderDevices.workspace(restored).shift()).isEqualTo("OFF_DUTY");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void shiftReplayKeepsFreshGpsAndPruningRemovesOnlyExpiredSamples() {
        var fixture = tripFixture(1);
        var token = fixture.token();
        riderDevices.location(token, 26.8, 84.1, System.currentTimeMillis(), 10);
        assertThat(riderDevices.workspace(token).locationStatus()).isEqualTo("FRESH");
        riderDevices.shift(token, "ACTIVE");
        riderDevices.pruneStaleLocation();
        assertThat(riderDevices.workspace(token).locationStatus()).isEqualTo("FRESH");

        jdbc.update(
                "UPDATE rider_devices SET location_at=clock_timestamp()-interval '11 minutes'"
                        + " WHERE rider_id=?",
                fixture.rider());
        riderDevices.shift(token, "HEARTBEAT");
        assertThat(riderDevices.workspace(token).locationStatus()).isEqualTo("STALE");
        riderDevices.pruneStaleLocation();
        assertThat(
                        jdbc.queryForList(
                                "SELECT latitude FROM rider_devices WHERE rider_id=? AND"
                                        + " location_at IS NULL",
                                Double.class,
                                fixture.rider()))
                .containsExactly((Double) null);
        riderDevices.shift(token, "OFF_DUTY");
        assertThat(riderDevices.workspace(token).locationStatus()).isEqualTo("OFF_SHIFT");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void riderNavigationUsesConfirmedPinOfOnlyTheNextActiveStop() {
        var fixture = tripFixture(3);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        assertThat(deliveryTrips.riderTrips(fixture.token()).getFirst().stops())
                .allSatisfy(
                        stop -> {
                            assertThat(stop.latitude()).isNull();
                            assertThat(stop.longitude()).isNull();
                            assertThat(stop.customerPhone()).isNull();
                        });
        deliveryTrips.decide(fixture.token(), trip, true);
        assertThat(deliveryTrips.riderTrips(fixture.token()).getFirst().stops())
                .allSatisfy(
                        stop -> {
                            assertThat(stop.latitude()).isNull();
                            assertThat(stop.longitude()).isNull();
                            assertThat(stop.customerPhone()).isEqualTo("9999999999");
                        });
        // Simulate the persisted state after dispatch, without the pickup-code workflow.
        jdbc.update("UPDATE delivery_trips SET state='IN_PROGRESS' WHERE id=?", trip);
        jdbc.update(
                "UPDATE orders SET order_status='OUT_FOR_DELIVERY' WHERE id IN"
                        + " (SELECT order_id FROM delivery_trip_stops WHERE trip_id=?)",
                trip);
        var stops = deliveryTrips.riderTrips(fixture.token()).getFirst().stops();
        var next = stops.getFirst();
        assertThat(next.latitude()).isEqualTo(26.801);
        assertThat(next.longitude())
                .isEqualTo(
                        jdbc.queryForObject(
                                "SELECT longitude FROM delivery_order_points WHERE order_id=?",
                                Double.class,
                                next.orderId()));
        assertThat(stops.subList(1, stops.size()))
                .allSatisfy(
                        stop -> {
                            assertThat(stop.latitude()).isNull();
                            assertThat(stop.longitude()).isNull();
                        });
        assertThat(deliveryTrips.staffBoard(fixture.branch()).getFirst().stops())
                .allSatisfy(
                        stop -> {
                            assertThat(stop.latitude()).isNull();
                            assertThat(stop.longitude()).isNull();
                        });
        jdbc.update("UPDATE orders SET order_status='DELIVERED' WHERE id=?", next.orderId());
        var remaining = deliveryTrips.riderTrips(fixture.token()).getFirst().stops();
        assertThat(remaining.getFirst().latitude()).isNull();
        assertThat(remaining.get(1).longitude())
                .isEqualTo(
                        jdbc.queryForObject(
                                "SELECT longitude FROM delivery_order_points WHERE order_id=?",
                                Double.class,
                                remaining.get(1).orderId()));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void groupedTripReservesAllOrdersAndBlocksDispatchAfterRiderLogout() {
        var fixture = tripFixture(3);
        long branch = fixture.branch(), window = fixture.window(), rider = fixture.rider();
        String token = fixture.token();
        List<Long> ids = fixture.ids();
        long sample = System.currentTimeMillis();
        riderDevices.location(token, 26.8, 84.1, sample, 10);
        riderDevices.location(token, 27.0, 85.0, sample - 1000, 10);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT latitude FROM rider_devices WHERE rider_id=?",
                                Double.class,
                                rider))
                .isEqualTo(26.8);
        assertThatThrownBy(() -> riderDevices.location(token, 26.8, 84.1, sample - 121000, 10))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        // A physically returned parcel has no active partner custody and must survive
        // candidate discovery, offer validation and rider acceptance.
        jdbc.update(
                """
INSERT INTO delivery_partner_fallback(order_id,booking_key,reference,state,updated_by)
VALUES (?,?,?,'RETURNED',?)
""",
                ids.getFirst(),
                UUID.randomUUID(),
                "TEST-RETURN-" + UUID.randomUUID(),
                deviceAuthorization.getCurrentStaff().getId());
        var proposal = deliveryTrips.preview(branch);
        assertThat(proposal.plan().trips()).hasSize(1);
        assertThat(proposal.plan().trips().getFirst().stops()).hasSize(3);
        var offered = deliveryTrips.offer(branch);
        assertThat(offered).hasSize(1);
        assertThat(deliveryTrips.offer(branch)).isEmpty();
        deliveryTrips.release(branch, offered.getFirst(), false);
        assertThat(deliveryTrips.riderTrips(token))
                .extracting(DeliveryTrips.TripView::state)
                .containsExactly("OFFERED");
        deliveryTrips.decide(token, offered.getFirst(), true);
        deliveryTrips.decide(token, offered.getFirst(), true);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?",
                                Integer.class,
                                offered.getFirst()))
                .isEqualTo(3);
        assertThatThrownBy(() -> pilot.requireAssignment(ids.getFirst()))
                .isInstanceOf(IllegalStateException.class);
        pilot.requireAssignment(ids.getFirst(), offered.getFirst());
        riderDevices.signOut(token);
        assertThatThrownBy(() -> riderDevices.shift(token, "ACTIVE"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(() -> pilot.requireAssignment(ids.getFirst()))
                .isInstanceOf(IllegalStateException.class);
        deliveryTrips.release(branch, offered.getFirst(), false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " active",
                                Integer.class,
                                offered.getFirst()))
                .isZero();
        long fallback =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Fallback') RETURNING id",
                        Long.class,
                        branch);
        jdbc.update(
                "INSERT INTO delivery_rider_availability(rider_id,window_id,available) VALUES"
                        + " (?,?,true)",
                fallback,
                window);
        pilot.assign(branch, ids.getFirst(), fallback);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT trip_id FROM delivery_pilot_assignments WHERE order_id=?",
                                UUID.class,
                                ids.getFirst()))
                .isNull();
        pilot.requireAssignment(ids.getFirst());
        long order = ids.getFirst();
        assertThatThrownBy(() -> pilot.recordSupervisorHandover(order, false, null))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.doThrow(
                        new org.springframework.security.access.AccessDeniedException("Denied"))
                .when(deviceAuthorization)
                .requirePermission(com.gokulsweets.restaurant.staff.PermissionName.BRANCH_MANAGE);
        assertThatThrownBy(
                        () ->
                                pilot.recordSupervisorHandover(
                                        order, false, "Rider and package verified"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        org.mockito.Mockito.doNothing()
                .when(deviceAuthorization)
                .requirePermission(com.gokulsweets.restaurant.staff.PermissionName.BRANCH_MANAGE);
        pilot.recordSupervisorHandover(order, false, "Rider and package verified");
        assertThatThrownBy(() -> pilot.requireSupervisorDeliveryOverride(order, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(
                        jdbc.queryForList(
                                "SELECT action FROM delivery_operations_audit WHERE order_id=?",
                                String.class,
                                order))
                .containsExactly("MANUAL_PICKUP_OVERRIDE");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void branchPickupRequiresTheAssignedPhoneAndExactPackageLabels() {
        var fixture = tripFixture(2);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        var code = tripPickupCodes.issue(fixture.token(), trip);
        assertThat(tripPickupCodes.issue(fixture.token(), trip)).isEqualTo(code);
        var correctOrders =
                deliveryTrips.board(fixture.branch()).stream()
                        .filter(value -> value.id().equals(trip))
                        .findFirst()
                        .orElseThrow()
                        .stops()
                        .stream()
                        .map(DeliveryTrips.StopView::orderNumber)
                        .toList();
        long otherRider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,'Other"
                                + " rider') RETURNING id",
                        Long.class,
                        fixture.branch());
        String other = "Bearer " + riderDevices.enroll(fixture.branch(), otherRider).token();
        riderDevices.shift(other, "ACTIVE");
        assertThatThrownBy(() -> tripPickupCodes.issue(other, trip))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(
                        () ->
                                deliveryTrips.lockForDispatch(
                                        fixture.branch(),
                                        trip,
                                        new DeliveryTrips.PickupManifest(
                                                code.code(), List.of("WRONG-ORDER"))))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        String wrong = "000000".equals(code.code()) ? "111111" : "000000";
        assertThatThrownBy(
                        () ->
                                deliveryTrips.lockForDispatch(
                                        fixture.branch(),
                                        trip,
                                        new DeliveryTrips.PickupManifest(wrong, correctOrders)))
                .isInstanceOf(
                        com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT failed_attempts FROM delivery_trip_pickup_codes WHERE"
                                        + " trip_id=?",
                                Integer.class,
                                trip))
                .isEqualTo(1);
        jdbc.update(
                "UPDATE delivery_trip_pickup_codes SET failed_attempts=5 WHERE trip_id=?", trip);
        var locked = tripPickupCodes.issue(fixture.token(), trip);
        assertThat(locked.code()).isNull();
        assertThat(locked.expiresAt()).isEqualTo(code.expiresAt());
        assertThatThrownBy(
                        () ->
                                deliveryTrips.lockForDispatch(
                                        fixture.branch(),
                                        trip,
                                        new DeliveryTrips.PickupManifest(
                                                code.code(), correctOrders)))
                .isInstanceOf(
                        com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class)
                .hasMessageContaining("Too many tries");
        jdbc.update(
                "UPDATE delivery_trip_pickup_codes SET expires_at=clock_timestamp() WHERE"
                        + " trip_id=?",
                trip);
        var renewed = tripPickupCodes.issue(fixture.token(), trip);
        assertThat(renewed.code()).matches("[0-9]{6}");

        assertThat(
                        deliveryTrips.lockForDispatch(
                                fixture.branch(),
                                trip,
                                new DeliveryTrips.PickupManifest(renewed.code(), correctOrders)))
                .extracting(DeliveryTrips.StopView::orderNumber)
                .containsExactlyInAnyOrderElementsOf(correctOrders);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trip_pickup_codes WHERE trip_id=?",
                                Integer.class,
                                trip))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void staffIssuedPickupCodeIsPrivateAndRiderCommitsCustodyOnce() {
        var fixture = tripFixture(2);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        var labels =
                deliveryTrips.board(fixture.branch()).getFirst().stops().stream()
                        .map(DeliveryTrips.StopView::orderNumber)
                        .toList();
        assertThatThrownBy(
                        () ->
                                deliveryTrips.issueStaffPickup(
                                        fixture.branch(),
                                        trip,
                                        new DeliveryTrips.PickupManifest(null, List.of("WRONG"))))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var proof =
                deliveryTrips.issueStaffPickup(
                        fixture.branch(), trip, new DeliveryTrips.PickupManifest(null, labels));
        assertThat(proof.code()).matches("[0-9]{6}");
        var wrong = "000000".equals(proof.code()) ? "111111" : "000000";
        assertThatThrownBy(
                        () ->
                                tripController.confirmPickup(
                                        fixture.token(),
                                        trip,
                                        new DeliveryTrips.PickupManifest(wrong, null)))
                .isInstanceOf(
                        com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class);
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_status FROM orders WHERE id IN (SELECT order_id FROM"
                                        + " delivery_trip_stops WHERE trip_id=?)",
                                String.class,
                                trip))
                .containsOnly("READY_FOR_DELIVERY");
        var manifest = new DeliveryTrips.PickupManifest(proof.code(), null);
        tripController.confirmPickup(fixture.token(), trip, manifest);
        tripController.confirmPickup(fixture.token(), trip, manifest);
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_status FROM orders WHERE id IN (SELECT order_id FROM"
                                        + " delivery_trip_stops WHERE trip_id=?)",
                                String.class,
                                trip))
                .containsOnly("OUT_FOR_DELIVERY");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trip_pickup_codes WHERE trip_id=?",
                                Integer.class,
                                trip))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void legacyRiderCanSwitchStaffProofWithoutResettingExpiryOrAttempts() {
        var fixture = tripFixture(2);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        var labels =
                deliveryTrips.board(fixture.branch()).getFirst().stops().stream()
                        .map(DeliveryTrips.StopView::orderNumber)
                        .toList();
        var manifest = new DeliveryTrips.PickupManifest(null, labels);
        var staffProof = deliveryTrips.issueStaffPickup(fixture.branch(), trip, manifest);
        jdbc.update(
                "UPDATE delivery_trip_pickup_codes SET failed_attempts=2 WHERE trip_id=?", trip);
        var riderProof = tripPickupCodes.issue(fixture.token(), trip);
        assertThat(riderProof.code()).matches("[0-9]{6}").isNotEqualTo(staffProof.code());
        assertThat(riderProof.expiresAt()).isEqualTo(staffProof.expiresAt());
        assertThat(deliveryTrips.issueStaffPickup(fixture.branch(), trip, manifest).code())
                .isNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT failed_attempts FROM delivery_trip_pickup_codes WHERE"
                                        + " trip_id=?",
                                Integer.class,
                                trip))
                .isEqualTo(2);
        assertThat(
                        deliveryTrips.lockForDispatch(
                                fixture.branch(),
                                trip,
                                new DeliveryTrips.PickupManifest(riderProof.code(), labels)))
                .extracting(DeliveryTrips.StopView::orderNumber)
                .containsExactlyInAnyOrderElementsOf(labels);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void dispatchPreviewSkipsRoutingWithoutOrdersOrEligibleRiders() {
        var empty = tripFixture(0);
        org.mockito.Mockito.clearInvocations(routing);
        assertThat(deliveryTrips.preview(empty.branch()).plan().trips()).isEmpty();
        org.mockito.Mockito.verify(routing, org.mockito.Mockito.never())
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());

        var ineligible = tripFixture(1);
        jdbc.update(
                "UPDATE delivery_rider_availability SET available=false WHERE rider_id=? AND"
                        + " window_id=?",
                ineligible.rider(),
                ineligible.window());
        org.mockito.Mockito.clearInvocations(routing);
        var preview = deliveryTrips.preview(ineligible.branch());
        assertThat(preview.canOffer()).isTrue();
        assertThat(preview.plan().trips()).isEmpty();
        assertThat(preview.attention()).containsAll(ineligible.ids());
        org.mockito.Mockito.verify(routing, org.mockito.Mockito.never())
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
    }

    private record TripFixture(
            long branch,
            long window,
            long rider,
            String token,
            LocalDateTime local,
            List<Long> ids) {}

    private TripFixture tripFixture(int count) {
        var owner = user("OWNER_ADMIN");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,latitude,longitude) VALUES (?,'Trip"
                                + " fixture',26.8,84.1) RETURNING id",
                        Long.class,
                        UUID.randomUUID().toString());
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
VALUES (?,'Trip test','274407','00:00','23:59',true,false) RETURNING id
""",
                        Long.class,
                        branch);
        var local = LocalDateTime.now(ZoneId.of("Asia/Kolkata"));
        org.junit.jupiter.api.Assumptions.assumeTrue(
                local.toLocalTime().isBefore(java.time.LocalTime.of(23, 38)));
        long window =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
VALUES (?,?,?,?,40,30,false) RETURNING id
""",
                        Long.class,
                        zone,
                        local.toLocalDate(),
                        local.toLocalTime().isBefore(java.time.LocalTime.of(0, 1))
                                ? java.time.LocalTime.MIDNIGHT
                                : local.toLocalTime().minusMinutes(1),
                        local.toLocalTime().isAfter(java.time.LocalTime.of(23, 8))
                                ? java.time.LocalTime.of(23, 59)
                                : local.toLocalTime().plusMinutes(50));
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) ids.add(tripOrder(branch, window, local, i));
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,'Trip"
                                + " rider') RETURNING id",
                        Long.class,
                        branch);
        jdbc.update(
                "INSERT INTO delivery_rider_availability(rider_id,window_id,available) VALUES"
                        + " (?,?,true)",
                rider,
                window);
        String token = "Bearer " + riderDevices.enroll(branch, rider).token();
        riderDevices.shift(token, "ACTIVE");
        long sample = System.currentTimeMillis();
        riderDevices.location(token, 26.8, 84.1, sample, 10);
        return new TripFixture(branch, window, rider, token, local, ids);
    }

    private long tripOrder(long branch, long window, LocalDateTime local, int index) {
        String hold = UUID.randomUUID().toString();
        jdbc.update(
                "INSERT INTO"
                    + " delivery_rider_holds(hold_key,window_id,request_fingerprint,state,expires_at)"
                    + " VALUES (?,?,repeat('0',64),'COMMITTED',clock_timestamp()+interval '1"
                    + " hour')",
                hold,
                window);
        long id =
                jdbc.queryForObject(
                        """
INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,total_amount,order_status,reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,delivery_address_line,delivery_locality,delivery_postal_code,updated_at)
VALUES (?,?,'Fixture','9999999999',100,'READY_FOR_DELIVERY',?,'DELIVERY',?,?,'Test address','Test','274407',?) RETURNING id
""",
                        Long.class,
                        "TRIP-" + UUID.randomUUID(),
                        branch,
                        local.plusMinutes(15),
                        window,
                        hold,
                        local);
        jdbc.update(
                "INSERT INTO delivery_order_points(order_id,latitude,longitude) VALUES"
                        + " (?,26.801,?)",
                id,
                84.101 + index * 0.0001);
        return id;
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void rollingRevisionIncludesLaterOrdersAndRetiresOldOffer() {
        var fixture = tripFixture(1);
        long id = fixture.ids().getFirst();
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 5 : 15),
                id);
        UUID first = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), first, true);
        for (int index = 1; index < 3; index++) {
            long next = tripOrder(fixture.branch(), fixture.window(), fixture.local(), index);
            jdbc.update(
                    "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                    fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 8 : 20),
                    next);
        }
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff())
                .thenThrow(
                        new org.springframework.security.access.AccessDeniedException(
                                "No staff session"));
        var offers = deliveryTrips.offerBranch(fixture.branch());
        assertThat(offers).hasSize(1);
        UUID revised = offers.getFirst();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, first))
                .isEqualTo("ACCEPTED");
        var view =
                deliveryTrips.riderTrips(fixture.token()).stream()
                        .filter(t -> t.id().equals(revised))
                        .findFirst()
                        .orElseThrow();
        assertThat(view.revisionOf()).isEqualTo(first);
        assertThat(view.stops()).hasSize(3);
        deliveryTrips.decide(fixture.token(), first, true);
        deliveryTrips.decide(fixture.token(), revised, true);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, first))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?"
                                        + " AND state='ASSIGNED'",
                                Integer.class,
                                revised))
                .isEqualTo(3);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void successfullyRevisedTripCanImmediatelyExpandAgain() {
        var fixture = tripFixture(1);
        long initial = fixture.ids().getFirst();
        var ready = fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 5 : 15);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready,
                initial);
        UUID first = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), first, true);
        long second = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 1);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready.plusMinutes(1),
                second);
        UUID revision = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), revision, true);
        long third = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 2);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready.plusMinutes(2),
                third);
        UUID expanded = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT revision_of FROM delivery_trips WHERE id=?",
                                UUID.class,
                                expanded))
                .isEqualTo(revision);
        deliveryTrips.decide(fixture.token(), expanded, true);
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_pilot_assignments WHERE trip_id=?"
                                        + " AND state='ASSIGNED'",
                                Long.class,
                                expanded))
                .containsExactlyInAnyOrder(initial, second, third);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trips WHERE branch_id=? AND"
                                        + " state='ACCEPTED'",
                                Integer.class,
                                fixture.branch()))
                .isEqualTo(1);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void movedIdleRiderCannotAcceptUnreachablePickup() {
        var fixture = tripFixture(1);
        UUID trip = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        jdbc.update(
                "UPDATE rider_devices SET"
                        + " latitude=27.8,longitude=85.1,location_at=clock_timestamp() WHERE"
                        + " rider_id=?",
                fixture.rider());
        assertThatThrownBy(() -> deliveryTrips.decide(fixture.token(), trip, true))
                .isInstanceOfSatisfying(
                        org.springframework.web.server.ResponseStatusException.class,
                        error -> assertThat(error.getReason()).contains("Pickup travel"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, trip))
                .isEqualTo("OFFERED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?",
                                Integer.class,
                                trip))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void feasiblePickupDelayMovesDepartureAndAllStopEtasTogether() {
        var fixture = tripFixture(2);
        UUID trip = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        long departure =
                jdbc.queryForObject(
                        "SELECT extract(epoch FROM depart_at)::bigint FROM delivery_trips WHERE"
                                + " id=?",
                        Long.class,
                        trip);
        var etas =
                jdbc.queryForList(
                        "SELECT extract(epoch FROM eta)::bigint FROM delivery_trip_stops WHERE"
                                + " trip_id=? ORDER BY order_id",
                        Long.class,
                        trip);
        jdbc.update(
                "UPDATE rider_devices SET latitude=26.805,location_at=clock_timestamp() WHERE"
                        + " rider_id=?",
                fixture.rider());
        deliveryTrips.decide(fixture.token(), trip, true);
        long updatedDeparture =
                jdbc.queryForObject(
                        "SELECT extract(epoch FROM depart_at)::bigint FROM delivery_trips WHERE"
                                + " id=?",
                        Long.class,
                        trip);
        assertThat(updatedDeparture).isGreaterThan(departure);
        assertThat(
                        jdbc.queryForList(
                                "SELECT extract(epoch FROM eta)::bigint FROM delivery_trip_stops"
                                        + " WHERE trip_id=? ORDER BY order_id",
                                Long.class,
                                trip))
                .containsExactlyElementsOf(
                        etas.stream().map(eta -> eta + updatedDeparture - departure).toList());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void acceptedIdleRiderMovingOutOfReachIsReleased() {
        var fixture = tripFixture(1);
        UUID trip = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        jdbc.update(
                "UPDATE rider_devices SET"
                        + " latitude=27.8,longitude=85.1,location_at=clock_timestamp() WHERE"
                        + " rider_id=?",
                fixture.rider());
        deliveryTrips.release(fixture.branch(), trip, false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, trip))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?"
                                        + " AND state='ASSIGNED'",
                                Integer.class,
                                trip))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void heartbeatCannotSubstituteForFreshGpsAtGroupedPickup() {
        var fixture = tripFixture(2);
        UUID trip = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        jdbc.update(
                "UPDATE rider_devices SET location_at=clock_timestamp()-interval '3"
                        + " minutes',last_seen=clock_timestamp() WHERE rider_id=?",
                fixture.rider());
        assertThatThrownBy(() -> pilot.requireAssignment(fixture.ids().getFirst(), trip))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("location");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, trip))
                .isEqualTo("ACCEPTED");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void locationChangingDuringRoutingCannotReserveStalePlan() {
        var fixture = tripFixture(1);
        org.mockito.Mockito.doAnswer(
                        invocation -> {
                            var result = invocation.callRealMethod();
                            jdbc.update(
                                    "UPDATE rider_devices SET"
                                        + " latitude=27.8,longitude=85.1,location_at=clock_timestamp()"
                                        + " WHERE rider_id=?",
                                    fixture.rider());
                            return result;
                        })
                .when(routing)
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
        assertThat(deliveryTrips.offerBranch(fixture.branch())).isEmpty();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trips WHERE branch_id=?",
                                Integer.class,
                                fixture.branch()))
                .isZero();
    }

    private record FutureOffer(TripFixture fixture, UUID running, UUID offered) {}

    private FutureOffer futureOffer() {
        var fixture = tripFixture(1);
        UUID running = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), running, true);
        deliveryTrips.lockForDispatch(fixture.branch(), running);
        long order = fixture.ids().getFirst();
        pilot.requireAssignment(order, running);
        jdbc.update("UPDATE orders SET order_status='OUT_FOR_DELIVERY' WHERE id=?", order);
        pilot.recordTransition(order, "DISPATCHED");
        jdbc.update(
                "UPDATE delivery_trips SET return_at=clock_timestamp()+interval '5 minutes' WHERE"
                        + " id=?",
                running);
        tripOrder(fixture.branch(), fixture.window(), fixture.local(), 1);
        UUID offered = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        return new FutureOffer(fixture, running, offered);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void acceptanceRejectsReturnThatSlipsInsidePickupBuffer() {
        var offer = futureOffer();
        jdbc.update(
                """
UPDATE delivery_trips SET return_at=(SELECT depart_at-interval '119 seconds'
 FROM delivery_trips WHERE id=?) WHERE id=?
""",
                offer.offered(),
                offer.running());
        assertThatThrownBy(
                        () -> deliveryTrips.decide(offer.fixture().token(), offer.offered(), true))
                .isInstanceOfSatisfying(
                        org.springframework.web.server.ResponseStatusException.class,
                        error -> {
                            assertThat(error.getStatusCode().value()).isEqualTo(409);
                            assertThat(error.getReason()).contains("Previous trip return");
                        });
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                offer.offered()))
                .isEqualTo("OFFERED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?",
                                Integer.class,
                                offer.offered()))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void delayedRunningTripCannotReplacePreviouslyAcceptedFutureTrip() {
        var offer = futureOffer();
        deliveryTrips.decide(offer.fixture().token(), offer.offered(), true);
        long newOrder =
                tripOrder(
                        offer.fixture().branch(),
                        offer.fixture().window(),
                        offer.fixture().local(),
                        2);
        UUID revision = deliveryTrips.offerBranch(offer.fixture().branch()).getFirst();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT revision_of FROM delivery_trips WHERE id=?",
                                UUID.class,
                                revision))
                .isEqualTo(offer.offered());
        jdbc.update(
                """
UPDATE delivery_trips SET return_at=(SELECT depart_at-interval '119 seconds'
 FROM delivery_trips WHERE id=?) WHERE id=?
""",
                revision,
                offer.running());
        assertThatThrownBy(() -> deliveryTrips.decide(offer.fixture().token(), revision, true))
                .isInstanceOfSatisfying(
                        org.springframework.web.server.ResponseStatusException.class,
                        error -> assertThat(error.getReason()).contains("Previous trip return"));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                offer.offered()))
                .isEqualTo("ACCEPTED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?"
                                        + " AND state='ASSIGNED'",
                                Integer.class,
                                offer.offered()))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE order_id=?",
                                Integer.class,
                                newOrder))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void acceptanceAndRevalidationShareExactPickupBufferBoundary() {
        var offer = futureOffer();
        jdbc.update(
                """
UPDATE delivery_trips SET return_at=(SELECT depart_at-interval '120 seconds'
 FROM delivery_trips WHERE id=?) WHERE id=?
""",
                offer.offered(),
                offer.running());
        deliveryTrips.decide(offer.fixture().token(), offer.offered(), true);
        deliveryTrips.release(offer.fixture().branch(), offer.offered(), false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                offer.offered()))
                .isEqualTo("ACCEPTED");
        jdbc.update(
                "UPDATE delivery_trips SET return_at=return_at+interval '1 second' WHERE id=?",
                offer.running());
        deliveryTrips.release(offer.fixture().branch(), offer.offered(), false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                offer.offered()))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                offer.running()))
                .isEqualTo("IN_PROGRESS");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void declinedAdditionDoesNotPenalizeExistingCommittedStop() {
        var fixture = tripFixture(1);
        long initial = fixture.ids().getFirst();
        var ready = fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 5 : 15);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready,
                initial);
        UUID first = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), first, true);
        long rejected = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 1);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready.plusMinutes(1),
                rejected);
        UUID declined = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), declined, false);
        long fresh = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 2);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready.plusMinutes(2),
                fresh);
        UUID revision = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_trip_stops WHERE trip_id=?",
                                Long.class,
                                revision))
                .containsExactlyInAnyOrder(initial, fresh);
        deliveryTrips.decide(fixture.token(), revision, true);
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_pilot_assignments WHERE trip_id=?"
                                        + " AND state='ASSIGNED'",
                                Long.class,
                                revision))
                .containsExactlyInAnyOrder(initial, fresh);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void latePreparationRejectsRevisionWithoutLosingOriginalAssignment() {
        var fixture = tripFixture(1);
        long originalOrder = fixture.ids().getFirst();
        var ready = fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 5 : 15);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready,
                originalOrder);
        UUID first = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), first, true);

        long added = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 1);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                ready.plusMinutes(2),
                added);
        UUID revised = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        jdbc.update(
                """
UPDATE orders SET estimated_ready_at=(SELECT depart_at AT TIME ZONE 'Asia/Kolkata'
    + interval '5 minutes' FROM delivery_trips WHERE id=?) WHERE id=?
""",
                revised,
                added);

        // Exercise the real service transaction so the original trip is checked after rollback.
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();
        org.springframework.test.context.transaction.TestTransaction.end();
        try {
            assertThatThrownBy(() -> deliveryTrips.decide(fixture.token(), revised, true))
                    .isInstanceOfSatisfying(
                            org.springframework.web.server.ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode().value()).isEqualTo(409));
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT state FROM delivery_trips WHERE id=?",
                                    String.class,
                                    first))
                    .isEqualTo("ACCEPTED");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT state FROM delivery_trips WHERE id=?",
                                    String.class,
                                    revised))
                    .isEqualTo("OFFERED");
            assertThat(
                            jdbc.queryForObject(
                                    """
SELECT count(*) FROM delivery_pilot_assignments
WHERE trip_id=? AND order_id=? AND state='ASSIGNED'
""",
                                    Integer.class,
                                    first,
                                    originalOrder))
                    .isEqualTo(1);
            assertThat(
                            jdbc.queryForObject(
                                    """
SELECT count(*) FROM delivery_trip_stops WHERE trip_id=? AND active
""",
                                    Integer.class,
                                    first))
                    .isEqualTo(1);
            assertThat(
                            jdbc.queryForObject(
                                    """
SELECT count(*) FROM delivery_pilot_assignments WHERE order_id=?
""",
                                    Integer.class,
                                    added))
                    .isZero();

            // A fresh, feasible estimate permits the same pending revision to be accepted.
            jdbc.update(
                    "UPDATE orders SET estimated_ready_at=? WHERE id=?",
                    ready.plusMinutes(2),
                    added);
            deliveryTrips.decide(fixture.token(), revised, true);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT state FROM delivery_trips WHERE id=?",
                                    String.class,
                                    first))
                    .isEqualTo("CANCELLED");
            assertThat(
                            jdbc.queryForObject(
                                    """
SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=? AND state='ASSIGNED'
""",
                                    Integer.class,
                                    revised))
                    .isEqualTo(2);
        } finally {
            transactions.executeWithoutResult(
                    status -> {
                        for (UUID trip : List.of(revised, first)) {
                            jdbc.update("DELETE FROM delivery_trip_events WHERE trip_id=?", trip);
                            jdbc.update(
                                    "DELETE FROM delivery_pilot_assignments WHERE trip_id=?", trip);
                            jdbc.update("DELETE FROM delivery_trip_stops WHERE trip_id=?", trip);
                            jdbc.update("DELETE FROM delivery_trips WHERE id=?", trip);
                        }
                        for (long order : List.of(originalOrder, added)) {
                            String hold =
                                    jdbc.queryForObject(
                                            "SELECT delivery_hold_key FROM orders WHERE id=?",
                                            String.class,
                                            order);
                            jdbc.update("DELETE FROM orders WHERE id=?", order);
                            jdbc.update("DELETE FROM delivery_rider_holds WHERE hold_key=?", hold);
                        }
                        jdbc.update(
                                "DELETE FROM delivery_rider_availability WHERE rider_id=?",
                                fixture.rider());
                        jdbc.update("DELETE FROM rider_devices WHERE rider_id=?", fixture.rider());
                        jdbc.update(
                                "DELETE FROM delivery_pilot_riders WHERE id=?", fixture.rider());
                        jdbc.update(
                                "DELETE FROM delivery_capacity_windows WHERE id=?",
                                fixture.window());
                        jdbc.update(
                                "DELETE FROM delivery_zones WHERE branch_id=?", fixture.branch());
                        jdbc.update("DELETE FROM branches WHERE id=?", fixture.branch());
                    });
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void declinedOrExpiredRevisionPreservesOriginalCommitment() {
        var fixture = tripFixture(1);
        long id = fixture.ids().getFirst();
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 5 : 15),
                id);
        UUID original = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), original, true);
        long added = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 1);
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',estimated_ready_at=? WHERE id=?",
                fixture.local().plusMinutes(fixture.local().getHour() == 23 ? 8 : 20),
                added);
        UUID amendment = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), amendment, false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                original))
                .isEqualTo("ACCEPTED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT trip_id FROM delivery_pilot_assignments WHERE order_id=?",
                                UUID.class,
                                id))
                .isEqualTo(original);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trip_stops WHERE order_id=? AND"
                                        + " active",
                                Integer.class,
                                added))
                .isZero();
        assertThat(deliveryTrips.offerBranch(fixture.branch())).isEmpty();
        jdbc.update(
                "UPDATE delivery_trips SET updated_at=clock_timestamp()-interval '3 minutes' WHERE"
                        + " id=?",
                amendment);
        UUID expired = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        jdbc.update(
                "UPDATE delivery_trips SET offer_expires_at=clock_timestamp()-interval '1 second'"
                        + " WHERE id=?",
                expired);
        deliveryTrips.expire();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                original))
                .isEqualTo("ACCEPTED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trip_stops WHERE order_id=? AND"
                                        + " active",
                                Integer.class,
                                added))
                .isZero();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void rescueTransfersOnlyUndeliveredStopsAndPreservesInventoryState() {
        var fixture = tripFixture(3);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        deliveryTrips.lockForDispatch(fixture.branch(), trip);
        for (long id : fixture.ids()) {
            pilot.requireAssignment(id, trip);
            jdbc.update("UPDATE orders SET order_status='OUT_FOR_DELIVERY' WHERE id=?", id);
            pilot.recordTransition(id, "DISPATCHED");
        }
        for (long id : fixture.ids())
            jdbc.update("INSERT INTO order_pickup_codes(order_id,code) VALUES (?,'1234')", id);
        long first = fixture.ids().getFirst();
        completion.complete(fixture.token(), trip, first, "1234");
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Rescue') RETURNING id",
                        Long.class,
                        fixture.branch());
        String token = "Bearer " + riderDevices.enroll(fixture.branch(), rider).token();
        riderDevices.shift(token, "ACTIVE");
        UUID replacement =
                deliveryTrips.rescue(
                        fixture.branch(),
                        trip,
                        new DeliveryTrips.Rescue(
                                rider,
                                true,
                                "Vehicle breakdown; handover verified",
                                new java.math.BigDecimal("15"),
                                new java.math.BigDecimal("35"),
                                List.of(12, 20)));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, trip))
                .isEqualTo("RESCUED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT trip_id FROM delivery_pilot_assignments WHERE order_id=?",
                                UUID.class,
                                first))
                .isEqualTo(trip);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_pilot_assignments WHERE trip_id=?"
                                        + " AND state='DISPATCHED'",
                                Integer.class,
                                replacement))
                .isEqualTo(2);
        long next = fixture.ids().get(1);
        assertThatThrownBy(() -> completion.complete(fixture.token(), trip, next, "1234"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        completion.complete(token, replacement, next, "1234");
        completion.complete(token, replacement, fixture.ids().getLast(), "1234");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?",
                                String.class,
                                replacement))
                .isEqualTo("COMPLETED");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void infeasibleEarliestOrdersDoNotBlockThirteenth() {
        var fixture = tripFixture(1);
        long zone =
                jdbc.queryForObject(
                        "SELECT zone_id FROM delivery_capacity_windows WHERE id=?",
                        Long.class,
                        fixture.window());
        long unavailable =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
VALUES (?,?,?,?,40,30,false) RETURNING id
""",
                        Long.class,
                        zone,
                        fixture.local().toLocalDate(),
                        fixture.local().toLocalTime().isBefore(java.time.LocalTime.of(0, 1))
                                ? java.time.LocalTime.MIDNIGHT
                                : fixture.local().toLocalTime().minusMinutes(1),
                        fixture.local().toLocalTime().isAfter(java.time.LocalTime.of(23, 24))
                                ? java.time.LocalTime.of(23, 49)
                                : fixture.local().toLocalTime().plusMinutes(35));
        for (int i = 0; i < 12; i++)
            tripOrder(fixture.branch(), unavailable, fixture.local(), i + 1);
        var preview = deliveryTrips.preview(fixture.branch());
        assertThat(preview.plan().trips()).hasSize(1);
        assertThat(preview.plan().trips().getFirst().stops())
                .extracting(com.gokulsweets.restaurant.delivery.TripOptimizer.Stop::orderId)
                .containsExactly(fixture.ids().getLast());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void repeatedPreviewDoesNotAdvanceDispatchCursorAndEmptyPageDoes() {
        var fixture = tripFixture(2);
        long unavailable =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
SELECT zone_id,service_date,starts_at,ends_at-interval '5 minutes',100,0,false
FROM delivery_capacity_windows WHERE id=? RETURNING id
""",
                        Long.class,
                        fixture.window());
        for (int i = 0; i < 59; i++)
            tripOrder(fixture.branch(), unavailable, fixture.local(), i + 2);
        for (int i = 0; i < 3; i++) {
            var preview = deliveryTrips.preview(fixture.branch());
            assertThat(preview.plan().trips())
                    .singleElement()
                    .satisfies(
                            trip ->
                                    assertThat(trip.stops())
                                            .extracting(
                                                    com.gokulsweets.restaurant.delivery
                                                                    .TripOptimizer.Stop
                                                            ::orderId)
                                            .containsExactly(fixture.ids().getFirst()));
        }
        UUID first = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_trip_stops WHERE trip_id=?",
                                Long.class,
                                first))
                .containsExactly(fixture.ids().getFirst());
        deliveryTrips.decide(fixture.token(), first, false);
        // The first page is now full but has no eligible order (59 unavailable + declined).
        assertThat(deliveryTrips.offerBranch(fixture.branch())).isEmpty();
        for (int i = 0; i < 2; i++) {
            assertThat(deliveryTrips.preview(fixture.branch()).plan().trips())
                    .singleElement()
                    .satisfies(
                            trip ->
                                    assertThat(trip.stops())
                                            .extracting(
                                                    com.gokulsweets.restaurant.delivery
                                                                    .TripOptimizer.Stop
                                                            ::orderId)
                                            .containsExactly(fixture.ids().getLast()));
        }
        UUID next = deliveryTrips.offerBranch(fixture.branch()).getFirst();
        assertThat(
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_trip_stops WHERE trip_id=?",
                                Long.class,
                                next))
                .containsExactly(fixture.ids().getLast());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void overdueOrdersDoNotStarveNewOnes() {
        var fixture = tripFixture(13);
        for (long id : fixture.ids().subList(0, 12))
            jdbc.update(
                    "UPDATE orders SET updated_at=? WHERE id=?", fixture.local().minusHours(1), id);
        var preview = deliveryTrips.preview(fixture.branch());
        assertThat(preview.attention()).containsAll(fixture.ids().subList(0, 12));
        assertThat(preview.plan().trips()).hasSize(1);
        assertThat(preview.plan().trips().getFirst().stops())
                .extracting(com.gokulsweets.restaurant.delivery.TripOptimizer.Stop::orderId)
                .containsExactly(fixture.ids().getLast());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void delayedInvalidPushCannotRemoveRenewedRegistration() {
        var fixture = tripFixture(1);
        String token = "provider-token-" + UUID.randomUUID();
        riderPush.register(fixture.token(), "ANDROID", token);
        UUID oldGeneration =
                jdbc.queryForObject(
                        "SELECT registration_generation FROM rider_push_devices WHERE rider_id=?",
                        UUID.class,
                        fixture.rider());
        UUID offer = deliveryTrips.offer(fixture.branch()).getFirst();
        var transport =
                com.gokulsweets.restaurant.staff.notification.RiderPushTestTransport.invalid(
                        token, offer, () -> riderPush.register(fixture.token(), "ANDROID", token));
        var worker =
                new com.gokulsweets.restaurant.staff.notification.RiderOfferPush(
                        riderDevices, deliveryTrips, transport, jdbc);
        worker.dispatch();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT registration_generation FROM rider_push_devices WHERE"
                                        + " rider_id=?",
                                UUID.class,
                                fixture.rider()))
                .isNotEqualTo(oldGeneration);
        assertThat(riderPush.health(fixture.token()).registered()).isTrue();
        // A response for the current generation still removes an invalid token.
        jdbc.update(
                "UPDATE rider_offer_push_outbox SET next_at=clock_timestamp() WHERE trip_id=?",
                offer);
        com.gokulsweets.restaurant.staff.notification.RiderPushTestTransport.currentInvalid(
                transport, token, offer);
        worker.dispatch();
        assertThat(riderPush.health(fixture.token()).registered()).isFalse();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void riderSnapshotNeverDisplaysExpiredOfferAsActionable() {
        var fixture = tripFixture(1);
        UUID offer = deliveryTrips.offer(fixture.branch()).getFirst();
        jdbc.update(
                "INSERT INTO rider_offer_push_outbox(trip_id) VALUES (?) ON CONFLICT DO NOTHING",
                offer);
        var active = tripController.rider(fixture.token()).getBody();
        assertThat(active.trips()).extracting(DeliveryTrips.TripView::id).contains(offer);
        assertThat(active.resolvedNotificationIds()).doesNotContain(offer);
        jdbc.update(
                "UPDATE delivery_trips SET offer_expires_at=clock_timestamp()-interval '1 second'"
                        + " WHERE id=?",
                offer);
        var expired = tripController.rider(fixture.token()).getBody();
        assertThat(expired.trips()).extracting(DeliveryTrips.TripView::id).doesNotContain(offer);
        assertThat(expired.resolvedNotificationIds()).contains(offer);
        assertThat(expired.serverTimeMillis()).isGreaterThanOrEqualTo(active.serverTimeMillis());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void riderPushRegistrationIsPrivateAndRevokedOnReapproval() {
        Object originalAccount = ReflectionTestUtils.getField(nativeTransport, "fcmAccount");
        Object originalApple = ReflectionTestUtils.getField(nativeTransport, "apnsKey");
        try {
            ReflectionTestUtils.setField(nativeTransport, "fcmAccount", "");
            ReflectionTestUtils.setField(nativeTransport, "apnsKey", "");
            var fixture = tripFixture(1);
            String token = "provider-token-" + UUID.randomUUID();
            riderPush.register(fixture.token(), "ANDROID", token);
            assertThat(riderPush.health(fixture.token()).registered()).isTrue();
            UUID offer = deliveryTrips.offer(fixture.branch()).getFirst();
            riderPush.dispatch();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT count(*) FROM rider_offer_push_outbox WHERE trip_id=?",
                                    Long.class,
                                    offer))
                    .isZero();
            ReflectionTestUtils.setField(nativeTransport, "fcmAccount", "not-valid-base64!");
            riderPush.dispatch();
            assertThat(deliveryTrips.resolvedOfferNotificationIds(fixture.token()))
                    .doesNotContain(offer);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT attempts FROM rider_offer_push_outbox WHERE trip_id=?",
                                    Integer.class,
                                    offer))
                    .isEqualTo(1);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT next_at<=clock_timestamp()+interval '12 seconds' FROM"
                                            + " rider_offer_push_outbox WHERE trip_id=?",
                                    Boolean.class,
                                    offer))
                    .isTrue();
            // A live lease must not be reclaimed before its deadline.
            jdbc.update(
                    "UPDATE rider_offer_push_outbox SET"
                        + " state='QUEUED',next_at=clock_timestamp()+interval '35 seconds' WHERE"
                        + " trip_id=?",
                    offer);
            riderPush.dispatch();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT attempts FROM rider_offer_push_outbox WHERE trip_id=?",
                                    Integer.class,
                                    offer))
                    .isEqualTo(1);
            // A successful provider delivery becomes eligible for the next reminder only when due.
            jdbc.update(
                    "UPDATE rider_offer_push_outbox SET state='SENT',failures=0,"
                            + " next_at=clock_timestamp() WHERE trip_id=?",
                    offer);
            riderPush.dispatch();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT attempts FROM rider_offer_push_outbox WHERE trip_id=?",
                                    Integer.class,
                                    offer))
                    .isEqualTo(2);
            deliveryTrips.decide(fixture.token(), offer, false);
            assertThat(tripController.rider(fixture.token()).getBody().resolvedNotificationIds())
                    .contains(offer);
            jdbc.update(
                    "UPDATE rider_offer_push_outbox SET state='SENT',failures=0,"
                            + " next_at=clock_timestamp() WHERE trip_id=?",
                    offer);
            riderPush.dispatch();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT attempts FROM rider_offer_push_outbox WHERE trip_id=?",
                                    Integer.class,
                                    offer))
                    .isEqualTo(2);
            riderDevices.signOut(fixture.token());
            assertThatThrownBy(() -> riderPush.health(fixture.token()))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            String replacement =
                    "Bearer " + riderDevices.enroll(fixture.branch(), fixture.rider()).token();
            assertThat(riderPush.health(replacement).registered()).isFalse();
        } finally {
            ReflectionTestUtils.setField(nativeTransport, "fcmAccount", originalAccount);
            ReflectionTestUtils.setField(nativeTransport, "apnsKey", originalApple);
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void riderCompletionFulfilsInventoryOnlyOnce() {
        var fixture = tripFixture(1);
        long id = fixture.ids().getFirst();
        String number =
                jdbc.queryForObject("SELECT order_number FROM orders WHERE id=?", String.class, id);
        long category =
                jdbc.queryForObject(
                        "INSERT INTO categories(code,name) VALUES (?,'Trip category') RETURNING id",
                        Long.class,
                        "TRIP-" + UUID.randomUUID());
        long product =
                jdbc.queryForObject(
                        "INSERT INTO products(code,category_id,name,base_price) VALUES (?,?,'Trip"
                                + " product',100) RETURNING id",
                        Long.class,
                        "TRIP-" + UUID.randomUUID(),
                        category);
        long branchProduct =
                jdbc.queryForObject(
                        "INSERT INTO branch_products(branch_id,product_id) VALUES (?,?) RETURNING"
                                + " id",
                        Long.class,
                        fixture.branch(),
                        product);
        long allocation =
                jdbc.queryForObject(
                        """
INSERT INTO inventory_daily_allocations(branch_product_id,service_date,status,inventory_unit,approved_quantity,ready_quantity,committed_quantity,created_at,updated_at)
VALUES (?,?,'APPROVED','PIECE',10,10,2,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP) RETURNING id
""",
                        Long.class,
                        branchProduct,
                        fixture.local().toLocalDate());
        jdbc.update(
                """
INSERT INTO inventory_reservations(allocation_id,reservation_key,order_number,quantity,status,created_at,updated_at)
VALUES (?,?,?,2,'CONFIRMED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
""",
                allocation,
                UUID.randomUUID().toString(),
                number);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        deliveryTrips.lockForDispatch(fixture.branch(), trip);
        pilot.requireAssignment(id, trip);
        jdbc.update("UPDATE orders SET order_status='OUT_FOR_DELIVERY' WHERE id=?", id);
        pilot.recordTransition(id, "DISPATCHED");
        jdbc.update("INSERT INTO order_pickup_codes(order_id,code) VALUES (?,'1234')", id);
        assertThatThrownBy(() -> completion.complete(fixture.token(), trip, id, "9999"))
                .isInstanceOf(
                        com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class);
        completion.complete(fixture.token(), trip, id, "1234");
        completion.complete(fixture.token(), trip, id, "1234");
        riderDevices.shift(fixture.token(), "OFF_DUTY");
        deliveryTrips.decide(fixture.token(), trip, true);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_trip_events WHERE trip_id=? AND"
                                        + " kind='ACCEPTED'",
                                Integer.class,
                                trip))
                .isEqualTo(1);
        // The test holds the outer transaction; production request completion flushes on commit.
        entities.flush();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM inventory_reservations WHERE order_number=?",
                                String.class,
                                number))
                .isEqualTo("FULFILLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT fulfilled_quantity FROM inventory_daily_allocations WHERE"
                                        + " id=?",
                                java.math.BigDecimal.class,
                                allocation))
                .isEqualByComparingTo("2");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM delivery_trips WHERE id=?", String.class, trip))
                .isEqualTo("COMPLETED");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void twoOnlineRidersCompeteForOneOrderAndDeclineReleasesIt() throws Exception {
        var fixture = tripFixture(1);
        long second =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Second claimant') RETURNING id",
                        Long.class,
                        fixture.branch());
        jdbc.update(
                "INSERT INTO delivery_rider_availability(rider_id,window_id,available) VALUES"
                        + " (?,?,true)",
                second,
                fixture.window());
        String other = "Bearer " + riderDevices.enroll(fixture.branch(), second).token();
        riderDevices.shift(other, "ACTIVE");
        riderDevices.location(other, 26.8, 84.1, System.currentTimeMillis(), 10);
        deliveryTrips.changeOfferRollout(fixture.branch(), true, "Test road review", false);
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();
        org.springframework.test.context.transaction.TestTransaction.end();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        var automatic = ReflectionTestUtils.getField(deliveryTrips, "automatic");
        ReflectionTestUtils.setField(deliveryTrips, "automatic", true);
        try {
            var first =
                    pool.submit(
                            () -> {
                                start.await();
                                return deliveryTrips.findAvailableOffer(fixture.token());
                            });
            var competing =
                    pool.submit(
                            () -> {
                                start.await();
                                return deliveryTrips.findAvailableOffer(other);
                            });
            start.countDown();
            boolean firstWon = first.get(15, java.util.concurrent.TimeUnit.SECONDS);
            boolean secondWon = competing.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(firstWon ^ secondWon).isTrue();
            String winner = firstWon ? fixture.token() : other;
            String loser = firstWon ? other : fixture.token();
            long losingRider = firstWon ? second : fixture.rider();
            var offer = deliveryTrips.riderTrips(winner).getFirst();
            assertThat(deliveryTrips.riderTrips(loser)).isEmpty();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT count(*) FROM delivery_trip_stops WHERE order_id=?"
                                            + " AND active",
                                    Integer.class,
                                    fixture.ids().getFirst()))
                    .isEqualTo(1);
            deliveryTrips.decide(winner, offer.id(), false);
            var replacement = deliveryTrips.offerBranch(fixture.branch());
            assertThat(replacement).hasSize(1);
            assertThat(deliveryTrips.riderTrips(loser).getFirst().riderId()).isEqualTo(losingRider);
            deliveryTrips.decide(loser, replacement.getFirst(), true);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT rider_id FROM delivery_pilot_assignments WHERE"
                                            + " order_id=? AND state='ASSIGNED'",
                                    Long.class,
                                    fixture.ids().getFirst()))
                    .isEqualTo(losingRider);
        } finally {
            pool.shutdownNow();
            ReflectionTestUtils.setField(deliveryTrips, "automatic", automatic);
            deliveryTrips.changeOfferRollout(fixture.branch(), false, "End test", true);
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void manualAssignRacingGroupedAcceptRejectsWithoutDeadlock() throws Exception {
        var fixture = tripFixture(1);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        long manualOrder = tripOrder(fixture.branch(), fixture.window(), fixture.local(), 1);
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();
        org.springframework.test.context.transaction.TestTransaction.end();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var locked = new java.util.concurrent.CountDownLatch(1);
        var manualStarted = new java.util.concurrent.CountDownLatch(1);
        try {
            var automatic =
                    pool.submit(
                            () ->
                                    transactions.executeWithoutResult(
                                            status -> {
                                                jdbc.queryForList(
                                                        "SELECT id FROM orders WHERE id=? FOR"
                                                                + " UPDATE",
                                                        Long.class,
                                                        fixture.ids().getFirst());
                                                jdbc.queryForList(
                                                        "SELECT id FROM delivery_pilot_riders WHERE"
                                                                + " id=? FOR UPDATE",
                                                        Long.class,
                                                        fixture.rider());
                                                locked.countDown();
                                                try {
                                                    if (!manualStarted.await(
                                                            5,
                                                            java.util.concurrent.TimeUnit.SECONDS))
                                                        throw new IllegalStateException(
                                                                "Manual assignment did not start");
                                                    Thread.sleep(250);
                                                } catch (InterruptedException e) {
                                                    Thread.currentThread().interrupt();
                                                    throw new IllegalStateException(e);
                                                }
                                                deliveryTrips.decide(fixture.token(), trip, true);
                                            }));
            var manual =
                    pool.submit(
                            () -> {
                                try {
                                    if (!locked.await(5, java.util.concurrent.TimeUnit.SECONDS))
                                        throw new IllegalStateException(
                                                "Automatic lock did not start");
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(e);
                                }
                                manualStarted.countDown();
                                assertThatThrownBy(
                                                () ->
                                                        pilot.assign(
                                                                fixture.branch(),
                                                                manualOrder,
                                                                fixture.rider()))
                                        .isInstanceOf(IllegalStateException.class)
                                        .hasMessageContaining("grouped trip");
                            });
            automatic.get(10, java.util.concurrent.TimeUnit.SECONDS);
            manual.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT state FROM delivery_trips WHERE id=?",
                                    String.class,
                                    trip))
                    .isEqualTo("ACCEPTED");
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT count(*) FROM delivery_pilot_assignments WHERE"
                                            + " order_id=?",
                                    Integer.class,
                                    manualOrder))
                    .isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void staleRouteCannotOverwriteReturnAfterIntermediateStopCompletion() {
        var fixture = tripFixture(2);
        UUID trip = startRunningTrip(fixture);
        long first = fixture.ids().getFirst();
        long remaining = fixture.ids().getLast();
        jdbc.update(
                "UPDATE delivery_trips SET return_at=clock_timestamp()+interval '30 minutes' WHERE"
                        + " id=?",
                trip);
        var oldReturn =
                jdbc.queryForObject(
                        "SELECT return_at FROM delivery_trips WHERE id=?",
                        OffsetDateTime.class,
                        trip);
        var oldEta =
                jdbc.queryForObject(
                        "SELECT eta FROM delivery_trip_stops WHERE trip_id=? AND order_id=?",
                        OffsetDateTime.class,
                        trip,
                        remaining);
        var testThread = Thread.currentThread();
        // Force the delivery to occur after the route's input snapshot but before the result
        // can be persisted. The trip itself stays IN_PROGRESS and the other stop stays active.
        org.mockito.Mockito.doAnswer(
                        invocation -> {
                            var matrix = invocation.callRealMethod();
                            if (Thread.currentThread() == testThread) {
                                jdbc.update(
                                        "UPDATE orders SET order_status='DELIVERED' WHERE id=?",
                                        first);
                                pilot.recordTransition(first, "DELIVERED");
                            }
                            return matrix;
                        })
                .when(routing)
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
        deliveryTrips.refreshRunning(fixture.branch());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT active FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " order_id=?",
                                Boolean.class,
                                trip,
                                first))
                .isFalse();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT return_at FROM delivery_trips WHERE id=?",
                                OffsetDateTime.class,
                                trip))
                .isEqualTo(oldReturn);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT eta FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " order_id=?",
                                OffsetDateTime.class,
                                trip,
                                remaining))
                .isEqualTo(oldEta);
        org.mockito.Mockito.doCallRealMethod()
                .when(routing)
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
        deliveryTrips.refreshRunning(fixture.branch());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT return_at FROM delivery_trips WHERE id=?",
                                OffsetDateTime.class,
                                trip))
                .isNotEqualTo(oldReturn);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT active FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " order_id=?",
                                Boolean.class,
                                trip,
                                first))
                .isFalse();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void staleRouteCannotOverwriteNewGpsOrNewerPrediction() {
        var fixture = tripFixture(1);
        UUID trip = startRunningTrip(fixture);
        long order = fixture.ids().getFirst();
        jdbc.update(
                "UPDATE delivery_trips SET return_at=clock_timestamp()+interval '30 minutes' WHERE"
                        + " id=?",
                trip);
        var oldReturn =
                jdbc.queryForObject(
                        "SELECT return_at FROM delivery_trips WHERE id=?",
                        OffsetDateTime.class,
                        trip);
        var oldEta =
                jdbc.queryForObject(
                        "SELECT eta FROM delivery_trip_stops WHERE trip_id=? AND order_id=?",
                        OffsetDateTime.class,
                        trip,
                        order);
        var testThread = Thread.currentThread();
        org.mockito.Mockito.doAnswer(
                        invocation -> {
                            var matrix = invocation.callRealMethod();
                            if (Thread.currentThread() == testThread) {
                                long sampled =
                                        jdbc.queryForObject(
                                                "SELECT (extract(epoch FROM"
                                                        + " location_at)*1000)::bigint FROM"
                                                        + " rider_devices WHERE rider_id=?",
                                                Long.class,
                                                fixture.rider());
                                riderDevices.location(
                                        fixture.token(), 26.802, 84.102, sampled + 1, 10);
                            }
                            return matrix;
                        })
                .when(routing)
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
        deliveryTrips.refreshRunning(fixture.branch());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT return_at FROM delivery_trips WHERE id=?",
                                OffsetDateTime.class,
                                trip))
                .isEqualTo(oldReturn);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT eta FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " order_id=?",
                                OffsetDateTime.class,
                                trip,
                                order))
                .isEqualTo(oldEta);

        // With the GPS unchanged, a more recent persisted prediction also wins.
        var newerReturn = oldReturn.plusMinutes(1);
        org.mockito.Mockito.doAnswer(
                        invocation -> {
                            var matrix = invocation.callRealMethod();
                            if (Thread.currentThread() == testThread) {
                                jdbc.update(
                                        "UPDATE delivery_trips SET"
                                                + " return_at=?,updated_at=clock_timestamp() WHERE"
                                                + " id=?",
                                        newerReturn,
                                        trip);
                            }
                            return matrix;
                        })
                .when(routing)
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
        deliveryTrips.refreshRunning(fixture.branch());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT return_at FROM delivery_trips WHERE id=?",
                                OffsetDateTime.class,
                                trip))
                .isEqualTo(newerReturn);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT eta FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " order_id=?",
                                OffsetDateTime.class,
                                trip,
                                order))
                .isEqualTo(oldEta);
        org.mockito.Mockito.doCallRealMethod()
                .when(routing)
                .compute(
                        org.mockito.ArgumentMatchers.anyList(),
                        org.mockito.ArgumentMatchers.anyLong());
        deliveryTrips.refreshRunning(fixture.branch());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT return_at FROM delivery_trips WHERE id=?",
                                OffsetDateTime.class,
                                trip))
                .isNotEqualTo(newerReturn);
    }

    private UUID startRunningTrip(TripFixture fixture) {
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        deliveryTrips.lockForDispatch(fixture.branch(), trip);
        for (long order : fixture.ids()) {
            pilot.requireAssignment(order, trip);
            jdbc.update("UPDATE orders SET order_status='OUT_FOR_DELIVERY' WHERE id=?", order);
            pilot.recordTransition(order, "DISPATCHED");
        }
        return trip;
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void etaAndLastStopCompletionUseSameLockOrder() throws Exception {
        var fixture = tripFixture(3);
        UUID trip = deliveryTrips.offer(fixture.branch()).getFirst();
        deliveryTrips.decide(fixture.token(), trip, true);
        jdbc.update("UPDATE delivery_trips SET state='IN_PROGRESS' WHERE id=?", trip);
        jdbc.update(
                "UPDATE delivery_pilot_assignments SET state='DISPATCHED' WHERE trip_id=?", trip);
        // Commit only the randomized fixture so the independent DB transactions see each other.
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();
        org.springframework.test.context.transaction.TestTransaction.end();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var locked = new java.util.concurrent.CountDownLatch(1);
        var completionStarted = new java.util.concurrent.CountDownLatch(1);
        long first = fixture.ids().getFirst(),
                second = fixture.ids().get(1),
                third = fixture.ids().getLast();
        try {
            var eta =
                    pool.submit(
                            () ->
                                    transactions.executeWithoutResult(
                                            status -> {
                                                jdbc.queryForList(
                                                        "SELECT id FROM delivery_trips WHERE id=?"
                                                                + " FOR UPDATE",
                                                        UUID.class,
                                                        trip);
                                                locked.countDown();
                                                try {
                                                    if (!completionStarted.await(
                                                            5,
                                                            java.util.concurrent.TimeUnit.SECONDS))
                                                        throw new IllegalStateException(
                                                                "Completion did not start");
                                                    Thread.sleep(150);
                                                } catch (InterruptedException e) {
                                                    Thread.currentThread().interrupt();
                                                    throw new IllegalStateException(e);
                                                }
                                                jdbc.update(
                                                        "UPDATE delivery_trip_stops SET"
                                                                + " eta=clock_timestamp() WHERE"
                                                                + " trip_id=? AND active",
                                                        trip);
                                            }));
            var completion =
                    pool.submit(
                            () -> {
                                try {
                                    if (!locked.await(5, java.util.concurrent.TimeUnit.SECONDS))
                                        throw new IllegalStateException("ETA lock did not start");
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(e);
                                }
                                transactions.executeWithoutResult(
                                        status -> {
                                            jdbc.queryForList(
                                                    "SELECT id FROM orders WHERE id=? FOR UPDATE",
                                                    Long.class,
                                                    first);
                                            completionStarted.countDown();
                                            pilot.recordTransition(first, "DELIVERED");
                                        });
                            });
            eta.get(10, java.util.concurrent.TimeUnit.SECONDS);
            completion.get(10, java.util.concurrent.TimeUnit.SECONDS);
            var finalStops = new java.util.concurrent.CountDownLatch(2);
            var completions = new ArrayList<java.util.concurrent.Future<?>>();
            for (long stop : List.of(second, third)) {
                completions.add(
                        pool.submit(
                                () ->
                                        transactions.executeWithoutResult(
                                                status -> {
                                                    jdbc.queryForList(
                                                            "SELECT id FROM orders WHERE id=? FOR"
                                                                    + " UPDATE",
                                                            Long.class,
                                                            stop);
                                                    finalStops.countDown();
                                                    try {
                                                        if (!finalStops.await(
                                                                5,
                                                                java.util.concurrent.TimeUnit
                                                                        .SECONDS))
                                                            throw new IllegalStateException(
                                                                    "Second stop did not start");
                                                    } catch (InterruptedException e) {
                                                        Thread.currentThread().interrupt();
                                                        throw new IllegalStateException(e);
                                                    }
                                                    pilot.recordTransition(stop, "DELIVERED");
                                                })));
            }
            for (var future : completions) future.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT state FROM delivery_trips WHERE id=?",
                                    String.class,
                                    trip))
                    .isEqualTo("COMPLETED");
        } finally {
            pool.shutdownNow();
            transactions.executeWithoutResult(
                    status -> {
                        jdbc.update("DELETE FROM delivery_trip_events WHERE trip_id=?", trip);
                        jdbc.update("DELETE FROM delivery_pilot_assignments WHERE trip_id=?", trip);
                        jdbc.update("DELETE FROM delivery_trip_stops WHERE trip_id=?", trip);
                        jdbc.update("DELETE FROM delivery_trips WHERE id=?", trip);
                        for (long order : fixture.ids()) {
                            String hold =
                                    jdbc.queryForObject(
                                            "SELECT delivery_hold_key FROM orders WHERE id=?",
                                            String.class,
                                            order);
                            jdbc.update("DELETE FROM orders WHERE id=?", order);
                            jdbc.update("DELETE FROM delivery_rider_holds WHERE hold_key=?", hold);
                        }
                        jdbc.update(
                                "DELETE FROM delivery_rider_availability WHERE rider_id=?",
                                fixture.rider());
                        jdbc.update("DELETE FROM rider_devices WHERE rider_id=?", fixture.rider());
                        jdbc.update(
                                "DELETE FROM delivery_pilot_riders WHERE id=?", fixture.rider());
                        jdbc.update(
                                "DELETE FROM delivery_capacity_windows WHERE id=?",
                                fixture.window());
                        jdbc.update(
                                "DELETE FROM delivery_zones WHERE branch_id=?", fixture.branch());
                        jdbc.update("DELETE FROM branches WHERE id=?", fixture.branch());
                    });
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void managerRevokesAnothersPhoneOnlyThroughManagedBranchScope() {
        var owner = user("OWNER_ADMIN");
        var manager = user("MANAGER");
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(owner);
        long branch = queueFixture(owner.getId(), "DEVICE-" + UUID.randomUUID());
        var phone = devices.issue(branch, sessions.issue(owner).token());
        org.mockito.Mockito.when(deviceAuthorization.getCurrentStaff()).thenReturn(manager);
        assertThat(devices.managedList(branch))
                .extracting(StaffDeviceSessions.Device::id)
                .contains(phone.device().id());
        devices.managedRevoke(branch, phone.device().id());
        assertThatThrownBy(() -> devices.verify("Bearer " + phone.token()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT actor_id FROM staff_device_revocations WHERE device_id=?",
                                Long.class,
                                phone.device().id()))
                .isEqualTo(manager.getId());
    }

    private long queueFixture(long staffId, String orderNumber) {
        return jdbc.queryForObject(
                """
WITH branch AS (
    INSERT INTO branches(code,name) VALUES (?,'Native desk fixture') RETURNING id
), slot AS (
    INSERT INTO pickup_slots(branch_id,slot_date,start_time,end_time,capacity)
    SELECT id,CURRENT_DATE+1,'10:00','11:00',5 FROM branch RETURNING id,branch_id
), placed AS (
    INSERT INTO orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,
                       pickup_type,order_status,reservation_expires_at)
    SELECT ?,branch_id,id,'Test customer','9999999999','NORMAL','CONFIRMED',
           CURRENT_TIMESTAMP+INTERVAL '20 minutes' FROM slot RETURNING id,branch_id
)
INSERT INTO paid_order_acceptance(order_id,branch_id,opened_at,deadline,next_action_at,
                                  duty_lead_id,backup_id,manager_id)
SELECT id,branch_id,clock_timestamp(),clock_timestamp()+INTERVAL '3 minutes',
       clock_timestamp()+INTERVAL '1 minute',?,?,? FROM placed RETURNING branch_id
""",
                Long.class,
                "NQ-" + UUID.randomUUID().toString().substring(0, 8),
                orderNumber,
                staffId,
                staffId,
                staffId);
    }
}
