package com.gokulsweets.restaurant.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.customer.identity.IdentityClientConnection;
import com.gokulsweets.restaurant.customer.identity.IdentityExchangeRateLimiter;
import com.gokulsweets.restaurant.customer.identity.Msg91WidgetProofVerifier;
import com.gokulsweets.restaurant.delivery.RiderDevices;
import com.gokulsweets.restaurant.staff.Role;
import com.gokulsweets.restaurant.staff.StaffUser;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@SpringBootTest(
        properties = {
            "gokul.staff-device-sessions.enabled=true",
            "gokul.features.secure-staff-sessions=true",
            "gokul.rider-devices.enabled=true"
        })
@Transactional
class WorkforcePhoneOtpIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    WorkforcePhoneOtp otp;
    @Autowired TransactionTemplate transactions;
    @Autowired StaffDeviceSessions staffDevices;
    @Autowired RiderDevices riderDevices;
    @MockitoBean WorkforceOtpProvider provider;
    @MockitoBean Msg91WidgetProofVerifier verifier;
    @MockitoBean StaffAuthorizationService authorization;

    @BeforeEach
    void setup() {
        var settings =
                new MockEnvironment()
                        .withProperty("gokul.workforce-otp.enabled", "true")
                        .withProperty("gokul.workforce-otp.widget-id", "test-widget")
                        .withProperty("gokul.msg91.server-authkey", "test-key")
                        .withProperty("gokul.features.customer-otp-identity", "true")
                        .withProperty("gokul.environment-isolation.enabled", "true")
                        .withProperty("gokul.environment-isolation.environment", "DEV")
                        .withProperty("gokul.identity.provider-abuse-controls-verified", "true")
                        .withProperty(
                                "gokul.identity.rate-limit-key",
                                "workforce-identity-test-key-at-least-32-characters")
                        .withProperty("gokul.rider-devices.enabled", "true");
        otp =
                new WorkforcePhoneOtp(
                        jdbc,
                        transactions,
                        settings,
                        authorization,
                        staffDevices,
                        new IdentityExchangeRateLimiter(jdbc, settings),
                        verifier,
                        provider);
    }

    @AfterEach
    void close() {
        otp.closeSender();
    }

    @Test
    void untrustedPlaintextRequestsDoNotSendOrVerifySms() {
        var controller =
                new WorkforcePhoneOtpController(
                        otp, new IdentityClientConnection(new MockEnvironment()));
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.83");
        request.addHeader("X-Forwarded-Proto", "https");
        assertThatThrownBy(
                        () ->
                                controller.start(
                                        "rider",
                                        new WorkforcePhoneOtpController.Start("9876543203"),
                                        request))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(
                        () ->
                                controller.verify(
                                        "rider",
                                        new WorkforcePhoneOtpController.Verify(
                                                UUID.randomUUID(), "123456"),
                                        request))
                .isInstanceOf(ResponseStatusException.class);
        verify(provider, never()).request(eq("sendOtp"), anyMap());
        verify(provider, never()).request(eq("verifyOtp"), anyMap());
    }

    @Test
    void trustedTlsTerminatingProxyAllowsRegisteredOtpRequest() {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,"
                                + "'Proxy rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        registerCurrent("rider", branch, rider, "9876543204");
        when(provider.request(eq("sendOtp"), anyMap())).thenReturn("req-proxy");
        var settings =
                new MockEnvironment()
                        .withProperty("gokul.identity.trusted-proxy-cidrs", "192.0.2.10/32");
        var controller =
                new WorkforcePhoneOtpController(otp, new IdentityClientConnection(settings));
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("X-Forwarded-For", "198.51.100.12");
        request.addHeader("X-Forwarded-Proto", "https");
        assertThat(
                        controller
                                .start(
                                        "rider",
                                        new WorkforcePhoneOtpController.Start("9876543204"),
                                        request)
                                .getBody())
                .isNotNull();
        otp.sendPending();
        verify(provider).request(eq("sendOtp"), anyMap());
    }

    @Test
    void riderRequiresRegistrationAndVerifiedPhoneAndRevokesOldCredential() {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,'OTP"
                                + " rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        var unknown = otp.start("rider", "9876543201", "192.0.2.81");
        assertThat(otp.verificationCandidate("rider", unknown.challenge())).isFalse();
        verify(provider, never()).request(eq("sendOtp"), anyMap());
        assertThatThrownBy(() -> otp.verify("rider", unknown.challenge(), "123456"))
                .isInstanceOf(ResponseStatusException.class);
        registerCurrent("rider", branch, rider, "9876543201");
        when(provider.request(eq("sendOtp"), anyMap())).thenReturn("req-rider");
        when(provider.request(eq("verifyOtp"), anyMap())).thenReturn("proof-rider");
        when(verifier.verifiedPhone("proof-rider")).thenReturn("+919876543202");
        var challenge = otp.start("rider", "9876543201", "192.0.2.81");
        assertThat(otp.verificationCandidate("rider", challenge.challenge())).isFalse();
        otp.sendPending();
        assertThat(otp.verificationCandidate("rider", challenge.challenge())).isTrue();
        assertThat(otp.verificationCandidate("staff", challenge.challenge())).isFalse();
        assertThatThrownBy(
                        () ->
                                otp.verifyWithin(
                                        "rider", challenge.challenge(), "123456", () -> false))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT attempts FROM workforce_otp_challenges WHERE id=?",
                                Integer.class,
                                challenge.challenge()))
                .isZero();
        assertThatThrownBy(() -> otp.verify("staff", challenge.challenge(), "123456"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> otp.verify("rider", challenge.challenge(), "123456"))
                .isInstanceOf(ResponseStatusException.class);
        when(verifier.verifiedPhone("proof-rider")).thenReturn("+919876543201");
        String bearer = "Bearer " + otp.verify("rider", challenge.challenge(), "123456").token();
        assertThat(riderDevices.workspace(bearer).riderId()).isEqualTo(rider);
        assertThat(otp.verificationCandidate("rider", challenge.challenge())).isFalse();
        assertThatThrownBy(() -> staffDevices.verify(bearer))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> otp.verify("rider", challenge.challenge(), "123456"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> registerCurrent("rider", branch, rider, null))
                .isInstanceOf(ResponseStatusException.class);
        registerCurrent("rider", branch, rider, "+919876543201");
        assertThat(riderDevices.workspace(bearer).riderId()).isEqualTo(rider);
        registerCurrent("rider", branch, rider, "");
        assertThatThrownBy(() -> riderDevices.workspace(bearer))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void committedRiderReceiptRecoversSameTokenWithoutRotatingShiftAndCannotRecoverRevokedLease() {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Receipt rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        registerCurrent("rider", branch, rider, "9876543201");
        when(provider.request(eq("sendOtp"), anyMap())).thenReturn("req-receipt");
        when(provider.request(eq("verifyOtp"), anyMap())).thenReturn("proof-receipt");
        when(verifier.verifiedPhone("proof-receipt")).thenReturn("+919876543201");
        var challenge = otp.start("rider", "9876543201", "192.0.2.81").challenge();
        otp.sendPending();
        UUID key = UUID.randomUUID();
        // A worker that crashed before issuing a credential cannot block the challenge forever.
        jdbc.update(
                """
UPDATE workforce_otp_challenges SET verification_owner=?,verification_until=clock_timestamp()-interval '1 second'
WHERE id=?
""",
                UUID.randomUUID(),
                challenge);
        String token =
                otp.verifyWithin("rider", challenge, "123456", key, () -> true, () -> true).token();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT verification_owner IS NULL FROM workforce_otp_challenges"
                                        + " WHERE id=?",
                                Boolean.class,
                                challenge))
                .isTrue();
        jdbc.update("UPDATE rider_devices SET shift='ACTIVE' WHERE rider_id=?", rider);
        assertThat(otp.verificationCandidate("rider", challenge, key)).isTrue();
        assertThat(otp.verificationCandidate("rider", challenge, UUID.randomUUID())).isFalse();
        assertThat(otp.verificationCandidate("staff", challenge, key)).isFalse();
        assertThat(
                        otp.verifyWithin("rider", challenge, "123456", key, () -> true, () -> true)
                                .token())
                .isEqualTo(token);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT shift FROM rider_devices WHERE rider_id=?",
                                String.class,
                                rider))
                .isEqualTo("ACTIVE");
        jdbc.update(
                "UPDATE workforce_otp_challenges SET expires_at=clock_timestamp()-interval '1"
                        + " second' WHERE id=?",
                challenge);
        assertThat(otp.receiptCandidate("rider", challenge, key)).isTrue();
        assertThat(otp.receiptCandidate("rider", challenge, UUID.randomUUID())).isFalse();
        assertThat(otp.recoverWithin("rider", challenge, key, () -> true, () -> true).token())
                .isEqualTo(token);
        verify(provider, times(1)).request(eq("verifyOtp"), anyMap());
        jdbc.update(
                "UPDATE workforce_otp_challenges SET recovery_until=clock_timestamp()-interval '1"
                        + " second' WHERE id=?",
                challenge);
        assertThat(otp.receiptCandidate("rider", challenge, key)).isFalse();
        assertThatThrownBy(() -> otp.recoverWithin("rider", challenge, key, () -> true, () -> true))
                .isInstanceOf(ResponseStatusException.class);
        jdbc.update(
                "UPDATE workforce_otp_challenges SET recovery_until=clock_timestamp()+interval '1"
                        + " minute' WHERE id=?",
                challenge);
        jdbc.update("UPDATE rider_devices SET revoked=true WHERE rider_id=?", rider);
        assertThatThrownBy(
                        () ->
                                otp.verifyWithin(
                                        "rider", challenge, "123456", key, () -> true, () -> true))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void overlappingRetryRecoversReceiptAfterWinningTransactionConsumesChallenge()
            throws Exception {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Concurrent receipt rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        long ownerId = authorization.getCurrentStaff().getId();
        registerCurrent("rider", branch, rider, "9876543298");
        when(provider.request(eq("sendOtp"), anyMap())).thenReturn("req-overlap-receipt");
        var providerEntered = new java.util.concurrent.CountDownLatch(1);
        var providerContinue = new java.util.concurrent.CountDownLatch(1);
        when(provider.request(eq("verifyOtp"), anyMap()))
                .thenAnswer(
                        call -> {
                            providerEntered.countDown();
                            if (!await(providerContinue))
                                throw new IllegalStateException("Provider test timed out");
                            return "proof-overlap-receipt";
                        });
        when(verifier.verifiedPhone("proof-overlap-receipt")).thenReturn("+919876543298");
        UUID challenge = otp.start("rider", "9876543298", "192.0.2.98").challenge();
        otp.sendPending();
        UUID key = UUID.randomUUID();
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();
        org.springframework.test.context.transaction.TestTransaction.end();
        var winnerReady = new java.util.concurrent.CountDownLatch(1);
        var retryRead = new java.util.concurrent.CountDownLatch(1);
        var commit = new java.util.concurrent.CountDownLatch(1);
        var retryContinue = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var winner =
                    pool.submit(
                            () ->
                                    otp.verifyWithin(
                                            "rider",
                                            challenge,
                                            "123456",
                                            key,
                                            () -> true,
                                            () -> {
                                                winnerReady.countDown();
                                                return await(commit);
                                            }));
            assertThat(await(providerEntered)).isTrue();
            // A second service invocation while the provider call is still in flight must
            // not consume an attempt or call the one-time provider a second time.
            assertThatThrownBy(
                            () ->
                                    otp.verifyWithin(
                                            "rider",
                                            challenge,
                                            "123456",
                                            key,
                                            () -> true,
                                            () -> true))
                    .isInstanceOf(ResponseStatusException.class);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT attempts FROM workforce_otp_challenges WHERE id=?",
                                    Integer.class,
                                    challenge))
                    .isEqualTo(1);
            assertThat(otp.provenReceiptPending("rider", challenge, key)).isFalse();
            // Model a phone-verified commit whose database transaction exceeds the provider lease.
            jdbc.update(
                    """
UPDATE workforce_otp_challenges SET verification_proven=true,
verification_until=clock_timestamp()-interval '1 second' WHERE id=?
""",
                    challenge);
            assertThat(otp.provenReceiptPending("rider", challenge, key)).isTrue();
            assertThat(otp.provenReceiptPending("rider", challenge, UUID.randomUUID())).isFalse();
            // Restore the provider-stage fixture before allowing the actual proof to finish.
            jdbc.update(
                    """
UPDATE workforce_otp_challenges SET verification_proven=false,
verification_until=clock_timestamp()+interval '30 seconds' WHERE id=?
""",
                    challenge);
            providerContinue.countDown();
            assertThat(await(winnerReady)).isTrue();
            assertThat(otp.provenReceiptPending("rider", challenge, key)).isTrue();
            assertThat(otp.provenReceiptPending("rider", challenge, UUID.randomUUID())).isFalse();
            var checks = new java.util.concurrent.atomic.AtomicInteger();
            var retry =
                    pool.submit(
                            () ->
                                    otp.verifyWithin(
                                            "rider",
                                            challenge,
                                            "123456",
                                            key,
                                            () -> {
                                                // The third active check occurs after the receipt
                                                // read and before the UPDATE.
                                                if (checks.incrementAndGet() == 3) {
                                                    retryRead.countDown();
                                                    return await(retryContinue);
                                                }
                                                return true;
                                            },
                                            () -> true));
            assertThat(await(retryRead)).isTrue();
            commit.countDown();
            String token = winner.get(10, java.util.concurrent.TimeUnit.SECONDS).token();
            retryContinue.countDown();
            assertThat(retry.get(10, java.util.concurrent.TimeUnit.SECONDS).token())
                    .isEqualTo(token);
            verify(provider, times(1)).request(eq("verifyOtp"), anyMap());
        } finally {
            providerContinue.countDown();
            commit.countDown();
            retryContinue.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            jdbc.update("DELETE FROM workforce_otp_challenges WHERE id=?", challenge);
            jdbc.update("DELETE FROM rider_devices WHERE rider_id=?", rider);
            jdbc.update("DELETE FROM workforce_otp_members WHERE rider_id=?", rider);
            jdbc.update("DELETE FROM delivery_pilot_riders WHERE id=?", rider);
            jdbc.update("DELETE FROM branches WHERE id=?", branch);
            jdbc.update("DELETE FROM staff_users WHERE id=?", ownerId);
            jdbc.update(
                    "DELETE FROM verified_identity_proof_claims WHERE proof_digest=decode(?,'hex')",
                    StaffSessionService.hash("proof-overlap-receipt"));
        }
    }

    private static boolean await(java.util.concurrent.CountDownLatch latch) {
        try {
            return latch.await(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    void ownerRegisteredStaffGetsOnlyNativeBranchSessionAndPermissionChangesRevokeIt() {
        long branch = branch();
        long staff = user("MANAGER");
        jdbc.update(
                "INSERT INTO staff_branch_access(staff_user_id,branch_id) VALUES (?,?)",
                staff,
                branch);
        owner();
        registerCurrent("staff", branch, staff, "9876543202");
        when(provider.request(eq("sendOtp"), anyMap())).thenReturn("req-staff");
        when(provider.request(eq("verifyOtp"), anyMap())).thenReturn("proof-staff");
        when(verifier.verifiedPhone("proof-staff")).thenReturn("+919876543202");
        var challenge = otp.start("staff", "9876543202", "192.0.2.82");
        otp.sendPending();
        UUID key = UUID.randomUUID();
        String token =
                otp.verifyWithin(
                                "staff",
                                challenge.challenge(),
                                "123456",
                                key,
                                () -> true,
                                () -> true)
                        .token();
        assertThat(
                        otp.verifyWithin(
                                        "staff",
                                        challenge.challenge(),
                                        "123456",
                                        key,
                                        () -> true,
                                        () -> true)
                                .token())
                .isEqualTo(token);
        assertThat(staffDevices.verify("Bearer " + token).branchId()).isEqualTo(branch);
        assertThat(staffDevices.renew("Bearer " + token).staffId()).isEqualTo(staff);
        registerCurrent("staff", branch, staff, "+919876543202");
        assertThat(staffDevices.verify("Bearer " + token).staffId()).isEqualTo(staff);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM staff_sessions WHERE token_hash=?",
                                Long.class,
                                StaffSessionService.hash(token)))
                .isZero();
        assertThatThrownBy(() -> riderDevices.workspace("Bearer " + token))
                .isInstanceOf(ResponseStatusException.class);
        jdbc.update(
                "UPDATE staff_users SET updated_at=updated_at+interval '1 second' WHERE id=?",
                staff);
        assertThatThrownBy(() -> staffDevices.verify("Bearer " + token))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void providerOutageAndUnknownPhoneHaveTheSamePublicOutcome() {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Privacy rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        registerCurrent("rider", branch, rider, "9876543207");
        when(provider.request(eq("sendOtp"), anyMap()))
                .thenThrow(
                        new ResponseStatusException(
                                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        var known = otp.start("rider", "9876543207", "192.0.2.84");
        var unknown = otp.start("rider", "9876543208", "192.0.2.84");
        verify(provider, never()).request(eq("sendOtp"), anyMap());
        otp.sendPending();
        otp.sendPending();
        verify(provider).request(eq("sendOtp"), anyMap());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM workforce_otp_challenges WHERE id IN (?,?)"
                                        + " AND provider_request IS NULL",
                                Long.class,
                                known.challenge(),
                                unknown.challenge()))
                .isEqualTo(2);
        for (var challenge : java.util.List.of(known, unknown)) {
            assertThatThrownBy(() -> otp.verify("rider", challenge.challenge(), "123456"))
                    .isInstanceOfSatisfying(
                            ResponseStatusException.class,
                            error ->
                                    assertThat(error.getStatusCode())
                                            .isEqualTo(
                                                    org.springframework.http.HttpStatus
                                                            .UNAUTHORIZED));
        }
        verify(provider, never()).request(eq("verifyOtp"), anyMap());
    }

    @Test
    void providerVerificationOutageDoesNotRevealRegistration() {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Verification rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        registerCurrent("rider", branch, rider, "9876543209");
        when(provider.request(eq("sendOtp"), anyMap())).thenReturn("request-privacy");
        when(provider.request(eq("verifyOtp"), anyMap()))
                .thenThrow(
                        new ResponseStatusException(
                                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        var challenge = otp.start("rider", "9876543209", "192.0.2.85");
        otp.sendPending();
        assertThatThrownBy(() -> otp.verify("rider", challenge.challenge(), "123456"))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error ->
                                assertThat(error.getStatusCode())
                                        .isEqualTo(
                                                org.springframework.http.HttpStatus.UNAUTHORIZED));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT attempts FROM workforce_otp_challenges WHERE id=?",
                                Integer.class,
                                challenge.challenge()))
                .isEqualTo(1);
    }

    private WorkforcePhoneOtp.Registration registerCurrent(
            String role, long branch, long account, String number) {
        return otp.register(
                role, branch, account, number, otp.registration(role, branch, account).revision());
    }

    @Test
    void stalePhoneRemovalCannotRevokeNewRegistration() {
        long branch = branch();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Versioned rider') RETURNING id",
                        Long.class,
                        branch);
        owner();
        var old = registerCurrent("rider", branch, rider, "9876543205");
        var updated = otp.register("rider", branch, rider, "9876543206", old.revision());
        assertThatThrownBy(() -> otp.register("rider", branch, rider, "", old.revision()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("changed");
        assertThatThrownBy(() -> otp.register("rider", branch, rider, "9876543205", old.revision()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("changed");
        assertThat(otp.registration("rider", branch, rider)).isEqualTo(updated);
        var removed = otp.register("rider", branch, rider, "", updated.revision());
        assertThat(removed.phone()).isEmpty();
        assertThat(removed.revision()).isGreaterThan(updated.revision());
    }

    private long branch() {
        return jdbc.queryForObject(
                "INSERT INTO branches(code,name) VALUES (?,'OTP branch') RETURNING id",
                Long.class,
                "OTP-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private long user(String role) {
        return jdbc.queryForObject(
                """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
VALUES (?,'test-only','OTP user',(SELECT id FROM roles WHERE name=?)) RETURNING id
""",
                Long.class,
                "otp-" + UUID.randomUUID(),
                role);
    }

    private void owner() {
        var owner = mock(StaffUser.class);
        var role = new Role();
        role.setName("OWNER_ADMIN");
        when(owner.getId()).thenReturn(user("OWNER_ADMIN"));
        when(owner.getRole()).thenReturn(role);
        when(authorization.getCurrentStaff()).thenReturn(owner);
    }
}
