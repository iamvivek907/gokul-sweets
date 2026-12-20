package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/** Rider-owned earnings and branch payroll settlement over separate authentication paths. */
@RestController
@RequiredArgsConstructor
public class RiderPayoutController {

    private static final String MOBILE = "/api/mobile/v1/rider/payouts";

    private static final String ADMIN = "/api/admin/branches/{branchId}/rider-payouts";

    private static final String TOTALS =
            """
SELECT coalesce(sum(amount) FILTER (WHERE state IN ('REQUESTED','PROCESSING')),0) AS requested,
       coalesce(sum(amount) FILTER (WHERE state='PAID'),0) AS paid
FROM rider_payout_requests WHERE rider_id=? AND branch_id=?
""";

    private static final String TRIPS =
            """
SELECT t.id::text AS id, t.updated_at, t.estimated_payout, e.amount AS confirmed, r.display_name,
       (SELECT count(*) FROM delivery_trip_stops s JOIN delivery_custody_events ev
         ON ev.trip_id=s.trip_id AND ev.state='DELIVERED' AND ev.order_id=s.order_id
         WHERE s.trip_id=t.id) AS deliveries, rescue.original_compensation AS rescue_amount
FROM delivery_trips t JOIN delivery_pilot_riders r ON r.id=t.rider_id
LEFT JOIN rider_confirmed_earnings e ON e.trip_id=t.id
LEFT JOIN delivery_trip_rescues rescue ON rescue.original_trip_id=t.id
WHERE (t.state='COMPLETED' OR (t.state='RESCUED' AND rescue.original_compensation>0))
""";

    private static final int REQUEST_PAGE_SIZE = 100;

    private static final String ADMIN_REQUESTS =
            """
SELECT p.id,p.amount,p.method,p.state,p.destination_label,p.requested_at,p.resolved_at,p.reference,
       p.processing_by=? AS mine,r.display_name,
       p.processing_at <= now() - interval '10 minutes' AS recoverable
FROM rider_payout_requests p JOIN delivery_pilot_riders r ON p.rider_id=r.id
WHERE p.branch_id=?
""";

    private final RiderDevices devices;

    private final StaffAuthorizationService authorization;

    private final JdbcTemplate jdbc;

    @Value("${gokul.rider-payouts.enabled:false}")
    private boolean enabled;

    @Value("${gokul.rider-payouts.details-password:}")
    private String password;

    /** Rider-entered UPI or bank details, used only on writes. */
    public record Destination(
            String method, String upi, String holder, String account, String ifsc) {}

    /** Idempotent payout request and the selected destination version. */
    public record Request(UUID id, BigDecimal amount, String method, UUID version) {}

    /** Manual payment action and external receipt or decline reason. */
    public record Settlement(String action, String reference, UUID attempt, String recoveryNote) {}

    /** Confirmed rupee amount for one completed trip. */
    public record Credit(BigDecimal amount) {}

    /**
     * Reads estimates, confirmed balances, masked destination and recent requests for this rider.
     */
    @GetMapping(MOBILE)
    @Transactional(readOnly = true)
    public ResponseEntity<?> dashboard(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(RiderPayoutController.class, "dashboard(String)");
        try {
            var rider = rider(bearer);
            var destination =
                    jdbc.queryForList(
                            """
SELECT method,label,version FROM rider_payout_destinations WHERE rider_id=?
""",
                            rider.riderId());
            var estimates =
                    jdbc.queryForMap(
                            """
SELECT coalesce(sum(estimated_payout) FILTER (
          WHERE updated_at >= (date_trunc('day',now() AT TIME ZONE 'Asia/Kolkata') AT TIME ZONE 'Asia/Kolkata')),0) AS today,
       coalesce(sum(estimated_payout),0) AS week,
       (SELECT count(*) FROM delivery_custody_events e JOIN orders o ON o.id=e.order_id
        WHERE e.rider_id=? AND o.branch_id=? AND e.state='DELIVERED'
        AND e.recorded_at >= (date_trunc('day',now() AT TIME ZONE 'Asia/Kolkata') AT TIME ZONE 'Asia/Kolkata')) AS today_deliveries
FROM delivery_trips WHERE rider_id=? AND branch_id=? AND state='COMPLETED'
AND updated_at >= (date_trunc('week',now() AT TIME ZONE 'Asia/Kolkata') AT TIME ZONE 'Asia/Kolkata')
""",
                            rider.riderId(),
                            rider.branchId(),
                            rider.riderId(),
                            rider.branchId());
            var trips =
                    jdbc.queryForList(
                            """
SELECT id, to_char(updated_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS"Z"') AS updated_at,
       estimated_payout,confirmed,deliveries
FROM (
"""
                                    + TRIPS
                                    + """
 AND t.rider_id=? AND t.branch_id=?
 UNION ALL
 SELECT 'manual-'||e.order_id, e.recorded_at, NULL::numeric, NULL::numeric, NULL::text, 1::bigint, NULL::numeric
 FROM delivery_custody_events e JOIN orders o ON o.id=e.order_id
 WHERE e.rider_id=? AND o.branch_id=? AND e.state='DELIVERED' AND e.trip_id IS NULL
) activity
WHERE updated_at >= (date_trunc('week',now() AT TIME ZONE 'Asia/Kolkata') AT TIME ZONE 'Asia/Kolkata')
ORDER BY activity.updated_at DESC LIMIT 100
""",
                            rider.riderId(),
                            rider.branchId(),
                            rider.riderId(),
                            rider.branchId());
            return result(
                    Map.of(
                            "balances",
                            balances(rider),
                            "destination",
                            destination.isEmpty() ? Map.of() : destination.getFirst(),
                            "onlineConfigured",
                            !password.isBlank(),
                            "trips",
                            trips,
                            "estimates",
                            estimates,
                            "requests",
                            jdbc.queryForList(
                                    """
SELECT id,amount,method,state,destination_label,
       to_char(requested_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS"Z"') AS requested_at,
       to_char(resolved_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS"Z"') AS resolved_at,reference
FROM rider_payout_requests WHERE rider_id=? AND branch_id=?
ORDER BY rider_payout_requests.requested_at DESC LIMIT 50
""",
                                    rider.riderId(),
                                    rider.branchId())));
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "dashboard(String)");
        }
    }

    /** Replaces a payout destination without changing any previously requested payment. */
    @PostMapping(MOBILE + "/destination")
    @Transactional
    public ResponseEntity<Void> save(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestBody Destination input) {
        final long started =
                MethodTiming.start(RiderPayoutController.class, "save(String,Destination)");
        try {
            var rider = lockRider(bearer);
            String plaintext;
            String label;
            if ("UPI".equals(input.method())) {
                String upi = clean(input.upi());
                require(
                        upi.matches("[a-zA-Z0-9._-]{2,128}@[a-zA-Z0-9.-]{2,64}"),
                        HttpStatus.BAD_REQUEST,
                        "Enter a valid UPI ID.");
                label = upi.substring(0, 2) + "•••" + upi.substring(upi.indexOf('@'));
                plaintext = upi;
            } else {
                String holder = clean(input.holder());
                String account = clean(input.account());
                String ifsc = clean(input.ifsc()).toUpperCase(java.util.Locale.ROOT);
                require(
                        "BANK".equals(input.method())
                                && holder.length() >= 2
                                && holder.length() <= 100
                                && holder.codePoints().noneMatch(Character::isISOControl)
                                && account.matches("[0-9]{6,24}")
                                && ifsc.matches("[A-Z]{4}0[A-Z0-9]{6}"),
                        HttpStatus.BAD_REQUEST,
                        "Enter valid bank account details.");
                label = "Account ending " + account.substring(account.length() - 4);
                plaintext = holder + "\n" + account + "\n" + ifsc;
            }
            jdbc.update(
                    """
INSERT INTO rider_payout_destinations(rider_id,version,method,label,encrypted_details) VALUES(?,?,?,?,?)
ON CONFLICT(rider_id) DO UPDATE SET version=excluded.version,method=excluded.method,
    label=excluded.label,encrypted_details=excluded.encrypted_details
""",
                    rider.riderId(),
                    UUID.randomUUID(),
                    input.method(),
                    label,
                    encrypt(plaintext));
            return empty();
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "save(String,Destination)");
        }
    }

    /**
     * The roster lock serializes requests and approved credits for a rider. Requested, processing,
     * and paid amounts consume the same confirmed balance. A retried request keeps its original
     * identifier and destination, including after the rider updates their profile.
     */
    @PostMapping(MOBILE)
    @Transactional
    public ResponseEntity<Void> request(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestBody Request input) {
        final long started =
                MethodTiming.start(RiderPayoutController.class, "request(String,Request)");
        try {
            var rider = lockRider(bearer);
            BigDecimal amount = amount(input.amount());
            require(input.id() != null, HttpStatus.BAD_REQUEST, "Request ID is required.");
            String method = clean(input.method());
            var previous =
                    jdbc.queryForList(
                            """
SELECT amount,method,destination_version FROM rider_payout_requests WHERE id=? AND rider_id=? AND branch_id=?
""",
                            input.id(),
                            rider.riderId(),
                            rider.branchId());
            if (!previous.isEmpty()) {
                var row = previous.getFirst();
                require(
                        amount.compareTo((BigDecimal) row.get("amount")) == 0
                                && method.equals(row.get("method"))
                                && java.util.Objects.equals(
                                        input.version(), row.get("destination_version")),
                        HttpStatus.CONFLICT,
                        "This request has already been used.");
                return empty();
            }
            require(
                    amount.compareTo(balances(rider).get("available")) <= 0,
                    HttpStatus.CONFLICT,
                    "This exceeds your available earnings.");
            Map<String, Object> destination = Map.of();
            if (!"CASH".equals(method)) {
                require(
                        !password.isBlank(),
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Online payouts are unavailable. Choose cash.");
                var matches =
                        jdbc.queryForList(
                                """
SELECT label, encrypted_details FROM rider_payout_destinations WHERE rider_id=? AND method=? AND version=?
""",
                                rider.riderId(),
                                method,
                                input.version());
                require(
                        !matches.isEmpty(),
                        HttpStatus.CONFLICT,
                        "Refresh to confirm your saved payout details.");
                destination = matches.getFirst();
            } else {
                require(
                        input.version() == null,
                        HttpStatus.BAD_REQUEST,
                        "Cash does not use an account.");
            }
            try {
                jdbc.update(
                        """
INSERT INTO rider_payout_requests(id,rider_id,branch_id,amount,method,destination_version,destination_label,encrypted_details)
VALUES(?,?,?,?,?,?,?,?)
""",
                        input.id(),
                        rider.riderId(),
                        rider.branchId(),
                        amount,
                        method,
                        input.version(),
                        destination.get("label"),
                        destination.get("encrypted_details"));
            } catch (DuplicateKeyException duplicate) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "This request has already been used.");
            }
            return empty();
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "request(String,Request)");
        }
    }

    /** Loads a bounded page of requests, with unresolved payouts first. */
    @GetMapping(ADMIN)
    @Transactional(readOnly = true)
    public ResponseEntity<?> queue(
            @PathVariable long branchId, @RequestParam(defaultValue = "0") int page) {
        final long started = MethodTiming.start(RiderPayoutController.class, "queue(long,int)");
        try {
            String actor = payer(branchId);
            require(page >= 0, HttpStatus.BAD_REQUEST, "Invalid page.");
            var requests =
                    jdbc.queryForList(
                            ADMIN_REQUESTS
                                    + """
 ORDER BY CASE WHEN p.state IN ('REQUESTED','PROCESSING') THEN 0 ELSE 1 END,
     CASE WHEN p.state IN ('REQUESTED','PROCESSING') THEN p.requested_at END,
     p.requested_at DESC,p.id LIMIT ? OFFSET ?
""",
                            actor,
                            branchId,
                            REQUEST_PAGE_SIZE + 1,
                            (long) page * REQUEST_PAGE_SIZE);
            boolean hasNext = requests.size() > REQUEST_PAGE_SIZE;
            return result(
                    Map.of(
                            "trips",
                            jdbc.queryForList(
                                    TRIPS
                                            + " AND t.branch_id=? AND e.trip_id IS NULL ORDER BY"
                                            + " t.updated_at LIMIT 100",
                                    branchId),
                            "requests",
                            hasNext ? requests.subList(0, REQUEST_PAGE_SIZE) : requests,
                            "hasNext",
                            hasNext));
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "queue(long,int)");
        }
    }

    /** Checks current settlement state independently of queue sorting and pagination. */
    @GetMapping(ADMIN + "/{id}")
    @Transactional(readOnly = true)
    public ResponseEntity<?> payout(@PathVariable long branchId, @PathVariable UUID id) {
        final long started = MethodTiming.start(RiderPayoutController.class, "payout(long,UUID)");
        try {
            String actor = payer(branchId);
            var rows = jdbc.queryForList(ADMIN_REQUESTS + " AND p.id=?", actor, branchId, id);
            require(!rows.isEmpty(), HttpStatus.NOT_FOUND, "Payout request unavailable.");
            return result(rows.getFirst());
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "payout(long,UUID)");
        }
    }

    /** Confirms exactly one credit for a completed trip after payroll checks its amount. */
    @PostMapping(ADMIN + "/trips/{tripId}")
    @Transactional
    public ResponseEntity<Void> credit(
            @PathVariable long branchId, @PathVariable UUID tripId, @RequestBody Credit credit) {
        final long started =
                MethodTiming.start(RiderPayoutController.class, "credit(long,UUID,Credit)");
        try {
            String actor = payer(branchId);
            BigDecimal amount = amount(credit.amount());
            var trips =
                    jdbc.queryForList(
                            """
SELECT t.rider_id,rescue.original_compensation FROM delivery_trips t
LEFT JOIN delivery_trip_rescues rescue ON rescue.original_trip_id=t.id
WHERE t.id=? AND t.branch_id=? AND
      (t.state='COMPLETED' OR (t.state='RESCUED' AND rescue.original_compensation>0))
""",
                            tripId,
                            branchId);
            require(!trips.isEmpty(), HttpStatus.NOT_FOUND, "Trip earnings unavailable.");
            var trip = trips.getFirst();
            var agreed = (BigDecimal) trip.get("original_compensation");
            require(
                    agreed == null || amount.compareTo(agreed) == 0,
                    HttpStatus.CONFLICT,
                    "Confirm the compensation already recorded for this rescue.");
            lockRoster(((Number) trip.get("rider_id")).longValue());
            jdbc.update(
                    """
INSERT INTO rider_confirmed_earnings(trip_id,amount,confirmed_by)
SELECT id,?,? FROM delivery_trips WHERE id=? AND branch_id=? AND state IN ('COMPLETED','RESCUED')
ON CONFLICT(trip_id) DO NOTHING
""",
                    amount,
                    actor,
                    tripId,
                    branchId);
            BigDecimal saved =
                    jdbc.queryForObject(
                            "SELECT amount FROM rider_confirmed_earnings WHERE trip_id=?",
                            BigDecimal.class,
                            tripId);
            require(
                    amount.compareTo(saved) == 0,
                    HttpStatus.CONFLICT,
                    "This trip already has a confirmed amount.");
            return empty();
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "credit(long,UUID,Credit)");
        }
    }

    /** Reveals the frozen destination only to the staff member responsible for this transfer. */
    @GetMapping(ADMIN + "/{id}/destination")
    @Transactional(readOnly = true)
    public ResponseEntity<?> details(
            @PathVariable long branchId,
            @PathVariable UUID id,
            @RequestHeader("X-Payout-Attempt") UUID attempt) {
        final long started =
                MethodTiming.start(RiderPayoutController.class, "details(long,UUID,UUID)");
        try {
            String actor = payer(branchId);
            var rows =
                    jdbc.queryForList(
                            """
SELECT method,encrypted_details FROM rider_payout_requests
WHERE id=? AND branch_id=? AND state='PROCESSING' AND processing_by=? AND processing_attempt=?
""",
                            id,
                            branchId,
                            actor,
                            attempt);
            require(
                    !rows.isEmpty(),
                    HttpStatus.NOT_FOUND,
                    "This payment attempt is no longer active.");
            var row = rows.getFirst();
            String ciphertext = (String) row.get("encrypted_details");
            return result(
                    Map.of(
                            "method",
                            row.get("method"),
                            "details",
                            ciphertext == null ? "" : decrypt(ciphertext)));
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "details(long,UUID,UUID)");
        }
    }

    /**
     * The first payment attempt owns settlement, even across tabs used by the same payroll user. A
     * branch supervisor can reconcile a lost attempt after checking whether funds moved.
     */
    @PostMapping(ADMIN + "/{id}")
    @Transactional
    public ResponseEntity<Void> settle(
            @PathVariable long branchId, @PathVariable UUID id, @RequestBody Settlement input) {
        final long started =
                MethodTiming.start(RiderPayoutController.class, "settle(long,UUID,Settlement)");
        try {
            String actor = payer(branchId);
            var rows =
                    jdbc.queryForList(
                            """
SELECT state,processing_by,processing_attempt,resolved_by,reference,recovery_note,
       processing_at <= now() - interval '10 minutes' AS recoverable
FROM rider_payout_requests
WHERE id=? AND branch_id=? FOR UPDATE
""",
                            id,
                            branchId);
            require(!rows.isEmpty(), HttpStatus.NOT_FOUND, "Payout request unavailable.");
            var row = rows.getFirst();
            String state = (String) row.get("state");
            boolean owner =
                    actor.equals(row.get("processing_by"))
                            && input.attempt() != null
                            && input.attempt().equals(row.get("processing_attempt"));
            String action = clean(input.action());
            if ("START".equals(action)) {
                require(
                        input.attempt() != null,
                        HttpStatus.BAD_REQUEST,
                        "Payment attempt is required.");
                if ("PROCESSING".equals(state) && owner) return empty();
                require(
                        "REQUESTED".equals(state),
                        HttpStatus.CONFLICT,
                        "This payout is already being handled.");
                jdbc.update(
                        """
UPDATE rider_payout_requests SET state='PROCESSING',processing_by=?,processing_at=now(),processing_attempt=? WHERE id=?
""",
                        actor,
                        input.attempt(),
                        id);
                return empty();
            }
            boolean recovering = action.equals("RECOVER_PAID") || action.equals("RECOVER_DECLINED");
            String note = clean(input.recoveryNote());
            if (recovering) {
                authorization.requirePermission(PermissionName.BRANCH_MANAGE);
                require(
                        note.length() >= 10
                                && note.length() <= 240
                                && note.codePoints().noneMatch(Character::isISOControl),
                        HttpStatus.BAD_REQUEST,
                        "Explain how you verified the payment outcome.");
                action = action.substring("RECOVER_".length());
            }
            String reference = clean(input.reference());
            require(
                    action.equals("PAID") || action.equals("DECLINED"),
                    HttpStatus.BAD_REQUEST,
                    "Choose a resolution.");
            require(
                    reference.length() >= 3
                            && reference.length() <= 120
                            && reference.codePoints().noneMatch(Character::isISOControl),
                    HttpStatus.BAD_REQUEST,
                    "Enter a payment reference or decline reason.");
            if (action.equals(state)
                    && actor.equals(row.get("resolved_by"))
                    && reference.equals(row.get("reference"))
                    && java.util.Objects.equals(recovering ? note : null, row.get("recovery_note")))
                return empty();
            require(
                    ("PROCESSING".equals(state)
                                    && (recovering
                                            ? Boolean.TRUE.equals(row.get("recoverable"))
                                            : owner))
                            || (!recovering
                                    && "REQUESTED".equals(state)
                                    && action.equals("DECLINED")),
                    HttpStatus.CONFLICT,
                    "Refresh to check the current payout status.");
            try {
                jdbc.update(
                        """
UPDATE rider_payout_requests SET state=?,resolved_by=?,resolved_at=now(),reference=?,recovery_note=? WHERE id=?
""",
                        action,
                        actor,
                        reference,
                        recovering ? note : null,
                        id);
            } catch (DuplicateKeyException duplicate) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "That transfer reference is already recorded.");
            }
            return empty();
        } finally {
            MethodTiming.finish(
                    started, RiderPayoutController.class, "settle(long,UUID,Settlement)");
        }
    }

    /** Returns the branch-scoped confirmed, reserved and settled totals. */
    private Map<String, BigDecimal> balances(RiderDevices.Workspace rider) {
        final long started =
                MethodTiming.start(RiderPayoutController.class, "balances(RiderDevices.Workspace)");
        try {
            var totals = jdbc.queryForMap(TOTALS, rider.riderId(), rider.branchId());
            BigDecimal confirmed =
                    jdbc.queryForObject(
                            """
SELECT coalesce(sum(e.amount),0) FROM rider_confirmed_earnings e JOIN delivery_trips t ON e.trip_id=t.id
WHERE t.rider_id=? AND t.branch_id=?
""",
                            BigDecimal.class,
                            rider.riderId(),
                            rider.branchId());
            BigDecimal requested = (BigDecimal) totals.get("requested");
            BigDecimal paid = (BigDecimal) totals.get("paid");
            return Map.of(
                    "available",
                    confirmed.subtract(requested).subtract(paid),
                    "confirmed",
                    confirmed,
                    "requested",
                    requested,
                    "paid",
                    paid);
        } finally {
            MethodTiming.finish(
                    started, RiderPayoutController.class, "balances(RiderDevices.Workspace)");
        }
    }

    /** Verifies the feature gate and the approved rider session. */
    private RiderDevices.Workspace rider(String bearer) {
        final long started = MethodTiming.start(RiderPayoutController.class, "rider(String)");
        try {
            require(enabled, HttpStatus.NOT_FOUND, "Rider payouts are unavailable.");
            return devices.workspace(bearer);
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "rider(String)");
        }
    }

    /** Re-checks the current session after taking the per-rider write lock. */
    private RiderDevices.Workspace lockRider(String bearer) {
        final long started = MethodTiming.start(RiderPayoutController.class, "lockRider(String)");
        try {
            var rider = rider(bearer);
            lockRoster(rider.riderId());
            return rider(bearer);
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "lockRider(String)");
        }
    }

    /** Locks writes affecting the same rider's withdrawable balance. */
    private void lockRoster(long riderId) {
        final long started = MethodTiming.start(RiderPayoutController.class, "lockRoster(long)");
        try {
            jdbc.queryForObject(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    riderId);
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "lockRoster(long)");
        }
    }

    /** Checks payroll management and branch access before returning an audit actor. */
    private String payer(long branchId) {
        final long started = MethodTiming.start(RiderPayoutController.class, "payer(long)");
        try {
            require(enabled, HttpStatus.NOT_FOUND, "Rider payouts are unavailable.");
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.PAYROLL_MANAGE);
            return authorization.getCurrentStaff().getId().toString();
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "payer(long)");
        }
    }

    /** Encrypts the payout destination server-side using a fresh salt. */
    private String encrypt(String plaintext) {
        final long started = MethodTiming.start(RiderPayoutController.class, "encrypt(String)");
        try {
            require(
                    !password.isBlank(),
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Online payout details are unavailable.");
            String salt = HexFormat.of().formatHex(new SecureRandom().generateSeed(16));
            return salt + ":" + Encryptors.delux(password, salt).encrypt(plaintext);
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "encrypt(String)");
        }
    }

    /** Opens the saved payout destination after the caller authorizes disclosure. */
    private String decrypt(String encrypted) {
        final long started = MethodTiming.start(RiderPayoutController.class, "decrypt(String)");
        try {
            require(
                    !password.isBlank(),
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Online payout details are unavailable.");
            String[] parts = encrypted.split(":", 2);
            return Encryptors.delux(password, parts[0]).decrypt(parts[1]);
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "decrypt(String)");
        }
    }

    /** Validates the positive rupee amount and two-decimal database limit. */
    private static BigDecimal amount(BigDecimal value) {
        final long started = MethodTiming.start(RiderPayoutController.class, "amount(BigDecimal)");
        try {
            require(
                    value != null
                            && value.signum() > 0
                            && value.scale() <= 2
                            && value.compareTo(new BigDecimal("10000000000")) < 0,
                    HttpStatus.BAD_REQUEST,
                    "Enter a valid amount in rupees.");
            return value;
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "amount(BigDecimal)");
        }
    }

    /** Normalizes optional rider or payroll text. */
    private static String clean(String value) {
        final long started = MethodTiming.start(RiderPayoutController.class, "clean(String)");
        try {
            return value == null ? "" : value.strip();
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "clean(String)");
        }
    }

    /** Rejects a failed business precondition with an HTTP status. */
    private static void require(boolean condition, HttpStatus status, String message) {
        final long started =
                MethodTiming.start(
                        RiderPayoutController.class, "require(boolean,HttpStatus,String)");
        try {
            if (!condition) throw new ResponseStatusException(status, message);
        } finally {
            MethodTiming.finish(
                    started, RiderPayoutController.class, "require(boolean,HttpStatus,String)");
        }
    }

    /** Returns fresh payout information without allowing response caching. */
    private static ResponseEntity<?> result(Object body) {
        final long started = MethodTiming.start(RiderPayoutController.class, "result(Object)");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "result(Object)");
        }
    }

    /** Acknowledges a completed payout write without returning sensitive data. */
    private static ResponseEntity<Void> empty() {
        final long started = MethodTiming.start(RiderPayoutController.class, "empty()");
        try {
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(started, RiderPayoutController.class, "empty()");
        }
    }
}
