package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.ApprovedDeviceLogin;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** Manages rider credentials and presence independently from customer and staff identities. */
@Service
@RequiredArgsConstructor
public class RiderDevices {
    private final JdbcTemplate jdbc;
    private final StaffAuthorizationService authorization;
    private final SecureRandom random = new SecureRandom();

    @Value("${gokul.rider-devices.enabled:false}")
    private boolean enabled;

    /** Minimal state visible on the authenticated rider app. */
    public record Workspace(
            long riderId,
            long branchId,
            String name,
            String shift,
            List<Job> jobs,
            String locationStatus) {}

    /** Assignment reference scoped to the authenticated rider. */
    public record Job(String orderNumber, String state) {}

    /** Authorized branch roster entry and dispatch presence. */
    public record Roster(
            long riderId, String name, boolean active, String presence, List<String> zones) {}

    /** Approved token returned to the branch supervisor once. */
    public record Enrollment(String token, String username) {}

    /** Validated identity used to scope all rider operations. */
    private record Identity(
            long id, long branchId, String name, String presence, String locationStatus) {}

    private static final String PRESENCE =
            """
CASE WHEN NOT r.active THEN 'SUSPENDED'
     WHEN d.rider_id IS NULL THEN 'MANUAL'
     WHEN d.revoked OR d.expires_at<=clock_timestamp() THEN 'REVOKED'
     WHEN d.shift='ACTIVE' AND d.last_seen<=clock_timestamp()-interval '2 minutes' THEN 'STALE'
     ELSE d.shift END
""";

    /** Approves a replacement device and ends any previous shift. */
    @Transactional
    public Enrollment enroll(long branch, long rider) {
        final long started = MethodTiming.start(RiderDevices.class, "enroll(long,long)");
        try {
            authorize(branch, true);
            if (jdbc.queryForList(
                            "SELECT id FROM delivery_pilot_riders WHERE id=? AND branch_id=? AND"
                                    + " active FOR UPDATE",
                            Long.class,
                            rider,
                            branch)
                    .isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            jdbc.update(
                    """
INSERT INTO rider_devices(rider_id,token_hash,approval_hash,expires_at) VALUES (?,?,?,clock_timestamp()+interval '14 days')
ON CONFLICT(rider_id) DO UPDATE SET token_hash=excluded.token_hash,approval_hash=excluded.approval_hash,
expires_at=excluded.expires_at,revoked=false,otp_registration_id=NULL,shift='OFF_DUTY',shift_started_at=date_trunc('milliseconds',clock_timestamp()),last_seen=clock_timestamp(),latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL
""",
                    rider,
                    hash(token),
                    hash(token));
            jdbc.update("DELETE FROM rider_push_devices WHERE rider_id=?", rider);
            return new Enrollment(token, "rider-" + rider);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "enroll(long,long)");
        }
    }

    /**
     * Authenticates one roster member using the username and password of a live branch approval.
     */
    @Transactional
    public ApprovedDeviceLogin.Session login(ApprovedDeviceLogin input) {
        final long started = MethodTiming.start(RiderDevices.class, "login(ApprovedDeviceLogin)");
        try {
            requireEnabled();
            String token = input.sessionToken("rider");
            // Match the roster-before-device lock order used by enrollment and revocation.
            var riders =
                    jdbc.queryForList(
                            """
SELECT r.id FROM delivery_pilot_riders r JOIN branches b ON b.id=r.branch_id
JOIN rider_devices d ON d.rider_id=r.id
WHERE d.approval_hash=? AND ('rider-' || r.id)=? AND r.active AND b.active FOR UPDATE OF r
""",
                            Long.class,
                            hash(input.password()),
                            input.username().trim());
            if (riders.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            int changed =
                    jdbc.update(
                            """
UPDATE rider_devices SET token_hash=? WHERE rider_id=? AND approval_hash=?
  AND (token_hash=approval_hash OR token_hash=?)
  AND NOT revoked AND expires_at>clock_timestamp()
""",
                            hash(token),
                            riders.getFirst(),
                            hash(input.password()),
                            hash(token));
            if (changed != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            return new ApprovedDeviceLogin.Session(token);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "login(ApprovedDeviceLogin)");
        }
    }

    /** Returns current device and shift presence for the authorized branch. */
    @Transactional(readOnly = true)
    public List<Roster> roster(long branch) {
        final long started = MethodTiming.start(RiderDevices.class, "roster(long)");
        try {
            authorize(branch, false);
            return jdbc.query(
                    "SELECT r.id,r.display_name,r.active,"
                            + PRESENCE
                            + """
AS presence, ARRAY(SELECT DISTINCT z.locality_key || ' (' || z.postal_code || ')'
    FROM delivery_rider_availability v JOIN delivery_capacity_windows w ON w.id=v.window_id
    JOIN delivery_zones z ON z.id=w.zone_id
    WHERE v.rider_id=r.id AND v.available AND z.branch_id=r.branch_id
    AND z.active AND NOT z.rider_paused AND NOT w.paused
    AND (w.service_date+w.ends_at) AT TIME ZONE 'Asia/Kolkata'>clock_timestamp()
    ORDER BY 1) AS zones
FROM delivery_pilot_riders r LEFT JOIN rider_devices d ON d.rider_id=r.id
WHERE r.branch_id=? ORDER BY r.display_name,r.id
""",
                    (rs, row) ->
                            new Roster(
                                    rs.getLong(1),
                                    rs.getString(2),
                                    rs.getBoolean(3),
                                    rs.getString(4),
                                    List.of((String[]) rs.getArray(5).getArray())),
                    branch);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "roster(long)");
        }
    }

    /** Revokes a lost or replaced phone and optionally suspends the rider account. */
    @Transactional
    public void revoke(long branch, long rider, boolean suspend) {
        final long started = MethodTiming.start(RiderDevices.class, "revoke(long,long,boolean)");
        try {
            authorize(branch, true);
            if (jdbc.queryForList(
                            "SELECT id FROM delivery_pilot_riders WHERE id=? AND branch_id=? FOR"
                                    + " UPDATE",
                            Long.class,
                            rider,
                            branch)
                    .isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            jdbc.update(
                    """
INSERT INTO rider_devices(rider_id,token_hash,expires_at,revoked)
VALUES (?,?,clock_timestamp(),true)
ON CONFLICT(rider_id) DO UPDATE SET revoked=true,shift='OFF_DUTY',latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL
""",
                    rider,
                    hash(java.util.UUID.randomUUID().toString()));
            jdbc.update("DELETE FROM rider_push_devices WHERE rider_id=?", rider);
            if (jdbc.update(
                            "UPDATE workforce_otp_members SET active=false WHERE rider_id=? AND"
                                    + " active",
                            rider)
                    > 0)
                jdbc.update(
                        "UPDATE delivery_pilot_riders SET"
                                + " workforce_otp_revision=workforce_otp_revision+1 WHERE id=?",
                        rider);
            if (suspend)
                jdbc.update("UPDATE delivery_pilot_riders SET active=false WHERE id=?", rider);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "revoke(long,long,boolean)");
        }
    }

    /** Reads only the authenticated rider’s assignment references and current shift. */
    @Transactional(readOnly = true)
    public Workspace workspace(String bearer) {
        final long started = MethodTiming.start(RiderDevices.class, "workspace(String)");
        try {
            var rider = identity(bearer);
            var jobs =
                    jdbc.query(
                            """
SELECT o.order_number,a.state FROM delivery_pilot_assignments a JOIN orders o ON o.id=a.order_id
WHERE a.rider_id=? AND o.branch_id=? AND a.state IN ('ASSIGNED','DISPATCHED')
ORDER BY a.assigned_at LIMIT 50
""",
                            (rs, row) -> new Job(rs.getString(1), rs.getString(2)),
                            rider.id(),
                            rider.branchId());
            return new Workspace(
                    rider.id(),
                    rider.branchId(),
                    rider.name(),
                    rider.presence(),
                    jobs,
                    rider.locationStatus());
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "workspace(String)");
        }
    }

    /** Starts, pauses, ends or renews the authenticated rider’s shift. */
    @Transactional
    public void shift(String bearer, String command) {
        final long started = MethodTiming.start(RiderDevices.class, "shift(String,String)");
        try {
            var rider = identity(bearer);
            // Acquire the same roster lock used by dispatch before changing eligibility.
            jdbc.queryForObject(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.id());
            rider = identity(bearer);
            // Retrying Start after a lost response should restore presence without resetting GPS.
            if ("HEARTBEAT".equals(command)
                    || ("ACTIVE".equals(command)
                            && ("ACTIVE".equals(rider.presence())
                                    || "STALE".equals(rider.presence())))) {
                jdbc.update(
                        "UPDATE rider_devices SET last_seen=clock_timestamp() WHERE rider_id=? AND"
                                + " shift='ACTIVE'",
                        rider.id());
                return;
            }
            if (command == null || !List.of("ACTIVE", "PAUSED", "OFF_DUTY").contains(command)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            jdbc.update(
                    "UPDATE rider_devices SET"
                        + " shift=?,shift_started_at=date_trunc('milliseconds',clock_timestamp()),last_seen=clock_timestamp(),latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL"
                        + " WHERE rider_id=? AND shift<>?",
                    command,
                    rider.id(),
                    command);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "shift(String,String)");
        }
    }

    /** Checks that current rider, branch and credential are all active. */
    private Identity identity(String bearer) {
        final long started = MethodTiming.start(RiderDevices.class, "identity(String)");
        try {
            requireEnabled();
            if (bearer == null || !bearer.matches("Bearer [A-Za-z0-9_-]{43}"))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            return jdbc
                    .query(
                            "SELECT r.id,r.branch_id,r.display_name,"
                                    + PRESENCE
                                    + """
AS presence,
CASE WHEN d.shift<>'ACTIVE' THEN 'OFF_SHIFT'
     WHEN d.location_at>clock_timestamp()-interval '2 minutes' AND d.location_accuracy IS NOT NULL THEN 'FRESH'
     ELSE 'STALE' END AS location_status
FROM rider_devices d JOIN delivery_pilot_riders r ON r.id=d.rider_id
JOIN branches b ON b.id=r.branch_id
WHERE d.token_hash=? AND r.active AND b.active AND NOT d.revoked AND d.expires_at>clock_timestamp()
AND (d.otp_registration_id IS NULL OR EXISTS (SELECT 1 FROM workforce_otp_members m
    WHERE m.id=d.otp_registration_id AND m.active AND m.rider_id=r.id AND m.branch_id=r.branch_id))
""",
                            (rs, row) ->
                                    new Identity(
                                            rs.getLong(1),
                                            rs.getLong(2),
                                            rs.getString(3),
                                            rs.getString(4),
                                            rs.getString(5)),
                            hash(bearer.substring(7)))
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "identity(String)");
        }
    }

    /** Combines feature gating, branch scoping and staff permissions for administration. */
    private void authorize(long branch, boolean manage) {
        final long started = MethodTiming.start(RiderDevices.class, "authorize(long,boolean)");
        try {
            requireEnabled();
            authorization.requireBranchAccess(branch);
            authorization.requirePermission(
                    manage ? PermissionName.BRANCH_MANAGE : PermissionName.ORDER_VIEW);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "authorize(long,boolean)");
        }
    }

    /** Hides unreleased rider endpoints. */
    private void requireEnabled() {
        final long started = MethodTiming.start(RiderDevices.class, "requireEnabled()");
        try {
            if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "requireEnabled()");
        }
    }

    /** Stores only a digest of the random credential. */
    private String hash(String token) {
        final long started = MethodTiming.start(RiderDevices.class, "hash(String)");
        try {
            try {
                return HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(token.getBytes(StandardCharsets.US_ASCII)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "hash(String)");
        }
    }

    /** Revokes the presented rider credential under the same roster lock as shift changes. */
    @Transactional
    public void signOut(String bearer) {
        final long started = MethodTiming.start(RiderDevices.class, "signOut(String)");
        try {
            requireEnabled();
            if (bearer == null || !bearer.matches("Bearer [A-Za-z0-9_-]{43}"))
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            String digest = hash(bearer.substring(7));
            var ids =
                    jdbc.queryForList(
                            "SELECT rider_id FROM rider_devices WHERE token_hash=?",
                            Long.class,
                            digest);
            if (ids.isEmpty()) return;
            jdbc.queryForObject(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    ids.getFirst());
            jdbc.update(
                    "UPDATE rider_devices SET"
                        + " revoked=true,shift='OFF_DUTY',latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL"
                        + " WHERE token_hash=?",
                    digest);
            jdbc.update(
                    "DELETE FROM rider_push_devices WHERE rider_id=? AND credential_hash=?",
                    ids.getFirst(),
                    digest);
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "signOut(String)");
        }
    }

    /** Reactivates a suspended rider while requiring a fresh device approval. */
    @Transactional
    public void reactivate(long branch, long rider) {
        final long started = MethodTiming.start(RiderDevices.class, "reactivate(long,long)");
        try {
            authorize(branch, true);
            if (jdbc.update(
                            "UPDATE delivery_pilot_riders SET active=true WHERE id=? AND"
                                    + " branch_id=? AND NOT active",
                            rider,
                            branch)
                    == 1) {
                jdbc.update(
                        "UPDATE rider_devices SET"
                            + " revoked=true,shift='OFF_DUTY',latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL"
                            + " WHERE rider_id=?",
                        rider);
                jdbc.update("DELETE FROM rider_push_devices WHERE rider_id=?", rider);
                jdbc.update(
                        "INSERT INTO rider_management_audit(rider_id,actor_id,action) VALUES"
                                + " (?,?,'REACTIVATED')",
                        rider,
                        authorization.getCurrentStaff().getId());
            }
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "reactivate(long,long)");
        }
    }

    /**
     * Discards coordinates once they have been unusable for several minutes. Shift changes and
     * revocation clear samples immediately. The update predicate preserves any newer concurrent
     * fix.
     */
    @Scheduled(fixedDelayString = "${gokul.rider-devices.location-prune-ms:60000}")
    public void pruneStaleLocation() {
        final long started = MethodTiming.start(RiderDevices.class, "pruneStaleLocation()");
        try {
            jdbc.update(
                    """
UPDATE rider_devices SET latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL
WHERE location_at<=clock_timestamp()-interval '10 minutes'
""");
        } finally {
            MethodTiming.finish(started, RiderDevices.class, "pruneStaleLocation()");
        }
    }

    /** Records the most recent accurate sample from an authorized on-duty rider. */
    @Transactional
    public void location(
            String bearer,
            double latitude,
            double longitude,
            long sampledAtMillis,
            double accuracy) {
        final long started =
                MethodTiming.start(
                        RiderDevices.class, "location(String,double,double,long,double)");
        try {
            if (!Double.isFinite(latitude)
                    || !Double.isFinite(longitude)
                    || Math.abs(latitude) > 90
                    || Math.abs(longitude) > 180
                    || !Double.isFinite(accuracy)
                    || accuracy < 0
                    || accuracy > 100
                    || sampledAtMillis < System.currentTimeMillis() - 120_000
                    || sampledAtMillis > System.currentTimeMillis() + 5_000)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            var rider = identity(bearer);
            jdbc.queryForObject(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.id());
            rider = identity(bearer);
            if (!"ACTIVE".equals(rider.presence()) && !"STALE".equals(rider.presence()))
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            jdbc.update(
                    """
UPDATE rider_devices SET latitude=?,longitude=?,location_at=to_timestamp(?/1000.0),location_accuracy=?,last_seen=clock_timestamp()
WHERE rider_id=? AND (location_at IS NULL OR location_at<to_timestamp(?/1000.0))
AND to_timestamp(?/1000.0)>clock_timestamp()-interval '2 minutes' AND to_timestamp(?/1000.0)>=shift_started_at

""",
                    latitude,
                    longitude,
                    sampledAtMillis,
                    accuracy,
                    rider.id(),
                    sampledAtMillis,
                    sampledAtMillis,
                    sampledAtMillis);
        } finally {
            MethodTiming.finish(
                    started, RiderDevices.class, "location(String,double,double,long,double)");
        }
    }
}
