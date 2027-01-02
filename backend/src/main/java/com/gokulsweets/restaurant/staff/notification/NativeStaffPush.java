package com.gokulsweets.restaurant.staff.notification;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffDeviceSessions;

import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/** Isolates native push delivery from browser alerts and the kitchen station alarm. */
@Service
@RequiredArgsConstructor
public class NativeStaffPush {
    private final StaffDeviceSessions sessions;
    private final StaffOrderAlerts alerts;
    private final NativePushTransport transport;
    private final JdbcTemplate jdbc;
    private static final int WORKERS_PER_PROVIDER = 3;
    private final Semaphore androidSlots = new Semaphore(WORKERS_PER_PROVIDER);
    private final Semaphore iosSlots = new Semaphore(WORKERS_PER_PROVIDER);
    private final ExecutorService sender =
            Executors.newFixedThreadPool(
                    2 * WORKERS_PER_PROVIDER,
                    runnable -> {
                        Thread thread = new Thread(runnable, "native-staff-push");
                        thread.setDaemon(true);
                        return thread;
                    });

    /** Provider registration and latest test status without token material. */
    public record Health(boolean registered, boolean configured, String testState) {}

    /** Internal delivery with its bounded retry number. */
    private record Delivery(
            UUID id,
            UUID session,
            String platform,
            String token,
            String kind,
            int attempts,
            long expiresAt) {}

    private static final String LIVE =
            """
s.revoked_at IS NULL AND s.expires_at>clock_timestamp()
AND ((w.revoked_at IS NULL AND w.expires_at>clock_timestamp() AND u.updated_at=w.staff_updated_at)
 OR (s.parent_session_hash IS NULL AND u.updated_at=s.otp_staff_updated_at
    AND EXISTS (SELECT 1 FROM workforce_otp_members m WHERE m.id=s.otp_registration_id
        AND m.active AND m.staff_id=s.staff_id AND m.branch_id=s.branch_id)))
AND u.active AND u.role_id=s.role_id AND b.active
AND (r.name='OWNER_ADMIN' OR EXISTS (SELECT 1 FROM staff_branch_access x
    WHERE x.staff_user_id=u.id AND x.branch_id=s.branch_id))
AND EXISTS (SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
    WHERE rp.role_id=u.role_id AND p.name='ORDER_VIEW')
""";
    private static final String ACTIVE_EVENT =
            """
o.branch_id=s.branch_id AND ((o.order_status='CONFIRMED' AND ((e.kind='NEW_ORDER' AND (a.order_id IS NULL OR a.state='PENDING')) OR (a.state='PENDING' AND LEAST(a.deadline,a.next_action_at)>clock_timestamp() AND ((a.stage=0 AND e.kind='ACCEPTANCE_DUE') OR (a.stage=1 AND e.kind='ACCEPTANCE_BACKUP') OR (a.stage=2 AND e.kind='ACCEPTANCE_MANAGER')))))
OR (e.kind='ACCEPTANCE_TIMEOUT' AND a.state='TIMED_OUT'))
""";

    /** Registers a native provider token to the current staff device only. */
    @Transactional
    public void register(String bearer, String platform, String token) {
        final long started =
                MethodTiming.start(NativeStaffPush.class, "register(String,String,String)");
        try {
            var device = sessions.verify(bearer);
            if (!("ANDROID".equals(platform)
                            && token != null
                            && token.matches("[A-Za-z0-9_:-]{20,1024}"))
                    && !("IOS".equals(platform)
                            && token != null
                            && token.matches("[a-f0-9]{32,256}"))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            // Serialize rotations for this session; a provider token cannot fan out to old
            // accounts.
            jdbc.queryForObject(
                    "SELECT id FROM staff_device_sessions WHERE id=? FOR UPDATE",
                    UUID.class,
                    device.id());
            sessions.verify(bearer);
            // A single transaction lock also serializes enrollment across different sessions
            // for the same provider token.
            jdbc.query(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                    rs -> {},
                    platform + ":" + token);
            jdbc.update(
                    "DELETE FROM staff_native_push_devices WHERE platform=? AND token=? AND"
                            + " session_id<>?",
                    platform,
                    token,
                    device.id());
            jdbc.update(
                    """
INSERT INTO staff_native_push_devices(session_id,platform,token) VALUES (?,?,?)
ON CONFLICT(session_id) DO UPDATE SET platform=excluded.platform,token=excluded.token,
registered_at=CASE WHEN staff_native_push_devices.token=excluded.token AND staff_native_push_devices.platform=excluded.platform
THEN staff_native_push_devices.registered_at ELSE clock_timestamp() END
""",
                    device.id(),
                    platform,
                    token);
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "register(String,String,String)");
        }
    }

    /** Revokes native push for the currently authenticated device. */
    @Transactional
    public void remove(String bearer) {
        final long started = MethodTiming.start(NativeStaffPush.class, "remove(String)");
        try {
            jdbc.update(
                    "DELETE FROM staff_native_push_devices WHERE session_id=?",
                    sessions.verify(bearer).id());
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "remove(String)");
        }
    }

    /** Reads registration and the outcome of the most recent test. */
    @Transactional(readOnly = true)
    public Health health(String bearer) {
        final long started = MethodTiming.start(NativeStaffPush.class, "health(String)");
        try {
            var id = sessions.verify(bearer).id();
            return jdbc
                    .query(
                            """
SELECT d.platform,(SELECT state FROM staff_native_push_outbox n
    WHERE n.session_id=d.session_id AND n.kind='TEST' ORDER BY n.created_at DESC LIMIT 1)
FROM staff_native_push_devices d WHERE d.session_id=?
""",
                            (rs, row) ->
                                    new Health(
                                            true,
                                            alerts.enabled()
                                                    && transport.configured(rs.getString(1)),
                                            rs.getString(2)),
                            id)
                    .stream()
                    .findFirst()
                    .orElse(new Health(false, false, null));
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "health(String)");
        }
    }

    /** Queues a test notification for this device with a per-device cooldown. */
    @Transactional
    public void test(String bearer) {
        final long started = MethodTiming.start(NativeStaffPush.class, "test(String)");
        try {
            var id = sessions.verify(bearer).id();
            var platform =
                    jdbc.queryForList(
                            """
SELECT platform FROM staff_native_push_devices WHERE session_id=? FOR UPDATE
""",
                            String.class,
                            id);
            if (!alerts.enabled()
                    || platform.isEmpty()
                    || !transport.configured(platform.getFirst()))
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            if (jdbc.update(
                            """
INSERT INTO staff_native_push_outbox(session_id,kind)
SELECT ?,'TEST' WHERE NOT EXISTS (SELECT 1 FROM staff_native_push_outbox
    WHERE session_id=? AND kind='TEST' AND created_at>clock_timestamp()-interval '30 seconds')
""",
                            id,
                            id)
                    == 0) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "test(String)");
        }
    }

    /**
     * Hands delivery to a dedicated worker so provider latency cannot delay acceptance deadlines.
     */
    @Scheduled(fixedDelayString = "${gokul.staff-native-push.interval-ms:4000}")
    public void schedule() {
        final long started = MethodTiming.start(NativeStaffPush.class, "schedule()");
        try {
            if (!sessions.available()
                    || !alerts.enabled()
                    || (!transport.configured("ANDROID") && !transport.configured("IOS"))) return;
            if (transport.configured("ANDROID")) scheduleProvider("ANDROID", androidSlots);
            if (transport.configured("IOS")) scheduleProvider("IOS", iosSlots);
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "schedule()");
        }
    }

    /**
     * Replenishes only this provider's idle capacity; a stalled provider cannot occupy the other
     * lane.
     */
    private void scheduleProvider(String platform, Semaphore slots) {
        final long started =
                MethodTiming.start(NativeStaffPush.class, "scheduleProvider(String,Semaphore)");
        try {
            int free = slots.availablePermits();
            for (int i = 0; i < free && slots.tryAcquire(); i++) {
                try {
                    sender.execute(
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
                    started, NativeStaffPush.class, "scheduleProvider(String,Semaphore)");
        }
    }

    /** Stops provider delivery on application shutdown. */
    @PreDestroy
    public void close() {
        final long started = MethodTiming.start(NativeStaffPush.class, "close()");
        try {
            sender.shutdownNow();
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "close()");
        }
    }

    /** Stages eligible events and leases bounded deliveries without holding a lock during I/O. */
    public void dispatch() {
        final long started = MethodTiming.start(NativeStaffPush.class, "dispatch()");
        try {
            dispatch(null);
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "dispatch()");
        }
    }

    /** Stages and delivers only for the selected provider, or both for a synchronous dispatch. */
    void dispatch(String platform) {
        final long started = MethodTiming.start(NativeStaffPush.class, "dispatch(String)");
        try {
            boolean android =
                    (platform == null || "ANDROID".equals(platform))
                            && transport.configured("ANDROID");
            boolean ios =
                    (platform == null || "IOS".equals(platform)) && transport.configured("IOS");
            if (!sessions.available() || !alerts.enabled() || (!android && !ios)) return;
            jdbc.update(
                    "DELETE FROM staff_native_push_devices d USING staff_device_sessions s WHERE"
                            + " s.id=d.session_id AND (s.revoked_at IS NOT NULL OR"
                            + " s.expires_at<clock_timestamp()-interval '1 day')");
            jdbc.update(
                    "DELETE FROM staff_native_push_outbox WHERE"
                            + " created_at<clock_timestamp()-interval '1 day'");
            jdbc.update(
                    """
INSERT INTO staff_native_push_outbox(session_id,event_id,kind)
SELECT d.session_id,e.id,e.kind FROM staff_order_alerts e
JOIN staff_device_sessions s ON s.branch_id=e.branch_id
JOIN staff_native_push_devices d ON d.session_id=s.id
LEFT JOIN staff_sessions w ON w.token_hash=s.parent_session_hash
JOIN staff_users u ON u.id=s.staff_id JOIN roles r ON r.id=u.role_id
JOIN branches b ON b.id=s.branch_id JOIN orders o ON o.id=e.order_id
LEFT JOIN paid_order_acceptance a ON a.order_id=e.order_id
WHERE e.environment=? AND ((d.platform='ANDROID' AND ?) OR (d.platform='IOS' AND ?)) AND ((e.created_at>=d.registered_at AND e.created_at>clock_timestamp()-interval '2 minutes')
    OR (a.state='PENDING' AND LEAST(a.deadline,a.next_action_at)>clock_timestamp() AND
       ((e.kind='ACCEPTANCE_DUE' AND a.stage=0) OR (e.kind='ACCEPTANCE_BACKUP' AND a.stage=1)
       OR (e.kind='ACCEPTANCE_MANAGER' AND a.stage=2))))
    AND e.kind IN ('NEW_ORDER','ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER','ACCEPTANCE_TIMEOUT')
    AND
"""
                            + LIVE
                            + " AND "
                            + StaffOrderAlerts.ELIGIBLE
                            + " AND "
                            + ACTIVE_EVENT
                            + """
AND NOT EXISTS (SELECT 1 FROM staff_native_push_outbox n WHERE n.event_id=e.id AND n.session_id=s.id)
ORDER BY (e.kind<>'NEW_ORDER') DESC,e.id LIMIT 100
ON CONFLICT(session_id,event_id) DO NOTHING
""",
                    alerts.scope(),
                    android,
                    ios);
            jdbc.update(
                    """
UPDATE staff_native_push_outbox SET state='FAILED'
WHERE state='QUEUED' AND ((created_at<clock_timestamp()-interval '2 minutes'
    AND kind NOT IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER'))
    OR (failures>=3 AND next_at<=clock_timestamp() AND kind NOT IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER')))
""");
            for (int slot = 0; slot < 6; slot++) {
                var deliveries =
                        jdbc.query(
                                """
WITH due AS (
    SELECT n.id,d.platform,d.token,
      extract(epoch FROM CASE WHEN n.kind IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER')
        THEN LEAST(a.deadline,a.next_action_at,clock_timestamp()+interval '30 seconds')
        ELSE clock_timestamp()+interval '90 seconds' END)::bigint AS expires_at
    FROM staff_native_push_outbox n
    JOIN staff_native_push_devices d ON d.session_id=n.session_id
    JOIN staff_device_sessions s ON s.id=d.session_id
    LEFT JOIN staff_sessions w ON w.token_hash=s.parent_session_hash
    JOIN staff_users u ON u.id=s.staff_id JOIN roles r ON r.id=u.role_id
    JOIN branches b ON b.id=s.branch_id
    LEFT JOIN staff_order_alerts e ON e.id=n.event_id
    LEFT JOIN orders o ON o.id=e.order_id
    LEFT JOIN paid_order_acceptance a ON a.order_id=o.id
    WHERE (n.state='QUEUED' OR (n.state='SENT'
      AND n.kind IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER')))
      AND ((d.platform='ANDROID' AND ?) OR (d.platform='IOS' AND ?))
      AND n.next_at<=clock_timestamp() AND (n.failures<3 OR n.kind IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER')) AND
"""
                                        + LIVE
                                        + " AND (n.kind='TEST' OR ("
                                        + StaffOrderAlerts.ELIGIBLE
                                        + " AND "
                                        + ACTIVE_EVENT
                                        + """
    ))
    ORDER BY (n.kind IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER')) DESC,
      CASE WHEN n.kind IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER') THEN a.next_action_at END NULLS LAST,n.next_at
    LIMIT 1 FOR UPDATE OF n SKIP LOCKED
)
UPDATE staff_native_push_outbox n SET attempts=attempts+1,state='QUEUED',
    next_at=clock_timestamp()+interval '35 seconds'
FROM due WHERE due.id=n.id RETURNING n.id,n.session_id,due.platform,due.token,n.kind,n.attempts,due.expires_at
""",
                                (rs, row) ->
                                        new Delivery(
                                                rs.getObject(1, UUID.class),
                                                rs.getObject(2, UUID.class),
                                                rs.getString(3),
                                                rs.getString(4),
                                                rs.getString(5),
                                                rs.getInt(6),
                                                rs.getLong(7)),
                                android,
                                ios);
                if (deliveries.isEmpty()) break;
                var d = deliveries.getFirst();
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS (SELECT 1 FROM staff_native_push_devices d
JOIN staff_device_sessions s ON s.id=d.session_id
LEFT JOIN staff_sessions w ON w.token_hash=s.parent_session_hash
JOIN staff_users u ON u.id=s.staff_id JOIN roles r ON r.id=u.role_id
JOIN branches b ON b.id=s.branch_id
JOIN staff_native_push_outbox n ON n.session_id=s.id
LEFT JOIN staff_order_alerts e ON e.id=n.event_id
LEFT JOIN orders o ON o.id=e.order_id
LEFT JOIN paid_order_acceptance a ON a.order_id=o.id
WHERE d.session_id=? AND d.token=? AND d.platform=? AND n.id=? AND n.attempts=? AND n.state='QUEUED' AND n.next_at>clock_timestamp() AND
"""
                                        + LIVE
                                        + " AND (n.kind='TEST' OR ("
                                        + StaffOrderAlerts.ELIGIBLE
                                        + " AND "
                                        + ACTIVE_EVENT
                                        + ")))",
                                Boolean.class,
                                d.session(),
                                d.token(),
                                d.platform(),
                                d.id(),
                                d.attempts()))) {
                    jdbc.update(
                            "UPDATE staff_native_push_outbox SET next_at=clock_timestamp()+interval"
                                    + " '2 seconds' WHERE id=? AND attempts=? AND state='QUEUED'",
                            d.id(),
                            d.attempts());
                    continue;
                }
                var result =
                        transport.send(
                                d.platform(),
                                d.token(),
                                d.id().toString(),
                                d.kind(),
                                d.expiresAt());
                if (result == NativePushTransport.Result.INVALID) {
                    jdbc.update(
                            "DELETE FROM staff_native_push_devices p WHERE session_id=? AND token=?"
                                + " AND platform=? AND EXISTS (SELECT 1 FROM"
                                + " staff_native_push_outbox n WHERE n.id=? AND n.attempts=? AND"
                                + " n.session_id=p.session_id)",
                            d.session(),
                            d.token(),
                            d.platform(),
                            d.id(),
                            d.attempts());
                } else if (result == NativePushTransport.Result.SENT) {
                    jdbc.update(
                            "UPDATE staff_native_push_outbox SET state='SENT',failures=0,"
                                    + " next_at=clock_timestamp()+interval '25 seconds' WHERE id=?"
                                    + " AND attempts=?",
                            d.id(),
                            d.attempts());
                } else {
                    jdbc.update(
                            "UPDATE staff_native_push_outbox SET failures=failures+1,"
                                + " next_at=clock_timestamp()+interval '5 seconds' WHERE id=? AND"
                                + " attempts=? AND state='QUEUED'",
                            d.id(),
                            d.attempts());
                }
            }
        } finally {
            MethodTiming.finish(started, NativeStaffPush.class, "dispatch(String)");
        }
    }
}
