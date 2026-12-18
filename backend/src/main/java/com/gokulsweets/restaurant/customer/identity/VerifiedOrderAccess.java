package com.gokulsweets.restaurant.customer.identity;

import com.gokulsweets.restaurant.common.security.WebCorsProperties;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.consent.ConsentEnvironment;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Arrays;

/** Optional compatibility boundary for legacy order-number endpoints. */
@Service
@RequiredArgsConstructor
public class VerifiedOrderAccess {

    private final EnhancementProperties features;

    private final Environment settings;

    private final WebCorsProperties cors;

    private final IdentityClientConnection connection;

    private final VerifiedCustomerSessionStore sessions;

    private final VerifiedOrderOwnership ownership;

    private final JdbcTemplate jdbc;

    /**
     * Requires order.
     *
     * @param orderNumber the order number
     * @param request the request
     */
    public void requireOrder(String orderNumber, HttpServletRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        VerifiedOrderAccess.class, "requireOrder(String,HttpServletRequest)");
        try {
            if (!mayRead(orderNumber, request))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    VerifiedOrderAccess.class,
                    "requireOrder(String,HttpServletRequest)");
        }
    }

    /**
     * Requires payment.
     *
     * @param paymentId the payment id
     * @param request the request
     */
    public void requirePayment(Long paymentId, HttpServletRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        VerifiedOrderAccess.class, "requirePayment(Long,HttpServletRequest)");
        try {
            if (!active()) return;
            var orderNumber =
                    jdbc.query(
                            """
SELECT o.order_number FROM payments p JOIN orders o ON o.id = p.order_id
WHERE p.id = ?
""",
                            rs -> rs.next() ? rs.getString(1) : null,
                            paymentId);
            if (orderNumber == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            requireOrder(orderNumber, request);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    VerifiedOrderAccess.class,
                    "requirePayment(Long,HttpServletRequest)");
        }
    }

    /**
     * May read.
     *
     * @param orderNumber the order number
     * @param request the request
     * @return the may read result
     */
    public boolean mayRead(String orderNumber, HttpServletRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(VerifiedOrderAccess.class, "mayRead(String,HttpServletRequest)");
        try {
            if (!active()) return true;
            if (orderNumber == null || orderNumber.isBlank()) return false;
            orderNumber = orderNumber.trim().toUpperCase(java.util.Locale.ROOT);
            // An order owned in the other environment must not fall back to guest access.
            boolean verified =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS (SELECT 1 FROM verified_order_ownership own
    JOIN orders o ON o.id = own.order_id WHERE o.order_number = ?)
""",
                                    Boolean.class,
                                    orderNumber));
            if (!verified) return true;
            String configured = settings.getProperty("gokul.environment-isolation.environment", "");
            ConsentEnvironment environment;
            try {
                environment = ConsentEnvironment.valueOf(configured);
            } catch (IllegalArgumentException invalid) {
                return false;
            }
            try {
                if (!connection.resolve(request).secure()
                        || !cors.effectiveAllowedOrigins(settings)
                                .contains(request.getHeader(HttpHeaders.ORIGIN))) {
                    return false;
                }
            } catch (IllegalStateException invalidConnection) {
                return false;
            }
            String token =
                    request.getCookies() == null
                            ? null
                            : Arrays.stream(request.getCookies())
                                    .filter(
                                            cookie ->
                                                    "__Host-gokul-customer"
                                                            .equals(cookie.getName()))
                                    .map(jakarta.servlet.http.Cookie::getValue)
                                    .findFirst()
                                    .orElse(null);
            String normalizedOrderNumber = orderNumber;
            return sessions.subject(environment, token, Instant.now())
                    .map(
                            subject ->
                                    ownership.owns(
                                            environment.name(), subject, normalizedOrderNumber))
                    .orElse(false);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    VerifiedOrderAccess.class,
                    "mayRead(String,HttpServletRequest)");
        }
    }

    /**
     * Pickup secrets require an actual owner session even when legacy order reads are public.
     *
     * @param orderNumber the order number
     * @param request the request
     */
    public void requirePickupCode(String orderNumber, HttpServletRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        VerifiedOrderAccess.class, "requirePickupCode(String,HttpServletRequest)");
        try {
            requireOwner(orderNumber, request);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    VerifiedOrderAccess.class,
                    "requirePickupCode(String,HttpServletRequest)");
        }
    }

    /**
     * Financial changes never use the optional public/legacy read boundary.
     *
     * @param orderNumber the order number
     * @param request the request
     */
    public void requireOwner(String orderNumber, HttpServletRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        VerifiedOrderAccess.class, "requireOwner(String,HttpServletRequest)");
        try {
            if (orderNumber == null || orderNumber.isBlank())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            final String reference = orderNumber.trim().toUpperCase(java.util.Locale.ROOT);
            VerifiedOrderOwnership.Subject subject;
            try {
                subject = requireCustomer(request);
            } catch (ResponseStatusException denied) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            if (!ownership.owns(subject.environment(), subject.id(), reference))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    VerifiedOrderAccess.class,
                    "requireOwner(String,HttpServletRequest)");
        }
    }

    /**
     * Resolves the verified customer on an allowed secure origin. Account operations never inherit
     * legacy guest order access.
     *
     * @param request customer request carrying its host-only session cookie
     * @return the current verified subject in the configured environment
     */
    public VerifiedOrderOwnership.Subject requireCustomer(HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        VerifiedOrderAccess.class, "requireCustomer(HttpServletRequest)");
        try {
            String configured = settings.getProperty("gokul.environment-isolation.environment", "");
            ConsentEnvironment environment;
            try {
                environment = ConsentEnvironment.valueOf(configured);
                if (!connection.resolve(request).secure()
                        || !cors.effectiveAllowedOrigins(settings)
                                .contains(request.getHeader(HttpHeaders.ORIGIN)))
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            } catch (IllegalArgumentException | IllegalStateException invalidBoundary) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            String token =
                    request.getCookies() == null
                            ? null
                            : Arrays.stream(request.getCookies())
                                    .filter(c -> "__Host-gokul-customer".equals(c.getName()))
                                    .map(jakarta.servlet.http.Cookie::getValue)
                                    .findFirst()
                                    .orElse(null);
            var subject =
                    sessions.subject(environment, token, Instant.now())
                            .orElseThrow(
                                    () -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
            return new VerifiedOrderOwnership.Subject(environment.name(), subject);
        } finally {
            MethodTiming.finish(
                    started, VerifiedOrderAccess.class, "requireCustomer(HttpServletRequest)");
        }
    }

    /**
     * Returns active information for verified order access.
     *
     * @return the {@code boolean} result
     */
    private boolean active() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(VerifiedOrderAccess.class, "active()");
        try {
            // Production ownership must not depend on optional rollout or OTP-provider flags.
            if ("PROD"
                    .equalsIgnoreCase(
                            settings.getProperty("gokul.environment-isolation.environment", "DEV")))
                return true;
            return features.isCustomerOtpIdentity()
                    && settings.getProperty(
                            "gokul.identity.protect-legacy-routes", Boolean.class, false)
                    && settings.getProperty(
                            "gokul.identity.provider-abuse-controls-verified", Boolean.class, false)
                    && settings.getProperty(
                            "gokul.environment-isolation.enabled", Boolean.class, false)
                    && settings.getProperty(
                            "gokul.web.environment-cors-enabled", Boolean.class, false);
        } finally {
            MethodTiming.finish(__gokulMethodStartedNanos, VerifiedOrderAccess.class, "active()");
        }
    }
}
