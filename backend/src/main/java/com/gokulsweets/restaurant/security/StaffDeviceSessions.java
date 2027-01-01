package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** Issues short-lived staff credentials isolated from browser sessions and rider sign-in. */
@Service
@RequiredArgsConstructor
public class StaffDeviceSessions {

    private static final String ACTIVE =
            """
s.token_hash=? AND s.revoked_at IS NULL AND s.expires_at>clock_timestamp()
AND ((w.staff_id=s.staff_id AND w.revoked_at IS NULL AND w.expires_at>clock_timestamp()
      AND u.updated_at=w.staff_updated_at)
 OR (s.parent_session_hash IS NULL AND u.updated_at=s.otp_staff_updated_at
      AND EXISTS (SELECT 1 FROM workforce_otp_members m WHERE m.id=s.otp_registration_id
          AND m.active AND m.staff_id=s.staff_id AND m.branch_id=s.branch_id)))
AND u.active AND u.role_id=s.role_id
AND b.active AND (r.name='OWNER_ADMIN' OR EXISTS (
    SELECT 1 FROM staff_branch_access a WHERE a.staff_user_id=u.id AND a.branch_id=s.branch_id))
AND EXISTS (SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
    WHERE rp.role_id=u.role_id AND p.name='ORDER_VIEW')
""";

    private final StaffAuthorizationService authorization;
    private final StaffSessionService web;
    private final EnhancementProperties flags;
    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();

    @Value("${gokul.staff-device-sessions.enabled:false}")
    private boolean enabled;

    /** Identifies an authenticated device and the single branch it may read. */
    public record Device(UUID id, long staffId, long branchId, OffsetDateTime expiresAt) {}

    /** Returns the credential only on successful issuance. */
    public record Issued(Device device, String token, String username) {}

    /**
     * Creates a staff device credential from an active, scoped and CSRF-verified web session.
     *
     * @param branchId branch permanently assigned to the credential
     * @param webToken authenticated browser session credential
     * @return credential with its server-authoritative scope
     */
    @Transactional
    public Issued issue(long branchId, String webToken) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "issue(long,String)");
        try {
            requireEnabled();
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.ORDER_VIEW);
            var principal = web.verify(webToken);
            long account = authorization.getCurrentStaff().getId();
            if (principal == null || principal.staffId() != account) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            UUID id = UUID.randomUUID();
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            var expiry =
                    jdbc.query(
                            """
INSERT INTO staff_device_sessions(id,token_hash,approval_hash,staff_id,parent_session_hash,branch_id,role_id,expires_at)
SELECT ?,?,?,u.id,w.token_hash,b.id,u.role_id,LEAST(w.expires_at,clock_timestamp()+interval '12 hours')
FROM staff_sessions w JOIN staff_users u ON u.id=w.staff_id
JOIN branches b ON b.id=? AND b.active
WHERE w.token_hash=? AND w.staff_id=? AND w.revoked_at IS NULL
    AND w.expires_at>clock_timestamp() AND u.active AND u.updated_at=w.staff_updated_at
RETURNING expires_at
""",
                            (rs, row) -> rs.getObject(1, OffsetDateTime.class),
                            id,
                            StaffSessionService.hash(token),
                            StaffSessionService.hash(token),
                            branchId,
                            StaffSessionService.hash(webToken),
                            account);
            if (expiry.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            return new Issued(
                    new Device(id, account, branchId, expiry.getFirst()),
                    token,
                    authorization.getCurrentStaff().getUsername());
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "issue(long,String)");
        }
    }

    /**
     * Exchanges an approved device password for a session that keeps its existing branch and parent
     * web authorization.
     */
    @Transactional
    public ApprovedDeviceLogin.Session login(ApprovedDeviceLogin input) {
        final long started =
                MethodTiming.start(StaffDeviceSessions.class, "login(ApprovedDeviceLogin)");
        try {
            requireEnabled();
            String token = input.sessionToken("staff");
            int changed =
                    jdbc.update(
                            """
UPDATE staff_device_sessions s SET token_hash=?
FROM staff_users u WHERE s.staff_id=u.id AND s.approval_hash=? AND u.username=?
  AND (s.token_hash=s.approval_hash OR s.token_hash=?)
  AND s.revoked_at IS NULL AND s.expires_at>clock_timestamp()
""",
                            StaffSessionService.hash(token),
                            StaffSessionService.hash(input.password()),
                            input.username().trim(),
                            StaffSessionService.hash(token));
            if (changed != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            verify("Bearer " + token);
            return new ApprovedDeviceLogin.Session(token);
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "login(ApprovedDeviceLogin)");
        }
    }

    /**
     * Verifies current branch and staff authorization before returning the device scope.
     *
     * @param bearer Authorization header
     * @return current profile and expiry for the active device
     */
    @Transactional(readOnly = true)
    public Device verify(String bearer) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "verify(String)");
        try {
            return jdbc
                    .query(
                            """
SELECT s.id,s.staff_id,s.branch_id,s.expires_at
FROM staff_device_sessions s LEFT JOIN staff_sessions w ON w.token_hash=s.parent_session_hash
JOIN staff_users u ON u.id=s.staff_id JOIN roles r ON r.id=u.role_id
JOIN branches b ON b.id=s.branch_id WHERE
"""
                                    + ACTIVE,
                            (rs, row) ->
                                    new Device(
                                            rs.getObject(1, UUID.class),
                                            rs.getLong(2),
                                            rs.getLong(3),
                                            rs.getObject(4, OffsetDateTime.class)),
                            tokenHash(bearer))
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "verify(String)");
        }
    }

    /**
     * Verifies the device and checks the current role permission used to mutate an order.
     *
     * @param bearer device credential
     * @param permission permission required by the action
     * @return scoped device actor
     */
    public Device verify(String bearer, PermissionName permission) {
        final long started =
                MethodTiming.start(StaffDeviceSessions.class, "verify(String,PermissionName)");
        try {
            var device = verify(bearer);
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
                            SELECT EXISTS (SELECT 1 FROM staff_users u
                            JOIN role_permissions rp ON rp.role_id=u.role_id
                            JOIN permissions p ON p.id=rp.permission_id
                            WHERE u.id=? AND u.active AND p.name=?)
                            """,
                            Boolean.class,
                            device.staffId(),
                            permission.name()))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            return device;
        } finally {
            MethodTiming.finish(
                    started, StaffDeviceSessions.class, "verify(String,PermissionName)");
        }
    }

    /**
     * Renews the current device only within its original twelve-hour sign-in window.
     *
     * @param bearer Authorization header
     * @return current scope after renewal
     */
    @Transactional
    public Device renew(String bearer) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "renew(String)");
        try {
            jdbc.update(
                            """
UPDATE staff_device_sessions s
SET expires_at=LEAST(w.expires_at,s.created_at+interval '12 hours')
FROM staff_sessions w,staff_users u,roles r,branches b
WHERE w.token_hash=s.parent_session_hash AND u.id=s.staff_id AND r.id=u.role_id
    AND b.id=s.branch_id AND
"""
                                    + ACTIVE,
                            tokenHash(bearer));
            // OTP sessions have a fixed twelve-hour lease and no parent browser session.
            // Verify still rejects disabled registrations and changed staff authorization.
            return verify(bearer);
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "renew(String)");
        }
    }

    /**
     * Revokes the device presenting the credential, including a repeated sign-out.
     *
     * @param bearer Authorization header
     */
    @Transactional
    public void signOut(String bearer) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "signOut(String)");
        try {
            jdbc.update(
                    "UPDATE staff_device_sessions SET revoked_at=clock_timestamp() WHERE"
                            + " token_hash=? AND revoked_at IS NULL",
                    tokenHash(bearer));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "signOut(String)");
        }
    }

    /** Lists the devices belonging to the current staff account and authorized branch. */
    @Transactional(readOnly = true)
    public List<Device> list(long branchId) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "list(long)");
        try {
            requireEnabled();
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.ORDER_VIEW);
            return jdbc.query(
                    """
SELECT s.id,s.staff_id,s.branch_id,s.expires_at FROM staff_device_sessions s
LEFT JOIN staff_sessions w ON w.token_hash=s.parent_session_hash
WHERE s.staff_id=? AND s.branch_id=? AND s.revoked_at IS NULL
AND s.expires_at>clock_timestamp()
AND ((w.revoked_at IS NULL AND w.expires_at>clock_timestamp()) OR
    (s.parent_session_hash IS NULL AND EXISTS (SELECT 1 FROM workforce_otp_members m
        WHERE m.id=s.otp_registration_id AND m.active)))
ORDER BY s.created_at DESC LIMIT 50
""",
                    (rs, row) ->
                            new Device(
                                    rs.getObject(1, UUID.class),
                                    rs.getLong(2),
                                    rs.getLong(3),
                                    rs.getObject(4, OffsetDateTime.class)),
                    authorization.getCurrentStaff().getId(),
                    branchId);
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "list(long)");
        }
    }

    /** Reports whether scoped device sessions may be used in this environment. */
    public boolean available() {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "available()");
        try {
            return enabled && flags.isSecureStaffSessions();
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "available()");
        }
    }

    /**
     * Revokes a device from the same staff account's authenticated browser portal.
     *
     * @param id device selected by the current account
     */
    @Transactional
    public void revoke(UUID id) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "revoke(UUID)");
        try {
            requireEnabled();
            jdbc.update(
                    "UPDATE staff_device_sessions SET revoked_at=clock_timestamp() WHERE id=? AND"
                            + " staff_id=? AND revoked_at IS NULL",
                    id,
                    authorization.getCurrentStaff().getId());
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "revoke(UUID)");
        }
    }

    /**
     * Validates the native credential format before hashing it for a database lookup.
     *
     * @param bearer Authorization header
     * @return stored token lookup key
     */
    private String tokenHash(String bearer) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "tokenHash(String)");
        try {
            requireEnabled();
            if (bearer == null || !bearer.matches("Bearer [A-Za-z0-9_-]{43}")) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            return StaffSessionService.hash(bearer.substring(7));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "tokenHash(String)");
        }
    }

    /** Restricts access to environments with secure browser and native credential handling. */
    private void requireEnabled() {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "requireEnabled()");
        try {
            if (!available()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "requireEnabled()");
        }
    }

    /** Lists branch devices for authorized branch management. */
    @Transactional(readOnly = true)
    public List<Device> managedList(long branchId) {
        final long started = MethodTiming.start(StaffDeviceSessions.class, "managedList(long)");
        try {
            requireEnabled();
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.ORDER_VIEW);
            if (!"MANAGER".equals(authorization.getCurrentStaff().getRole().getName()))
                authorization.requirePermission(PermissionName.BRANCH_MANAGE);
            return jdbc.query(
                    """
                    SELECT s.id,s.staff_id,s.branch_id,s.expires_at FROM staff_device_sessions s
                    WHERE s.branch_id=? AND s.revoked_at IS NULL AND s.expires_at>clock_timestamp()
                    ORDER BY s.created_at DESC LIMIT 100
                    """,
                    (rs, row) ->
                            new Device(
                                    rs.getObject(1, UUID.class),
                                    rs.getLong(2),
                                    rs.getLong(3),
                                    rs.getObject(4, OffsetDateTime.class)),
                    branchId);
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "managedList(long)");
        }
    }

    /** Revokes a selected branch phone and records the supervisor. */
    @Transactional
    public void managedRevoke(long branchId, UUID id) {
        final long started =
                MethodTiming.start(StaffDeviceSessions.class, "managedRevoke(long,UUID)");
        try {
            requireEnabled();
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.ORDER_VIEW);
            if (!"MANAGER".equals(authorization.getCurrentStaff().getRole().getName()))
                authorization.requirePermission(PermissionName.BRANCH_MANAGE);
            int changed =
                    jdbc.update(
                            """
                            UPDATE staff_device_sessions SET revoked_at=clock_timestamp()
                            WHERE id=? AND branch_id=? AND revoked_at IS NULL
                            """,
                            id,
                            branchId);
            if (changed > 0)
                jdbc.update(
                        """
INSERT INTO staff_device_revocations(device_id,branch_id,actor_id) VALUES (?,?,?)
""",
                        id,
                        branchId,
                        authorization.getCurrentStaff().getId());
        } finally {
            MethodTiming.finish(started, StaffDeviceSessions.class, "managedRevoke(long,UUID)");
        }
    }
}
