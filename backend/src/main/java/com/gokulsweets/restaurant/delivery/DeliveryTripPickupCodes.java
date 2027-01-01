package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.PickupCodeRejectedException;
import com.gokulsweets.restaurant.security.StaffSessionService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.UUID;

/** Short-lived branch handover proof for the device currently enrolled to an accepted trip. */
@Service
@RequiredArgsConstructor
public class DeliveryTripPickupCodes {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final RiderDevices devices;

    /** Private pickup code, or a lockout expiry with no code when attempts are exhausted. */
    public record PickupCode(String code, OffsetDateTime expiresAt) {}

    /** Issues or recovers the current code for the signed-in rider's accepted trip. */
    @Transactional
    public PickupCode issue(String bearer, UUID trip) {
        final long started =
                MethodTiming.start(DeliveryTripPickupCodes.class, "issue(String,UUID)");
        try {
            var rider = devices.workspace(bearer);
            String deviceHash = StaffSessionService.hash(bearer.substring(7));
            // Use the dispatch lock order: rider before trip. Re-check the device after the lock.
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.riderId());
            var accepted =
                    jdbc.queryForList(
                            """
SELECT t.id FROM delivery_trips t JOIN rider_devices d ON d.rider_id=t.rider_id
JOIN delivery_pilot_riders r ON r.id=t.rider_id
WHERE t.id=? AND t.rider_id=? AND t.branch_id=? AND t.state='ACCEPTED'
  AND NOT t.pending_revision AND r.active AND NOT d.revoked AND d.expires_at>clock_timestamp()
  AND d.token_hash=? AND d.shift IN ('ACTIVE','PAUSED') FOR UPDATE OF t
""",
                            UUID.class,
                            trip,
                            rider.riderId(),
                            rider.branchId(),
                            deviceHash);
            if (accepted.isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Pickup code unavailable. Check your shift and current trip.");
            }
            // An older rider can request the legacy direction once. Rotate proof without
            // extending its validity or resetting the attempts; staff must verify the new code.
            jdbc.update(
                    """
INSERT INTO delivery_trip_pickup_codes(trip_id,device_hash,code,expires_at)
VALUES (?,?,?,clock_timestamp()+interval '5 minutes')
ON CONFLICT(trip_id) DO UPDATE SET device_hash=excluded.device_hash,
    code=CASE WHEN delivery_trip_pickup_codes.code=excluded.code
        THEN lpad(((excluded.code::integer+1)%1000000)::text,6,'0') ELSE excluded.code END,
    expires_at=CASE WHEN delivery_trip_pickup_codes.staff_issued
        AND delivery_trip_pickup_codes.device_hash=excluded.device_hash
        AND delivery_trip_pickup_codes.expires_at>clock_timestamp()
        THEN delivery_trip_pickup_codes.expires_at ELSE excluded.expires_at END,
    failed_attempts=CASE WHEN delivery_trip_pickup_codes.staff_issued
        AND delivery_trip_pickup_codes.device_hash=excluded.device_hash
        AND delivery_trip_pickup_codes.expires_at>clock_timestamp()
        THEN delivery_trip_pickup_codes.failed_attempts ELSE 0 END,
    staff_issued=false
WHERE delivery_trip_pickup_codes.expires_at<=clock_timestamp()
   OR delivery_trip_pickup_codes.device_hash<>excluded.device_hash
   OR delivery_trip_pickup_codes.staff_issued
""",
                    trip,
                    deviceHash,
                    String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000)));
            return jdbc.queryForObject(
                    "SELECT CASE WHEN failed_attempts<5 AND NOT staff_issued THEN code"
                            + " END,expires_at FROM delivery_trip_pickup_codes WHERE trip_id=?",
                    (rs, row) ->
                            new PickupCode(rs.getString(1), rs.getObject(2, OffsetDateTime.class)),
                    trip);
        } finally {
            MethodTiming.finish(started, DeliveryTripPickupCodes.class, "issue(String,UUID)");
        }
    }

    /** Issues a branch-only code after the caller locks and checks the exact package manifest. */
    @Transactional(propagation = Propagation.MANDATORY)
    public PickupCode issueStaff(UUID trip) {
        final long started = MethodTiming.start(DeliveryTripPickupCodes.class, "issueStaff(UUID)");
        try {
            jdbc.update(
                    """
INSERT INTO delivery_trip_pickup_codes(trip_id,device_hash,code,expires_at,staff_issued)
SELECT t.id,d.token_hash,?,clock_timestamp()+interval '5 minutes',true
FROM delivery_trips t JOIN rider_devices d ON d.rider_id=t.rider_id
JOIN delivery_pilot_riders r ON r.id=t.rider_id
WHERE t.id=? AND t.state='ACCEPTED' AND NOT t.pending_revision AND r.active
  AND NOT d.revoked AND d.shift IN ('ACTIVE','PAUSED') AND d.expires_at>clock_timestamp()
ON CONFLICT(trip_id) DO UPDATE SET device_hash=excluded.device_hash,code=excluded.code,
  expires_at=excluded.expires_at,failed_attempts=0,staff_issued=true
WHERE delivery_trip_pickup_codes.expires_at<=clock_timestamp()
   OR delivery_trip_pickup_codes.device_hash<>excluded.device_hash
""",
                    String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000)),
                    trip);
            return jdbc
                    .query(
                            """
SELECT CASE WHEN p.failed_attempts<5 AND p.staff_issued THEN p.code END,p.expires_at
FROM delivery_trip_pickup_codes p JOIN delivery_trips t ON t.id=p.trip_id
JOIN rider_devices d ON d.rider_id=t.rider_id JOIN delivery_pilot_riders r ON r.id=t.rider_id
WHERE p.trip_id=? AND t.state='ACCEPTED' AND NOT t.pending_revision AND r.active
  AND NOT d.revoked AND d.shift IN ('ACTIVE','PAUSED') AND d.expires_at>clock_timestamp()
  AND d.token_hash=p.device_hash AND p.expires_at>clock_timestamp()
""",
                            (rs, row) ->
                                    new PickupCode(
                                            rs.getString(1), rs.getObject(2, OffsetDateTime.class)),
                            trip)
                    .stream()
                    .findFirst()
                    .orElseThrow(
                            () ->
                                    new ResponseStatusException(
                                            HttpStatus.CONFLICT, "Pickup code unavailable."));
        } finally {
            MethodTiming.finish(started, DeliveryTripPickupCodes.class, "issueStaff(UUID)");
        }
    }

    /**
     * Consumes a valid code in the transaction that records custody. The caller holds the rider and
     * trip locks and commits failed attempts without handing over an order.
     */
    @Transactional(
            propagation = Propagation.MANDATORY,
            noRollbackFor = PickupCodeRejectedException.class)
    public void consume(UUID trip, String code) {
        final long started =
                MethodTiming.start(DeliveryTripPickupCodes.class, "consume(UUID,String)");
        try {
            consume(trip, code, false);
        } finally {
            MethodTiming.finish(started, DeliveryTripPickupCodes.class, "consume(UUID,String)");
        }
    }

    /** Consumes only a code issued for the requested direction of handover. */
    @Transactional(
            propagation = Propagation.MANDATORY,
            noRollbackFor = PickupCodeRejectedException.class)
    public void consume(UUID trip, String code, boolean staffIssued) {
        final long started =
                MethodTiming.start(DeliveryTripPickupCodes.class, "consume(UUID,String,boolean)");
        try {
            if (code == null || !code.matches("[0-9]{6}")) {
                throw new PickupCodeRejectedException("Enter the six-digit branch pickup code.");
            }
            int consumed =
                    jdbc.update(
                            """
DELETE FROM delivery_trip_pickup_codes p
USING delivery_trips t JOIN rider_devices d ON d.rider_id=t.rider_id
WHERE p.trip_id=? AND t.id=p.trip_id AND d.token_hash=p.device_hash
  AND NOT d.revoked AND d.shift IN ('ACTIVE','PAUSED') AND d.expires_at>clock_timestamp()
  AND p.expires_at>clock_timestamp() AND p.failed_attempts<5 AND p.code=? AND p.staff_issued=?
""",
                            trip,
                            code,
                            staffIssued);
            if (consumed == 1) return;
            var failed =
                    jdbc.queryForList(
                            """
UPDATE delivery_trip_pickup_codes SET failed_attempts=failed_attempts+1
WHERE trip_id=? AND expires_at>clock_timestamp() AND failed_attempts<5 AND staff_issued=?
RETURNING failed_attempts
""",
                            Integer.class,
                            trip,
                            staffIssued);
            if (failed.contains(5)
                    || Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_trip_pickup_codes WHERE"
                                            + " trip_id=? AND expires_at>clock_timestamp() AND"
                                            + " failed_attempts>=5 AND staff_issued=?)",
                                    Boolean.class,
                                    trip,
                                    staffIssued))) {
                throw new PickupCodeRejectedException(
                        "Too many tries. Check when a new pickup code is" + " available.");
            }
            throw new PickupCodeRejectedException(
                    "Pickup code incorrect or expired. Ask for the current pickup code.");
        } finally {
            MethodTiming.finish(
                    started, DeliveryTripPickupCodes.class, "consume(UUID,String,boolean)");
        }
    }
}
