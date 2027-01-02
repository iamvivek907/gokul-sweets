package com.gokulsweets.restaurant.staff.notification;

import com.gokulsweets.restaurant.delivery.DeliveryTrips;
import com.gokulsweets.restaurant.delivery.RiderDevices;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.concurrent.*;

/**
 * Rider-specific generic notification outbox; no address, order number or payout leaves the API.
 */
@Service
@RequiredArgsConstructor
public class RiderOfferPush {
    private final RiderDevices devices;
    private final DeliveryTrips trips;
    private final NativePushTransport transport;
    private final JdbcTemplate jdbc;
    private static final int WORKERS_PER_PROVIDER = 3;
    private final Semaphore androidSlots = new Semaphore(WORKERS_PER_PROVIDER);
    private final Semaphore iosSlots = new Semaphore(WORKERS_PER_PROVIDER);
    private final ExecutorService worker =
            Executors.newFixedThreadPool(
                    2 * WORKERS_PER_PROVIDER,
                    r -> {
                        var t = new Thread(r, "rider-offer-push");
                        t.setDaemon(true);
                        return t;
                    });

    /** Whether this phone is registered and its provider configured. */
    public record Health(boolean registered, boolean configured) {}

    /** Leased offer and provider destination. */
    private record Delivery(
            UUID trip,
            long rider,
            String platform,
            String token,
            UUID generation,
            long expiresAt,
            int attempts) {}

    private static final String LIVE =
            """
d.token_hash=p.credential_hash AND NOT d.revoked AND d.expires_at>clock_timestamp()
AND d.shift='ACTIVE' AND d.last_seen>clock_timestamp()-interval '2 minutes' AND d.location_at>clock_timestamp()-interval '2 minutes'
AND r.active AND b.active AND r.branch_id=t.branch_id AND t.state='OFFERED' AND t.offer_expires_at>clock_timestamp()
""";

    /** Registers only the authenticated, still-current rider phone. */
    @Transactional
    public void register(String bearer, String platform, String token) {
        final long started =
                MethodTiming.start(RiderOfferPush.class, "register(String,String,String)");
        try {
            var rider = devices.workspace(bearer);
            if (!("ANDROID".equals(platform)
                            && token != null
                            && token.matches("[A-Za-z0-9_:-]{20,1024}"))
                    && !("IOS".equals(platform)
                            && token != null
                            && token.matches("[a-f0-9]{32,256}")))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            jdbc.query(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                    rs -> {},
                    "rider-push-registration");
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.riderId());
            devices.workspace(bearer);
            // Token handoff serializes even when two devices attempt to register the same provider
            // token.
            jdbc.query(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                    rs -> {},
                    "rider-push:" + platform + ":" + token);
            jdbc.update(
                    "DELETE FROM rider_push_devices WHERE platform=? AND token=? AND rider_id<>?",
                    platform,
                    token,
                    rider.riderId());
            jdbc.update(
                    """
INSERT INTO rider_push_devices(rider_id,credential_hash,platform,token,registration_generation)
SELECT rider_id,token_hash,?,?,? FROM rider_devices WHERE rider_id=?
ON CONFLICT(rider_id) DO UPDATE SET credential_hash=excluded.credential_hash,platform=excluded.platform,token=excluded.token,registration_generation=excluded.registration_generation
""",
                    platform,
                    token,
                    UUID.randomUUID(),
                    rider.riderId());
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "register(String,String,String)");
        }
    }

    /** Unregisters push for this credential only. */
    @Transactional
    public void remove(String bearer) {
        final long started = MethodTiming.start(RiderOfferPush.class, "remove(String)");
        try {
            var rider = devices.workspace(bearer);
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.riderId());
            devices.workspace(bearer);
            jdbc.update("DELETE FROM rider_push_devices WHERE rider_id=?", rider.riderId());
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "remove(String)");
        }
    }

    /** Reports the authenticated phone's registration and provider configuration. */
    @Transactional(readOnly = true)
    public Health health(String bearer) {
        final long started = MethodTiming.start(RiderOfferPush.class, "health(String)");
        try {
            var rider = devices.workspace(bearer);
            return jdbc
                    .query(
                            """
SELECT p.platform FROM rider_push_devices p JOIN rider_devices d ON d.rider_id=p.rider_id
WHERE p.rider_id=? AND p.credential_hash=d.token_hash AND NOT d.revoked
""",
                            (rs, row) -> new Health(true, transport.configured(rs.getString(1))),
                            rider.riderId())
                    .stream()
                    .findFirst()
                    .orElse(new Health(false, false));
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "health(String)");
        }
    }

    /** Runs on a separate worker to avoid delaying staff alerts and order acceptance. */
    @Scheduled(fixedDelayString = "${gokul.rider-push.interval-ms:2000}")
    public void schedule() {
        final long started = MethodTiming.start(RiderOfferPush.class, "schedule()");
        try {
            if (!trips.available()
                    || (!transport.configured("ANDROID") && !transport.configured("IOS"))) return;
            if (transport.configured("ANDROID")) scheduleProvider("ANDROID", androidSlots);
            if (transport.configured("IOS")) scheduleProvider("IOS", iosSlots);
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "schedule()");
        }
    }

    /**
     * Replenishes only this provider's idle capacity; a stalled provider cannot occupy the other
     * lane.
     */
    private void scheduleProvider(String platform, Semaphore slots) {
        final long started =
                MethodTiming.start(RiderOfferPush.class, "scheduleProvider(String,Semaphore)");
        try {
            int free = slots.availablePermits();
            for (int i = 0; i < free && slots.tryAcquire(); i++) {
                try {
                    worker.execute(
                            () -> {
                                try {
                                    dispatch(platform);
                                } finally {
                                    slots.release();
                                }
                            });
                } catch (java.util.concurrent.RejectedExecutionException stopped) {
                    slots.release();
                }
            }
        } finally {
            MethodTiming.finish(
                    started, RiderOfferPush.class, "scheduleProvider(String,Semaphore)");
        }
    }

    /**
     * Leases live, unexpired offers and sends without holding database locks during network I/O.
     */
    public void dispatch() {
        final long started = MethodTiming.start(RiderOfferPush.class, "dispatch()");
        try {
            dispatch(null);
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "dispatch()");
        }
    }

    /** Stages and delivers only for the selected provider, or both for a synchronous dispatch. */
    void dispatch(String platform) {
        final long started = MethodTiming.start(RiderOfferPush.class, "dispatch(String)");
        try {
            boolean android =
                    (platform == null || "ANDROID".equals(platform))
                            && transport.configured("ANDROID");
            boolean ios =
                    (platform == null || "IOS".equals(platform)) && transport.configured("IOS");
            if (!trips.available() || (!android && !ios)) return;
            jdbc.update(
                    "DELETE FROM rider_offer_push_outbox n USING delivery_trips t WHERE"
                            + " n.trip_id=t.id AND t.offer_expires_at<clock_timestamp()-interval '1"
                            + " day'");
            jdbc.update(
                    """
INSERT INTO rider_offer_push_outbox(trip_id)
SELECT t.id FROM delivery_trips t JOIN rider_push_devices p ON p.rider_id=t.rider_id
JOIN rider_devices d ON d.rider_id=p.rider_id JOIN delivery_pilot_riders r ON r.id=t.rider_id
JOIN branches b ON b.id=t.branch_id WHERE ((p.platform='ANDROID' AND ?) OR (p.platform='IOS' AND ?)) AND
"""
                            + LIVE
                            + " ON CONFLICT(trip_id) DO NOTHING",
                    android,
                    ios);
            jdbc.update(
                    """
UPDATE rider_offer_push_outbox n SET state='FAILED' FROM delivery_trips t
WHERE t.id=n.trip_id AND n.state IN ('QUEUED','SENT') AND (t.state<>'OFFERED' OR t.offer_expires_at<=clock_timestamp())
""");
            for (int slot = 0; slot < 6; slot++) {
                var due =
                        jdbc.query(
                                """
WITH due AS (
SELECT n.trip_id,t.rider_id,p.platform,p.token,p.registration_generation,extract(epoch FROM t.offer_expires_at)::bigint expires_at
FROM rider_offer_push_outbox n JOIN delivery_trips t ON t.id=n.trip_id
JOIN rider_push_devices p ON p.rider_id=t.rider_id JOIN rider_devices d ON d.rider_id=p.rider_id
JOIN delivery_pilot_riders r ON r.id=t.rider_id JOIN branches b ON b.id=t.branch_id
WHERE n.state IN ('QUEUED','SENT') AND n.next_at<=clock_timestamp() AND ((p.platform='ANDROID' AND ?) OR (p.platform='IOS' AND ?)) AND
"""
                                        + LIVE
                                        + """
ORDER BY t.offer_expires_at LIMIT 1 FOR UPDATE OF n SKIP LOCKED)
UPDATE rider_offer_push_outbox n SET attempts=attempts+1,state='QUEUED',next_at=clock_timestamp()+interval '35 seconds'
FROM due WHERE n.trip_id=due.trip_id RETURNING n.trip_id,due.rider_id,due.platform,due.token,due.registration_generation,due.expires_at,n.attempts
""",
                                (rs, row) ->
                                        new Delivery(
                                                rs.getObject(1, UUID.class),
                                                rs.getLong(2),
                                                rs.getString(3),
                                                rs.getString(4),
                                                rs.getObject(5, UUID.class),
                                                rs.getLong(6),
                                                rs.getInt(7)),
                                android,
                                ios);
                if (due.isEmpty()) break;
                var d = due.getFirst();
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS(SELECT 1 FROM delivery_trips t JOIN rider_push_devices p ON p.rider_id=t.rider_id
JOIN rider_devices d ON d.rider_id=p.rider_id JOIN delivery_pilot_riders r ON r.id=t.rider_id
JOIN branches b ON b.id=t.branch_id JOIN rider_offer_push_outbox n ON n.trip_id=t.id
WHERE t.id=? AND p.token=? AND p.platform=? AND p.registration_generation=? AND n.attempts=? AND n.state='QUEUED' AND n.next_at>clock_timestamp() AND
"""
                                        + LIVE
                                        + ")",
                                Boolean.class,
                                d.trip(),
                                d.token(),
                                d.platform(),
                                d.generation(),
                                d.attempts()))) {
                    jdbc.update(
                            "UPDATE rider_offer_push_outbox SET next_at=clock_timestamp()+interval"
                                + " '2 seconds' WHERE trip_id=? AND attempts=? AND state='QUEUED'",
                            d.trip(),
                            d.attempts());
                    continue;
                }
                var result =
                        transport.sendRider(
                                d.platform(), d.token(), d.trip().toString(), d.expiresAt());
                if (result == NativePushTransport.Result.SENT)
                    jdbc.update(
                            "UPDATE rider_offer_push_outbox SET state='SENT',failures=0,"
                                    + " next_at=clock_timestamp()+interval '12 seconds' WHERE"
                                    + " trip_id=? AND attempts=?",
                            d.trip(),
                            d.attempts());
                else if (result == NativePushTransport.Result.INVALID)
                    jdbc.update(
                            "DELETE FROM rider_push_devices WHERE rider_id=? AND platform=? AND"
                                + " token=? AND registration_generation=? AND EXISTS (SELECT 1 FROM"
                                + " rider_offer_push_outbox n WHERE n.trip_id=? AND n.attempts=?)",
                            d.rider(),
                            d.platform(),
                            d.token(),
                            d.generation(),
                            d.trip(),
                            d.attempts());
                if (result != NativePushTransport.Result.SENT)
                    jdbc.update(
                            "UPDATE rider_offer_push_outbox SET failures=failures+1,"
                                + " next_at=clock_timestamp()+interval '4 seconds' WHERE trip_id=?"
                                + " AND attempts=? AND state='QUEUED'",
                            d.trip(),
                            d.attempts());
            }
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "dispatch(String)");
        }
    }

    /** Stops the provider worker when the application shuts down. */
    @PreDestroy
    public void close() {
        final long started = MethodTiming.start(RiderOfferPush.class, "close()");
        try {
            worker.shutdownNow();
        } finally {
            MethodTiming.finish(started, RiderOfferPush.class, "close()");
        }
    }
}
