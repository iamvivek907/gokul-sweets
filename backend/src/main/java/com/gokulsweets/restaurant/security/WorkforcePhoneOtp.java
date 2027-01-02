package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.customer.consent.ConsentEnvironment;
import com.gokulsweets.restaurant.customer.identity.IdentityExchangeRateLimiter;
import com.gokulsweets.restaurant.customer.identity.Msg91WidgetProofVerifier;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Registered workforce SMS authentication with scoped, non-browser mobile leases. */
@Service
@RequiredArgsConstructor
public class WorkforcePhoneOtp {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Environment settings;
    private final StaffAuthorizationService authorization;
    private final StaffDeviceSessions staffSessions;
    private final IdentityExchangeRateLimiter limits;
    private final Msg91WidgetProofVerifier verifier;
    private final WorkforceOtpProvider provider;
    private final SecureRandom random = new SecureRandom();
    private final AtomicBoolean sending = new AtomicBoolean();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();

    /** Terminates the independent SMS worker during application shutdown. */
    @PreDestroy
    void closeSender() {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "closeSender()");
        try {
            sender.shutdownNow();
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "closeSender()");
        }
    }

    /** Private registration identity; the phone is server-authoritative. */
    private record Member(UUID id, String role, long account, long branch, String phone) {}

    /** Opaque short-lived challenge, not the provider request identifier. */
    public record Challenge(UUID challenge) {}

    /** Registration displayed to an authenticated owner only. */
    public record Registration(String phone, long revision) {}

    /** Checks release configuration and the separately scoped mobile role. */
    private ConsentEnvironment environment(String role) {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "environment(String)");
        try {
            if (!settings.getProperty("gokul.workforce-otp.enabled", Boolean.class, false)
                    || !settings.getProperty(
                            "gokul.features.customer-otp-identity", Boolean.class, false)
                    || !settings.getProperty(
                            "gokul.environment-isolation.enabled", Boolean.class, false)
                    || !settings.getProperty(
                            "gokul.identity.provider-abuse-controls-verified", Boolean.class, false)
                    || settings.getProperty("gokul.workforce-otp.widget-id", "").isBlank()
                    || settings.getProperty("gokul.msg91.server-authkey", "").isBlank()
                    || !("staff".equals(role) && staffSessions.available()
                            || "rider".equals(role)
                                    && settings.getProperty(
                                            "gokul.rider-devices.enabled", Boolean.class, false)))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            return switch (settings.getProperty("gokul.environment-isolation.environment", "")) {
                case "DEV" -> ConsentEnvironment.DEV;
                case "PROD" -> ConsentEnvironment.PROD;
                default -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            };
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "environment(String)");
        }
    }

    /** Accepts only Indian mobile numbers in canonical form. */
    private String phone(String input) {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "phone(String)");
        try {
            if (input == null || input.length() > 24)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            String value = input.replaceAll("[ ()-]", "");
            if (value.matches("[6-9][0-9]{9}")) value = "+91" + value;
            if (!value.matches("\\+91[6-9][0-9]{9}"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            return value;
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "phone(String)");
        }
    }

    /** Keeps all registration changes with the owner and scoped branch. */
    private void authorize(String role, long branch) {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "authorize(String,long)");
        try {
            if (!("staff".equals(role) || "rider".equals(role))
                    || !"OWNER_ADMIN".equals(authorization.getCurrentStaff().getRole().getName()))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            authorization.requireBranchAccess(branch);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "authorize(String,long)");
        }
    }

    /** Reads the registered phone for the exact account and branch. */
    public Registration registration(String role, long branch, long account) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "registration(String,long,long)");
        try {
            authorize(role, branch);
            return currentRegistration(role, branch, account);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "registration(String,long,long)");
        }
    }

    /** Reads the phone and account-wide revision in a single snapshot, including other branches. */
    private Registration currentRegistration(String role, long branch, long account) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class, "currentRegistration(String,long,long)");
        try {
            String table = "staff".equals(role) ? "staff_users" : "delivery_pilot_riders";
            return jdbc
                    .query(
                            "SELECT coalesce(m.phone,''),u.workforce_otp_revision FROM "
                                    + table
                                    + " u LEFT JOIN workforce_otp_members m ON"
                                    + " coalesce(m.staff_id,m.rider_id)=u.id AND m.role=?"
                                    + " AND m.branch_id=? AND m.active WHERE u.id=?",
                            (rs, row) -> new Registration(rs.getString(1), rs.getLong(2)),
                            role,
                            branch,
                            account)
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "currentRegistration(String,long,long)");
        }
    }

    /**
     * Registers, changes or removes a phone and invalidates its old mobile credentials atomically.
     */
    public Registration register(
            String role, long branch, long account, String input, Long expectedRevision) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class, "register(String,long,long,String,Long)");
        try {
            authorize(role, branch);
            if (input == null)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Provide a phone number.");
            String number = input.isBlank() ? "" : phone(input);
            return transactions.execute(
                    status -> {
                        lockAccount(role, account);
                        var current = currentRegistration(role, branch, account);
                        if (expectedRevision == null || expectedRevision != current.revision())
                            throw new ResponseStatusException(
                                    HttpStatus.CONFLICT,
                                    "Mobile registration changed. Reload before saving.");
                        boolean eligible =
                                Boolean.TRUE.equals(
                                        jdbc.queryForObject(
                                                "staff".equals(role)
                                                        ? """
SELECT EXISTS (SELECT 1 FROM staff_users u JOIN roles r ON r.id=u.role_id
 JOIN staff_branch_access a ON a.staff_user_id=u.id
 JOIN branches b ON b.id=a.branch_id
 WHERE u.id=? AND b.id=? AND b.active AND u.active AND r.name<>'OWNER_ADMIN'
 AND EXISTS (SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
 WHERE rp.role_id=u.role_id AND p.name='ORDER_VIEW'))
"""
                                                        : """
SELECT EXISTS (SELECT 1 FROM delivery_pilot_riders r JOIN branches b ON b.id=r.branch_id
 WHERE r.id=? AND b.id=? AND r.active AND b.active)
""",
                                                Boolean.class,
                                                account,
                                                branch));
                        if (!eligible && !number.isEmpty())
                            throw new ResponseStatusException(
                                    HttpStatus.CONFLICT, "Account is not eligible");
                        if (!number.isEmpty()
                                && Boolean.TRUE.equals(
                                        jdbc.queryForObject(
                                                """
SELECT EXISTS (SELECT 1 FROM workforce_otp_members
WHERE role=? AND coalesce(staff_id,rider_id)=? AND active AND branch_id=? AND phone=?)
""",
                                                Boolean.class,
                                                role,
                                                account,
                                                branch,
                                                number))) return current;
                        var old =
                                jdbc.queryForList(
                                        """
SELECT id FROM workforce_otp_members WHERE role=? AND coalesce(staff_id,rider_id)=? AND active
 AND (? OR branch_id=?)
""",
                                        UUID.class,
                                        role,
                                        account,
                                        !number.isEmpty(),
                                        branch);
                        if (!old.isEmpty()) {
                            UUID prior = old.getFirst();
                            jdbc.update(
                                    "UPDATE workforce_otp_members SET active=false WHERE id=?",
                                    prior);
                            if ("staff".equals(role))
                                jdbc.update(
                                        "UPDATE staff_device_sessions SET"
                                                + " revoked_at=clock_timestamp() WHERE"
                                                + " otp_registration_id=? AND revoked_at IS NULL",
                                        prior);
                            else
                                jdbc.update(
                                        "UPDATE rider_devices SET"
                                            + " revoked=true,shift='OFF_DUTY',latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL"
                                            + " WHERE otp_registration_id=?",
                                        prior);
                        }
                        if (!number.isEmpty()) {
                            int inserted =
                                    jdbc.update(
                                            """
INSERT INTO workforce_otp_members(id,role,staff_id,rider_id,branch_id,phone,registered_by)
VALUES (?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
""",
                                            UUID.randomUUID(),
                                            role,
                                            "staff".equals(role) ? account : null,
                                            "rider".equals(role) ? account : null,
                                            branch,
                                            number,
                                            authorization.getCurrentStaff().getId());
                            if (inserted != 1)
                                throw new ResponseStatusException(
                                        HttpStatus.CONFLICT, "Phone already registered");
                        }
                        if (!old.isEmpty() || !number.isEmpty()) {
                            String table =
                                    "staff".equals(role) ? "staff_users" : "delivery_pilot_riders";
                            jdbc.update(
                                    "UPDATE "
                                            + table
                                            + " SET workforce_otp_revision=workforce_otp_revision+1"
                                            + " WHERE id=?",
                                    account);
                        }
                        return currentRegistration(role, branch, account);
                    });
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "register(String,long,long,String,Long)");
        }
    }

    /** Locks the roster row before changing login membership or the mobile session. */
    private void lockAccount(String role, long account) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "lockAccount(String,long)");
        try {
            var ids =
                    jdbc.queryForList(
                            "staff".equals(role)
                                    ? "SELECT id FROM staff_users WHERE id=? FOR UPDATE"
                                    : "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                            Long.class,
                            account);
            if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "lockAccount(String,long)");
        }
    }

    /** Finds only a currently registered and eligible workforce account. */
    private Member member(String role, String number) {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "member(String,String)");
        try {
            return jdbc
                    .query(
                            """
SELECT m.id,m.role,coalesce(m.staff_id,m.rider_id),m.branch_id,m.phone
FROM workforce_otp_members m JOIN branches b ON b.id=m.branch_id
LEFT JOIN staff_users u ON u.id=m.staff_id LEFT JOIN roles r ON r.id=u.role_id
LEFT JOIN delivery_pilot_riders d ON d.id=m.rider_id
WHERE m.active AND m.role=? AND m.phone=? AND b.active
 AND ((m.role='rider' AND d.active AND d.branch_id=m.branch_id)
 OR (m.role='staff' AND u.active AND r.name<>'OWNER_ADMIN'
     AND EXISTS (SELECT 1 FROM staff_branch_access a WHERE a.staff_user_id=u.id AND a.branch_id=m.branch_id)
     AND EXISTS (SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
        WHERE rp.role_id=u.role_id AND p.name='ORDER_VIEW')))
""",
                            (rs, row) ->
                                    new Member(
                                            rs.getObject(1, UUID.class),
                                            rs.getString(2),
                                            rs.getLong(3),
                                            rs.getLong(4),
                                            rs.getString(5)),
                            role,
                            number)
                    .stream()
                    .findFirst()
                    .orElse(null);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "member(String,String)");
        }
    }

    /** Sends an OTP only to a registered phone, with a generic response for unknown accounts. */
    public Challenge start(String role, String input, String source) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "start(String,String,String)");
        try {
            var env = environment(role);
            String number = phone(input);
            try {
                limits.checkWorkforce(env, source, number, Instant.now());
            } catch (IdentityExchangeRateLimiter.Limited e) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            }
            UUID id = UUID.randomUUID();
            Member member = member(role, number);
            jdbc.update(
                    """
INSERT INTO workforce_otp_challenges(id,member_id,provider_request,environment,expires_at)
VALUES (?,?,NULL,?,clock_timestamp()+interval '5 minutes')
""",
                    id,
                    member == null ? null : member.id(),
                    env.name());
            return new Challenge(id);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "start(String,String,String)");
        }
    }

    /** Schedule provider work independently of the public start response and other workers. */
    @Scheduled(fixedDelayString = "${gokul.workforce-otp.send-interval-ms:1000}")
    public void scheduleSend() {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "scheduleSend()");
        try {
            if (!settings.getProperty("gokul.workforce-otp.enabled", Boolean.class, false)
                    || !sending.compareAndSet(false, true)) return;
            try {
                sender.execute(
                        () -> {
                            try {
                                sendPending();
                            } finally {
                                sending.set(false);
                            }
                        });
            } catch (java.util.concurrent.RejectedExecutionException stopped) {
                sending.set(false);
            }
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "scheduleSend()");
        }
    }

    /** Claim once across replicas; never retry an ambiguous SMS send automatically. */
    void sendPending() {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "sendPending()");
        try {
            var pending =
                    jdbc.query(
                            """
WITH due AS (
 SELECT c.id,m.id member_id,m.role,m.phone,c.environment FROM workforce_otp_challenges c
 JOIN workforce_otp_members m ON m.id=c.member_id AND m.active
 WHERE c.provider_request IS NULL AND c.send_claimed_at IS NULL AND NOT c.consumed
 AND c.expires_at>clock_timestamp() AND c.environment=?
 ORDER BY c.expires_at,c.id LIMIT 1 FOR UPDATE OF c SKIP LOCKED
)
UPDATE workforce_otp_challenges c SET send_claimed_at=clock_timestamp()
FROM due WHERE c.id=due.id RETURNING c.id,due.member_id,due.role,due.phone,due.environment
""",
                            (rs, row) ->
                                    new String[] {
                                        rs.getString(1),
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getString(5)
                                    },
                            settings.getProperty("gokul.environment-isolation.environment", ""));
            if (pending.isEmpty()) return;
            var item = pending.getFirst();
            try {
                if (!environment(item[2]).name().equals(item[4])) return;
                var current = member(item[2], item[3]);
                if (current == null || !current.id().toString().equals(item[1])) return;
                String request =
                        provider.request("sendOtp", Map.of("identifier", item[3].substring(1)));
                jdbc.update(
                        """
UPDATE workforce_otp_challenges SET provider_request=?
WHERE id=? AND member_id=? AND NOT consumed AND expires_at>clock_timestamp()
""",
                        request,
                        UUID.fromString(item[0]),
                        UUID.fromString(item[1]));
            } catch (ResponseStatusException unavailable) {
                // No provider result or membership information is returned to the caller.
                org.slf4j.LoggerFactory.getLogger(WorkforcePhoneOtp.class)
                        .warn("Workforce OTP send unavailable");
            }
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "sendPending()");
        }
    }

    /** Bounds verification work independently from SMS request limits. */
    public void limitVerification(String role, String source) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "limitVerification(String,String)");
        try {
            try {
                limits.checkWorkforceVerification(environment(role), source, Instant.now());
            } catch (IdentityExchangeRateLimiter.Limited e) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            }
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "limitVerification(String,String)");
        }
    }

    /** Checks for a live challenge without consuming an attempt or contacting the provider. */
    boolean verificationCandidate(String role, UUID challenge) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "verificationCandidate(String,UUID)");
        try {
            return verificationCandidate(role, challenge, null);
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "verificationCandidate(String,UUID)");
        }
    }

    /** Admits either an unused challenge or an authenticated, short-lived session receipt. */
    boolean verificationCandidate(String role, UUID challenge, UUID recoveryKey) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class, "verificationCandidate(String,UUID,UUID)");
        try {
            var env = environment(role);
            String hash =
                    recoveryKey == null
                            ? null
                            : StaffSessionService.hash(
                                    recoveryToken(role, env, challenge, recoveryKey));
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM workforce_otp_challenges c JOIN workforce_otp_members m ON c.member_id=m.id
WHERE c.id=? AND m.role=? AND m.active AND c.environment=? AND c.provider_request IS NOT NULL
AND ((NOT c.consumed AND c.expires_at>clock_timestamp() AND c.attempts<5)
 OR (c.consumed AND c.recovery_token_hash=? AND c.recovery_until>clock_timestamp())))
""",
                            Boolean.class,
                            challenge,
                            role,
                            env.name(),
                            hash));
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "verificationCandidate(String,UUID,UUID)");
        }
    }

    /** Only a committed receipt can enter the worker for a receipt-only retry. */
    boolean receiptCandidate(String role, UUID challenge, UUID recoveryKey) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "receiptCandidate(String,UUID,UUID)");
        try {
            var env = environment(role);
            if (challenge == null || recoveryKey == null) return false;
            String hash =
                    StaffSessionService.hash(recoveryToken(role, env, challenge, recoveryKey));
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM workforce_otp_challenges c JOIN workforce_otp_members m ON c.member_id=m.id
WHERE c.id=? AND c.environment=? AND m.role=? AND m.active AND c.consumed
AND c.recovery_token_hash=? AND c.recovery_until>clock_timestamp())
""",
                            Boolean.class,
                            challenge,
                            env.name(),
                            role,
                            hash));
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "receiptCandidate(String,UUID,UUID)");
        }
    }

    /** Only a matching phone-verified in-flight claim may report uncertainty. */
    boolean provenReceiptPending(String role, UUID challenge, UUID key) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class, "provenReceiptPending(String,UUID,UUID)");
        try {
            if (key == null || challenge == null) return false;
            var env = environment(role);
            String hash = StaffSessionService.hash(recoveryToken(role, env, challenge, key));
            // The claim lease fences new provider work, not an already-started database commit.
            // Keep the uncertainty visible for the short receipt recovery grace period.
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM workforce_otp_challenges c JOIN workforce_otp_members m ON c.member_id=m.id
WHERE c.id=? AND c.environment=? AND m.role=? AND m.active
AND NOT c.consumed AND c.verification_proven AND c.verification_recovery_hash=?
AND c.verification_until+interval '5 minutes'>clock_timestamp())
""",
                            Boolean.class,
                            challenge,
                            env.name(),
                            role,
                            hash));
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtp.class, "provenReceiptPending(String,UUID,UUID)");
        }
    }

    /** Receipt-only recovery never validates an expired OTP or contacts the SMS provider. */
    ApprovedDeviceLogin.Session recoverWithin(
            String role,
            UUID challenge,
            UUID recoveryKey,
            BooleanSupplier active,
            BooleanSupplier beginCommit) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class,
                        "recoverWithin(String,UUID,UUID,BooleanSupplier,BooleanSupplier)");
        try {
            if (!active.getAsBoolean() || challenge == null || recoveryKey == null)
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            var env = environment(role);
            String token = recoveryToken(role, env, challenge, recoveryKey);
            var recovered = recoverIfAvailable(role, env, challenge, token, active, beginCommit);
            if (recovered == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            return recovered;
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "recoverWithin(String,UUID,UUID,BooleanSupplier,BooleanSupplier)");
        }
    }

    /** Re-reads a receipt after a competing request wins; never rotates the existing lease. */
    private ApprovedDeviceLogin.Session recoverIfAvailable(
            String role,
            ConsentEnvironment env,
            UUID challenge,
            String token,
            BooleanSupplier active,
            BooleanSupplier beginCommit) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class,
                        "recoverIfAvailable(String,ConsentEnvironment,UUID,String,BooleanSupplier,BooleanSupplier)");
        try {
            if (token == null || !active.getAsBoolean() || !recover(role, env, challenge, token))
                return null;
            if (!beginCommit.getAsBoolean())
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            return new ApprovedDeviceLogin.Session(token);
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "recoverIfAvailable(String,ConsentEnvironment,UUID,String,BooleanSupplier,BooleanSupplier)");
        }
    }

    /** Synchronous service entry for verification callers with no external response deadline. */
    public ApprovedDeviceLogin.Session verify(String role, UUID challenge, String otp) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtp.class, "verify(String,UUID,String)");
        try {
            return verifyWithin(role, challenge, otp, () -> true);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "verify(String,UUID,String)");
        }
    }

    /** Consumes an attempt atomically, then verifies before the caller's response deadline. */
    ApprovedDeviceLogin.Session verifyWithin(
            String role, UUID challenge, String otp, BooleanSupplier active) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class,
                        "verifyWithin(String,UUID,String,BooleanSupplier)");
        try {
            return verifyWithin(role, challenge, otp, null, active, active);
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "verifyWithin(String,UUID,String,BooleanSupplier)");
        }
    }

    /** Coordinates the session commit with the HTTP deadline and permits safe receipt recovery. */
    ApprovedDeviceLogin.Session verifyWithin(
            String role,
            UUID challenge,
            String otp,
            UUID recoveryKey,
            BooleanSupplier active,
            BooleanSupplier beginCommit) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class,
                        "verifyWithin(String,UUID,String,UUID,BooleanSupplier,BooleanSupplier)");
        try {
            if (!active.getAsBoolean()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            var env = environment(role);
            if (challenge == null || otp == null || !otp.matches("[0-9]{4,8}"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            String recovery =
                    recoveryKey == null ? null : recoveryToken(role, env, challenge, recoveryKey);
            var recovered = recoverIfAvailable(role, env, challenge, recovery, active, beginCommit);
            if (recovered != null) return recovered;
            if (!active.getAsBoolean()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            UUID owner = UUID.randomUUID();
            var attempts =
                    jdbc.query(
                            """
WITH candidate AS (
 SELECT c.id,c.provider_request,m.phone,m.id AS member_id
 FROM workforce_otp_challenges c JOIN workforce_otp_members m ON c.member_id=m.id
 WHERE c.id=? AND m.role=? AND m.active AND c.environment=? AND c.provider_request IS NOT NULL
 AND NOT c.consumed AND c.expires_at>clock_timestamp() AND c.attempts<5
 AND (c.verification_owner IS NULL OR c.verification_until<=clock_timestamp())
 FOR UPDATE OF c SKIP LOCKED
)
UPDATE workforce_otp_challenges c SET attempts=attempts+1,
 verification_owner=?,verification_until=clock_timestamp()+interval '30 seconds',
 verification_recovery_hash=?,verification_proven=false
FROM candidate WHERE c.id=candidate.id
RETURNING candidate.provider_request,candidate.phone,candidate.member_id
""",
                            (rs, row) ->
                                    new String[] {
                                        rs.getString(1), rs.getString(2), rs.getString(3)
                                    },
                            challenge,
                            role,
                            env.name(),
                            owner,
                            recovery == null ? null : StaffSessionService.hash(recovery));
            if (attempts.isEmpty()) {
                // A competing claim or a committed receipt can appear after our first read.
                // The controller also performs a bounded late receipt check without re-verifying.
                recovered = recoverIfAvailable(role, env, challenge, recovery, active, beginCommit);
                if (recovered != null) return recovered;
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            try {
                if (!active.getAsBoolean())
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                var attempt = attempts.getFirst();
                String proof;
                try {
                    proof = provider.request("verifyOtp", Map.of("reqId", attempt[0], "otp", otp));
                } catch (ResponseStatusException unavailable) {
                    recovered =
                            recoverIfAvailable(role, env, challenge, recovery, active, beginCommit);
                    if (recovered != null) return recovered;
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                }
                if (!active.getAsBoolean())
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                String verified;
                try {
                    verified = verifier.verifiedPhone(proof);
                } catch (IllegalStateException e) {
                    recovered =
                            recoverIfAvailable(role, env, challenge, recovery, active, beginCommit);
                    if (recovered != null) return recovered;
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                }
                if (!attempt[1].equals(verified)) {
                    recovered =
                            recoverIfAvailable(role, env, challenge, recovery, active, beginCommit);
                    if (recovered != null) return recovered;
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                }
                if (!active.getAsBoolean()
                        || jdbc.update(
                                        """
UPDATE workforce_otp_challenges SET verification_proven=true
WHERE id=? AND verification_owner=? AND NOT consumed AND verification_until>clock_timestamp()
""",
                                        challenge,
                                        owner)
                                != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                return transactions.execute(
                        status ->
                                issue(
                                        role,
                                        challenge,
                                        owner,
                                        UUID.fromString(attempt[2]),
                                        env,
                                        verified,
                                        proof,
                                        recovery,
                                        active,
                                        beginCommit));
            } finally {
                // The owner fence prevents a late worker from clearing a replacement claim.
                // A consumed challenge clears the claim in the issuing transaction itself.
                try {
                    jdbc.update(
                            """
UPDATE workforce_otp_challenges SET verification_owner=NULL,verification_until=NULL,
 verification_recovery_hash=NULL,verification_proven=false
WHERE id=? AND verification_owner=? AND NOT consumed
""",
                            challenge,
                            owner);
                } catch (RuntimeException unavailable) {
                    // A crashed worker's bounded claim can be replaced after its lease expires.
                    org.slf4j.LoggerFactory.getLogger(WorkforcePhoneOtp.class)
                            .warn("Workforce OTP claim release unavailable");
                }
            }
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "verifyWithin(String,UUID,String,UUID,BooleanSupplier,BooleanSupplier)");
        }
    }

    /**
     * Rechecks registration under roster lock, claims the proof globally and issues one scoped
     * lease.
     */
    private ApprovedDeviceLogin.Session issue(
            String role,
            UUID challenge,
            UUID owner,
            UUID registration,
            ConsentEnvironment env,
            String number,
            String proof,
            String recovery,
            BooleanSupplier active,
            BooleanSupplier beginCommit) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class,
                        "issue(String,UUID,UUID,UUID,ConsentEnvironment,String,String,String,BooleanSupplier,BooleanSupplier)");
        try {
            if (!active.getAsBoolean()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            Member member = member(role, number);
            if (member == null || !member.id().equals(registration))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            lockAccount(role, member.account());
            member = member(role, number);
            if (member == null || !member.id().equals(registration))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            if (!active.getAsBoolean()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            // A concurrent verifier can have completed while this request was calling the provider
            // or waiting for the roster lock. Recover under that lock before touching proof or
            // lease.
            var recovered = recoverIfAvailable(role, env, challenge, recovery, active, beginCommit);
            if (recovered != null) return recovered;
            int consumed =
                    jdbc.update(
                            """
UPDATE workforce_otp_challenges SET consumed=true,verification_owner=NULL,verification_until=NULL,
 verification_recovery_hash=NULL,verification_proven=false
WHERE id=? AND member_id=? AND environment=? AND NOT consumed AND expires_at>clock_timestamp()
 AND verification_owner=? AND verification_proven AND verification_until>clock_timestamp()
""",
                            challenge,
                            registration,
                            env.name(),
                            owner);
            int claimed =
                    jdbc.update(
                            """
INSERT INTO verified_identity_proof_claims(proof_digest,environment)
VALUES (decode(?,'hex'),?) ON CONFLICT DO NOTHING
""",
                            StaffSessionService.hash(proof),
                            env.name());
            if (consumed != 1 || claimed != 1)
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String token =
                    recovery == null
                            ? Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
                            : recovery;
            String hash = StaffSessionService.hash(token);
            if ("staff".equals(role)) {
                jdbc.update(
                        """
UPDATE staff_device_sessions SET revoked_at=clock_timestamp()
WHERE otp_registration_id=? AND revoked_at IS NULL
""",
                        registration);
                int created =
                        jdbc.update(
                                """
INSERT INTO staff_device_sessions(id,token_hash,staff_id,branch_id,role_id,expires_at,otp_registration_id,otp_staff_updated_at)
SELECT ?,?,u.id,?,u.role_id,clock_timestamp()+interval '12 hours',?,u.updated_at
FROM staff_users u WHERE u.id=? AND u.active
""",
                                UUID.randomUUID(),
                                hash,
                                member.branch(),
                                registration,
                                member.account());
                if (created != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            } else {
                jdbc.update(
                        """
INSERT INTO rider_devices(rider_id,token_hash,expires_at,otp_registration_id)
VALUES (?,?,clock_timestamp()+interval '14 days',?)
ON CONFLICT(rider_id) DO UPDATE SET token_hash=excluded.token_hash,approval_hash=NULL,
 expires_at=excluded.expires_at,otp_registration_id=excluded.otp_registration_id,
 revoked=false,shift='OFF_DUTY',last_seen=clock_timestamp(),shift_started_at=clock_timestamp(),
 latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL
""",
                        member.account(),
                        hash,
                        registration);
                jdbc.update("DELETE FROM rider_push_devices WHERE rider_id=?", member.account());
            }
            if (recovery != null) {
                jdbc.update(
                        """
UPDATE workforce_otp_challenges SET recovery_token_hash=?, recovery_until=clock_timestamp()+interval '5 minutes'
WHERE id=?
""",
                        hash,
                        challenge);
            }
            if (!beginCommit.getAsBoolean())
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            return new ApprovedDeviceLogin.Session(token);
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "issue(String,UUID,UUID,UUID,ConsentEnvironment,String,String,String,BooleanSupplier,BooleanSupplier)");
        }
    }

    /** Derives a replayable receipt token only from a high-entropy client key and server secret. */
    private String recoveryToken(String role, ConsentEnvironment env, UUID challenge, UUID key) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class,
                        "recoveryToken(String,ConsentEnvironment,UUID,UUID)");
        try {
            if (key.version() != 4 || key.variant() != 2)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            String secret = settings.getProperty("gokul.identity.rate-limit-key", "");
            if (secret.length() < 32)
                throw new IllegalStateException("Workforce receipt key unavailable");
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                return Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                mac.doFinal(
                                        ("workforce-otp-recovery/v1:"
                                                        + env.name()
                                                        + ":"
                                                        + role
                                                        + ":"
                                                        + challenge
                                                        + ":"
                                                        + key)
                                                .getBytes(StandardCharsets.UTF_8)));
            } catch (java.security.GeneralSecurityException unavailable) {
                throw new IllegalStateException("Workforce receipt unavailable", unavailable);
            }
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "recoveryToken(String,ConsentEnvironment,UUID,UUID)");
        }
    }

    /**
     * Returns an existing credential only while its registration and original lease remain valid.
     */
    private boolean recover(String role, ConsentEnvironment env, UUID challenge, String token) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtp.class, "recover(String,ConsentEnvironment,UUID,String)");
        try {
            String hash = StaffSessionService.hash(token);
            var registrations =
                    jdbc.query(
                            """
SELECT m.phone,m.id FROM workforce_otp_challenges c
JOIN workforce_otp_members m ON m.id=c.member_id
WHERE c.id=? AND c.environment=? AND m.role=? AND m.active AND c.consumed
AND c.recovery_token_hash=? AND c.recovery_until>clock_timestamp()
""",
                            (rs, row) -> new String[] {rs.getString(1), rs.getString(2)},
                            challenge,
                            env.name(),
                            role,
                            hash);
            if (registrations.isEmpty()) return false;
            var registration = registrations.getFirst();
            Member current = member(role, registration[0]);
            if (current == null || !current.id().toString().equals(registration[1]))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            if ("staff".equals(role)) {
                var device = staffSessions.verify("Bearer " + token);
                if (device.staffId() != current.account() || device.branchId() != current.branch())
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            } else if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM rider_devices WHERE rider_id=? AND otp_registration_id=?
AND token_hash=? AND NOT revoked AND expires_at>clock_timestamp())
""",
                            Boolean.class,
                            current.account(),
                            current.id(),
                            hash))) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            return true;
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtp.class,
                    "recover(String,ConsentEnvironment,UUID,String)");
        }
    }

    /** Deletes short-lived challenge records, never the global proof replay ledger. */
    @Scheduled(fixedDelay = 3600000)
    public void prune() {
        final long started = MethodTiming.start(WorkforcePhoneOtp.class, "prune()");
        try {
            jdbc.update(
                    "DELETE FROM workforce_otp_challenges WHERE"
                            + " expires_at<clock_timestamp()-interval '1 day'");
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtp.class, "prune()");
        }
    }
}
