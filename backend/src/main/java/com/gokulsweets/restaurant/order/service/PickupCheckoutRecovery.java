package com.gokulsweets.restaurant.order.service;

import com.gokulsweets.restaurant.customer.consent.ConsentEnvironment;
import com.gokulsweets.restaurant.customer.identity.VerifiedCustomerSessionStore;
import com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership;
import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

/** Account-bound pickup recovery coordinates with the original order idempotency transaction. */
@Service
@RequiredArgsConstructor
public class PickupCheckoutRecovery {
    private final JdbcTemplate jdbc;
    private final VerifiedCustomerSessionStore sessions;
    private final VerifiedOrderOwnership ownership;
    private final Environment settings;

    /** Owned order reference or positive retirement acknowledgement. */
    public record Result(String orderNumber, boolean retired, Pending pending) {}

    /**
     * Minimal pending-payment metadata; deliberately excludes contact details and item contents.
     */
    public record Pending(
            long orderId,
            String orderNumber,
            String orderStatus,
            long branchId,
            Long pickupSlotId,
            java.math.BigDecimal totalAmount,
            java.time.LocalDateTime reservationExpiresAt,
            java.time.LocalDateTime createdAt) {}

    /** Server-derived verified account identity. */
    private record Scope(String environment, UUID subject) {}

    /**
     * Claims an opaque key for a verified customer inside the same transaction as order creation.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void bind(String key, String phone, String token) {
        final long started =
                MethodTiming.start(PickupCheckoutRecovery.class, "bind(String,String,String)");
        try {
            if (key == null || !key.matches("[0-9a-fA-F-]{36}"))
                return; // legacy callers keep their original idempotency contract
            Scope scope = scope(token);
            if (scope != null) {
                try {
                    var verified = ownership.verifiedSubject(phone, token);
                    scope = new Scope(verified.environment(), verified.id());
                } catch (ResponseStatusException invalid) {
                    scope = null;
                }
            }
            if (scope != null)
                jdbc.update(
                        """
INSERT INTO pickup_checkout_recovery(attempt_key,environment,subject_id) VALUES (?,?,?)
ON CONFLICT(attempt_key) DO NOTHING
""",
                        key,
                        scope.environment(),
                        scope.subject());
            var rows =
                    jdbc.queryForList(
                            "SELECT environment,subject_id,retired FROM pickup_checkout_recovery"
                                    + " WHERE attempt_key=? FOR UPDATE",
                            key);
            if (!rows.isEmpty()) {
                var row = rows.getFirst();
                if (scope == null
                        || !scope.environment().equals(row.get("environment"))
                        || !sameAccount(scope, (UUID) row.get("subject_id")))
                    throw new ResponseStatusException(
                            HttpStatus.UNAUTHORIZED, "Verify the original checkout account.");
                if (Boolean.TRUE.equals(row.get("retired")))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "This pickup attempt was safely retired. Start a new checkout.");
            }
        } finally {
            MethodTiming.finish(
                    started, PickupCheckoutRecovery.class, "bind(String,String,String)");
        }
    }

    /**
     * Finds an owned order or retires its uncompleted key under the same database uniqueness guard.
     */
    @Transactional
    public Result recover(UUID key, String token) {
        final long started =
                MethodTiming.start(PickupCheckoutRecovery.class, "recover(UUID,String)");
        try {
            Scope scope = scope(token);
            if (scope == null)
                throw new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Verify your original checkout phone.");
            String id = key.toString();
            jdbc.update(
                    """
INSERT INTO pickup_checkout_recovery(attempt_key,environment,subject_id) VALUES (?,?,?)
ON CONFLICT(attempt_key) DO NOTHING
""",
                    id,
                    scope.environment(),
                    scope.subject());
            var row =
                    jdbc.queryForMap(
                            "SELECT environment,subject_id FROM pickup_checkout_recovery WHERE"
                                    + " attempt_key=? FOR UPDATE",
                            id);
            if (!scope.environment().equals(row.get("environment"))
                    || !sameAccount(scope, (UUID) row.get("subject_id")))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            // A legacy submission may already be in flight. Unique insertion waits for it and
            // permanently prevents another order with this key if it did not commit.
            jdbc.update(
                    """
INSERT INTO order_idempotency(idempotency_key,request_hash,created_at)
VALUES (?,repeat('0',64),CURRENT_TIMESTAMP) ON CONFLICT(idempotency_key) DO NOTHING
""",
                    id);
            var linked =
                    jdbc.queryForList(
                            "SELECT order_id FROM order_idempotency WHERE idempotency_key=? AND"
                                    + " order_id IS NOT NULL",
                            Long.class,
                            id);
            if (!linked.isEmpty()) {
                var found =
                        jdbc.query(
                                """
SELECT o.id,o.order_number,o.order_status,o.branch_id,o.pickup_slot_id,o.total_amount,o.reservation_expires_at,o.created_at
FROM orders o JOIN verified_order_ownership v ON v.order_id=o.id
WHERE o.id=? AND v.environment=? AND v.verified_subject_id=?
""",
                                (rs, index) ->
                                        new Pending(
                                                rs.getLong(1),
                                                rs.getString(2),
                                                rs.getString(3),
                                                rs.getLong(4),
                                                rs.getObject(5, Long.class),
                                                rs.getBigDecimal(6),
                                                rs.getObject(7, java.time.LocalDateTime.class),
                                                rs.getObject(8, java.time.LocalDateTime.class)),
                                linked.getFirst(),
                                scope.environment(),
                                scope.subject());
                if (found.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                var order = found.getFirst();
                return new Result(
                        order.orderNumber(),
                        false,
                        "PENDING_PAYMENT".equals(order.orderStatus()) ? order : null);
            }
            jdbc.update("UPDATE pickup_checkout_recovery SET retired=true WHERE attempt_key=?", id);
            return new Result(null, true, null);
        } finally {
            MethodTiming.finish(started, PickupCheckoutRecovery.class, "recover(UUID,String)");
        }
    }

    /** Accepts only the same account or a server-audited subject rotation. */
    private boolean sameAccount(Scope scope, UUID prior) {
        final long started =
                MethodTiming.start(PickupCheckoutRecovery.class, "sameAccount(Scope,UUID)");
        try {
            return scope.subject().equals(prior)
                    || Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM verified_customer_account_aliases WHERE environment=? AND prior_subject_id=? AND account_subject_id=?)
""",
                                    Boolean.class,
                                    scope.environment(),
                                    prior,
                                    scope.subject()));
        } finally {
            MethodTiming.finish(started, PickupCheckoutRecovery.class, "sameAccount(Scope,UUID)");
        }
    }

    /** Gets only the current verified account, never a browser-provided account identifier. */
    private Scope scope(String token) {
        final long started = MethodTiming.start(PickupCheckoutRecovery.class, "scope(String)");
        try {
            String environment =
                    settings.getProperty("gokul.environment-isolation.environment", "");
            if (!settings.getProperty("gokul.environment-isolation.enabled", Boolean.class, false)
                    || !settings.getProperty(
                            "gokul.web.environment-cors-enabled", Boolean.class, false))
                return null;
            if (!"DEV".equals(environment) && !"PROD".equals(environment)) return null;
            return sessions.subject(ConsentEnvironment.valueOf(environment), token, Instant.now())
                    .map(id -> new Scope(environment, id))
                    .orElse(null);
        } finally {
            MethodTiming.finish(started, PickupCheckoutRecovery.class, "scope(String)");
        }
    }
}
