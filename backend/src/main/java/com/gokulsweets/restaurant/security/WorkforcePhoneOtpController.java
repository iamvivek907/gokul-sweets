package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.customer.identity.IdentityClientConnection;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Isolated native OTP routes and owner-controlled phone registration. */
@RestController
@RequiredArgsConstructor
public class WorkforcePhoneOtpController {
    private final WorkforcePhoneOtp otp;
    private final IdentityClientConnection connections;
    // Admission is independent of membership. Unknown challenges never enter the provider pool.
    private static final int MAX_PENDING = 128;
    private static final int MAX_PER_SOURCE = 8;
    private final Map<String, Integer> pendingBySource = new HashMap<>();
    private int pendingResponses;
    private final ThreadPoolExecutor verificationWorkers =
            new ThreadPoolExecutor(
                    4,
                    4,
                    0,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(4),
                    task -> new Thread(task, "workforce-otp-verification"));
    // Receipt-only lookups never compete with slow SMS provider requests.
    private final ThreadPoolExecutor receiptWorkers =
            new ThreadPoolExecutor(
                    4,
                    4,
                    0,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(MAX_PENDING),
                    task -> new Thread(task, "workforce-otp-receipt"));
    private final ScheduledThreadPoolExecutor responseTimer =
            new ScheduledThreadPoolExecutor(1, task -> new Thread(task, "workforce-otp-response"));

    {
        responseTimer.setRemoveOnCancelPolicy(true);
    }

    // Two provider calls have five-second timeouts each; all unsuccessful verifications
    // use the same public deadline, including invalid challenges and provider-pool rejection.
    private static final long FAILURE_NANOS = java.time.Duration.ofSeconds(11).toNanos();

    /** Stops the bounded provider pool and timer on application shutdown. */
    @PreDestroy
    void closeVerification() {
        final long started =
                MethodTiming.start(WorkforcePhoneOtpController.class, "closeVerification()");
        try {
            verificationWorkers.shutdownNow();
            receiptWorkers.shutdownNow();
            responseTimer.shutdownNow();
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "closeVerification()");
        }
    }

    /** Bounds pending responses globally and per source before any membership-dependent work. */
    private synchronized boolean admit(String source) {
        final long started = MethodTiming.start(WorkforcePhoneOtpController.class, "admit(String)");
        try {
            int current = pendingBySource.getOrDefault(source, 0);
            if (pendingResponses >= MAX_PENDING || current >= MAX_PER_SOURCE) return false;
            pendingResponses++;
            pendingBySource.put(source, current + 1);
            return true;
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "admit(String)");
        }
    }

    /** Returns the admission exactly once and removes unused source counters. */
    private synchronized void release(String source) {
        final long started =
                MethodTiming.start(WorkforcePhoneOtpController.class, "release(String)");
        try {
            int current = pendingBySource.getOrDefault(source, 0);
            if (current == 0) return;
            pendingResponses--;
            if (current == 1) pendingBySource.remove(source);
            else pendingBySource.put(source, current - 1);
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "release(String)");
        }
    }

    /** Phone supplied only to request an SMS; provider verifies the identity. */
    public record Start(String phone) {}

    /** One short-lived challenge and the user's numeric OTP. */
    public record Verify(UUID challenge, String otp, UUID recoveryKey, Boolean recoveryOnly) {
        public Verify {
            // Jackson 3 rejects missing primitive fields. Only explicit true selects recovery.
            recoveryOnly = Boolean.TRUE.equals(recoveryOnly);
        }

        public Verify(UUID challenge, String otp) {
            this(challenge, otp, null, false);
        }

        public Verify(UUID challenge, String otp, UUID recoveryKey) {
            this(challenge, otp, recoveryKey, false);
        }
    }

    /** Empty phone removes the registration and revokes its credentials. */
    public record Register(String phone, Long expectedRevision) {}

    /** Sends a bounded SMS challenge for a registered role. */
    @PostMapping("/api/mobile/v1/{role:staff|rider}/otp/start")
    public ResponseEntity<WorkforcePhoneOtp.Challenge> start(
            @PathVariable String role, @RequestBody Start input, HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class,
                        "start(String,Start,HttpServletRequest)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(otp.start(role, input.phone(), secureSource(request)));
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "start(String,Start,HttpServletRequest)");
        }
    }

    /** Issues a scoped session asynchronously; failures never park servlet or provider workers. */
    @PostMapping("/api/mobile/v1/{role:staff|rider}/otp/verify")
    public DeferredResult<ResponseEntity<ApprovedDeviceLogin.Session>> verify(
            @PathVariable String role, @RequestBody Verify input, HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class,
                        "verify(String,Verify,HttpServletRequest)");
        try {
            String source = secureSource(request);
            // Admission happens before database work, so one source cannot flood the
            // shared connection pool while its previous responses are still outstanding.
            if (!admit(source)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            long deadline = System.nanoTime() + FAILURE_NANOS;
            var result = new DeferredResult<ResponseEntity<ApprovedDeviceLogin.Session>>(15_000L);
            var released = new AtomicBoolean();
            // 0 = open, 1 = finalizing, 2 = closed, 3 = final receipt lookup.
            var phase = new AtomicInteger();
            Runnable release =
                    () -> {
                        if (released.compareAndSet(false, true)) release(source);
                    };
            try {
                otp.limitVerification(role, source);
                if (input == null
                        || input.challenge() == null
                        || (input.recoveryOnly()
                                ? input.recoveryKey() == null || input.otp() != null
                                : input.otp() == null || !input.otp().matches("[0-9]{4,8}"))
                        || (input.recoveryKey() != null
                                && (input.recoveryKey().version() != 4
                                        || input.recoveryKey().variant() != 2)))
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                var timer =
                        responseTimer.schedule(
                                () -> {
                                    if (input.recoveryKey() != null) {
                                        if (!phase.compareAndSet(0, 3)) return;
                                        try {
                                            receiptWorkers.execute(
                                                    () ->
                                                            finishLateRecovery(
                                                                    role, input, result, phase,
                                                                    release, deadline));
                                        } catch (RejectedExecutionException busy) {
                                            // Capacity failure is independent of membership.
                                            result.setErrorResult(
                                                    new ResponseStatusException(
                                                            HttpStatus.SERVICE_UNAVAILABLE));
                                            release.run();
                                        }
                                        return;
                                    }
                                    if (!phase.compareAndSet(0, 2)) return;
                                    try {
                                        result.setErrorResult(
                                                new ResponseStatusException(
                                                        HttpStatus.UNAUTHORIZED));
                                    } finally {
                                        release.run();
                                    }
                                },
                                Math.max(0, deadline - System.nanoTime()),
                                TimeUnit.NANOSECONDS);
                result.onCompletion(
                        () -> {
                            phase.compareAndSet(0, 2);
                            phase.compareAndSet(3, 2);
                            timer.cancel(false);
                            release.run();
                        });
                result.onTimeout(
                        () -> {
                            phase.compareAndSet(0, 2);
                            boolean receiptTimedOut = phase.compareAndSet(3, 2);
                            result.setErrorResult(
                                    new ResponseStatusException(
                                            phase.get() == 1 || receiptTimedOut
                                                    ? HttpStatus.SERVICE_UNAVAILABLE
                                                    : HttpStatus.UNAUTHORIZED));
                            timer.cancel(false);
                            release.run();
                        });
                try {
                    // This inexpensive database check does not consume an attempt. The worker
                    // rechecks eligibility atomically before any provider request.
                    if (input.recoveryOnly()
                            ? otp.receiptCandidate(role, input.challenge(), input.recoveryKey())
                            : otp.verificationCandidate(
                                    role, input.challenge(), input.recoveryKey())) {
                        (input.recoveryOnly() ? receiptWorkers : verificationWorkers)
                                .execute(
                                        () -> {
                                            var ownsCommit = new AtomicBoolean();
                                            try {
                                                if (result.isSetOrExpired()
                                                        || System.nanoTime() >= deadline) return;
                                                java.util.function.BooleanSupplier active =
                                                        () ->
                                                                phase.get() == 0
                                                                        && !result.isSetOrExpired()
                                                                        && System.nanoTime()
                                                                                < deadline;
                                                java.util.function.BooleanSupplier beginCommit =
                                                        () -> {
                                                            if (result.isSetOrExpired()
                                                                    || System.nanoTime() >= deadline
                                                                    || !phase.compareAndSet(0, 1))
                                                                return false;
                                                            ownsCommit.set(true);
                                                            return true;
                                                        };
                                                var session =
                                                        input.recoveryOnly()
                                                                ? otp.recoverWithin(
                                                                        role,
                                                                        input.challenge(),
                                                                        input.recoveryKey(),
                                                                        active,
                                                                        beginCommit)
                                                                : otp.verifyWithin(
                                                                        role,
                                                                        input.challenge(),
                                                                        input.otp(),
                                                                        input.recoveryKey(),
                                                                        active,
                                                                        beginCommit);
                                                if (result.setResult(
                                                        ResponseEntity.ok()
                                                                .cacheControl(
                                                                        CacheControl.noStore())
                                                                .body(session))) {
                                                    timer.cancel(false);
                                                    release.run();
                                                }
                                            } catch (ResponseStatusException failure) {
                                                // An ambiguous commit must not be reported as
                                                // invalid OTP.
                                                if (ownsCommit.get()) {
                                                    result.setErrorResult(
                                                            new ResponseStatusException(
                                                                    HttpStatus
                                                                            .SERVICE_UNAVAILABLE));
                                                    timer.cancel(false);
                                                    release.run();
                                                }
                                            } catch (RuntimeException unavailable) {
                                                org.slf4j.LoggerFactory.getLogger(
                                                                WorkforcePhoneOtpController.class)
                                                        .warn(
                                                                "Workforce OTP verification"
                                                                        + " unavailable");
                                                if (ownsCommit.get()) {
                                                    result.setErrorResult(
                                                            new ResponseStatusException(
                                                                    HttpStatus
                                                                            .SERVICE_UNAVAILABLE));
                                                    timer.cancel(false);
                                                    release.run();
                                                }
                                            }
                                        });
                    }
                } catch (RejectedExecutionException busy) {
                    // No provider attempt was consumed. The public result is the same as an
                    // unknown challenge, so saturation cannot expose registration status.
                } catch (RuntimeException unavailable) {
                    // A transient candidate lookup failure is also indistinguishable.
                    org.slf4j.LoggerFactory.getLogger(WorkforcePhoneOtpController.class)
                            .warn("Workforce OTP candidate lookup unavailable");
                }
                return result;
            } catch (RejectedExecutionException stopped) {
                release.run();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            } catch (RuntimeException failure) {
                release.run();
                throw failure;
            }
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "verify(String,Verify,HttpServletRequest)");
        }
    }

    /** Late receipt work runs off the timer and provider pools, without holding a database lock. */
    private void finishLateRecovery(
            String role,
            Verify input,
            DeferredResult<ResponseEntity<ApprovedDeviceLogin.Session>> result,
            AtomicInteger phase,
            Runnable release,
            long deadline) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class,
                        "finishLateRecovery(String,Verify,DeferredResult<ResponseEntity<ApprovedDeviceLogin.Session>>,AtomicInteger,Runnable,long)");
        try {
            long finalDeadline = deadline + TimeUnit.SECONDS.toNanos(3);
            java.util.function.BooleanSupplier active =
                    () ->
                            phase.get() == 3
                                    && !result.isSetOrExpired()
                                    && System.nanoTime() < finalDeadline;
            java.util.function.BooleanSupplier finish =
                    () -> active.getAsBoolean() && phase.compareAndSet(3, 1);
            HttpStatus failure = HttpStatus.UNAUTHORIZED;
            try {
                if (!active.getAsBoolean()) return;
                // Read pending proof first, then the receipt. If the original transaction
                // commits between these reads, the new receipt is visible in the second read.
                boolean proven =
                        otp.provenReceiptPending(role, input.challenge(), input.recoveryKey());
                if (!active.getAsBoolean()) return;
                try {
                    var session =
                            otp.recoverWithin(
                                    role, input.challenge(), input.recoveryKey(), active, finish);
                    if (result.setResult(
                            ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(session)))
                        release.run();
                    return;
                } catch (ResponseStatusException unavailable) {
                    if (proven) failure = HttpStatus.SERVICE_UNAVAILABLE;
                }
            } catch (RuntimeException unavailable) {
                failure = HttpStatus.SERVICE_UNAVAILABLE;
            }
            // All unsuccessful keyed requests use the same public deadline, unless an
            // authenticated pending proof makes the outcome explicitly uncertain.
            HttpStatus response = failure;
            responseTimer.schedule(
                    () -> {
                        if (phase.compareAndSet(3, 2)) {
                            try {
                                result.setErrorResult(new ResponseStatusException(response));
                            } finally {
                                release.run();
                            }
                        }
                    },
                    Math.max(0, finalDeadline - System.nanoTime()),
                    TimeUnit.NANOSECONDS);
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "finishLateRecovery(String,Verify,DeferredResult<ResponseEntity<ApprovedDeviceLogin.Session>>,AtomicInteger,Runnable,long)");
        }
    }

    /** Requires TLS and uses only server-observed or explicitly trusted forwarding information. */
    private String secureSource(HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class, "secureSource(HttpServletRequest)");
        try {
            try {
                var connection = connections.resolve(request);
                if (!connection.secure()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                return connection.sourceAddress();
            } catch (IllegalStateException invalid) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtpController.class, "secureSource(HttpServletRequest)");
        }
    }

    /** Returns the owner-managed login phone for this account and branch. */
    @GetMapping("/api/admin/branches/{branch}/workforce-otp/{role:staff|rider}/{account}")
    public ResponseEntity<WorkforcePhoneOtp.Registration> registration(
            @PathVariable long branch, @PathVariable String role, @PathVariable long account) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class, "registration(long,String,long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(otp.registration(role, branch, account));
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtpController.class, "registration(long,String,long)");
        }
    }

    /** Registers or removes a number with explicit owner authorization. */
    @PutMapping("/api/admin/branches/{branch}/workforce-otp/{role:staff|rider}/{account}")
    public ResponseEntity<WorkforcePhoneOtp.Registration> register(
            @PathVariable long branch,
            @PathVariable String role,
            @PathVariable long account,
            @RequestBody Register input) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class, "register(long,String,long,Register)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            otp.register(
                                    role,
                                    branch,
                                    account,
                                    input.phone(),
                                    input.expectedRevision()));
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "register(long,String,long,Register)");
        }
    }
}
