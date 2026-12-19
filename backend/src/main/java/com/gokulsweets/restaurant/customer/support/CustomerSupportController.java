package com.gokulsweets.restaurant.customer.support;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.identity.VerifiedOrderAccess;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Verified customer and branch-scoped staff HTTP routes for the support case lifecycle. */
@RestController
@RequiredArgsConstructor
public class CustomerSupportController {
    private static final String CUSTOMER = "/api/customer/identity/support";
    private static final String STAFF = "/api/admin/support";

    private final CustomerSupportService service;
    private final VerifiedOrderAccess access;
    private final EnhancementProperties flags;

    @Value("${gokul.environment-isolation.environment:}")
    private String environment;

    /** Returns the public feature availability without reading any account information. */
    @GetMapping(CUSTOMER + "/availability")
    public Map<String, Boolean> availability() {
        long started = MethodTiming.start(CustomerSupportController.class, "availability()");
        try {
            return Map.of("enabled", enabled());
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "availability()");
        }
    }

    /** Reads the verified customer's recent cases without exposing staff notes. */
    @GetMapping(CUSTOMER)
    public ResponseEntity<List<Map<String, Object>>> customerCases(
            HttpServletRequest request, @RequestParam(defaultValue = "0") int offset) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class, "customerCases(HttpServletRequest,int)");
        try {
            requireEnabled();
            return noStore(service.customerCases(access.requireCustomer(request), offset));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "customerCases(HttpServletRequest,int)");
        }
    }

    /** Creates or recovers a case for the signed-in customer using the same request key. */
    @PostMapping(CUSTOMER)
    public ResponseEntity<Map<String, UUID>> create(
            HttpServletRequest request, @RequestBody CustomerSupportService.Create input) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class,
                        "create(HttpServletRequest,CustomerSupportService.Create)");
        try {
            requireEnabled();
            return noStore(
                    Map.of("reference", service.create(access.requireCustomer(request), input)));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "create(HttpServletRequest,CustomerSupportService.Create)");
        }
    }

    /** Returns public history only after verifying case ownership. */
    @GetMapping(CUSTOMER + "/{reference}")
    public ResponseEntity<Map<String, Object>> customerCase(
            HttpServletRequest request, @PathVariable UUID reference) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class, "customerCase(HttpServletRequest,UUID)");
        try {
            requireEnabled();
            return noStore(service.customerCase(access.requireCustomer(request), reference));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "customerCase(HttpServletRequest,UUID)");
        }
    }

    /** Confirms whether the signed-in customer's pending create attempt led to this case. */
    @GetMapping(CUSTOMER + "/{reference}/attempts/{requestKey}")
    public ResponseEntity<Map<String, Boolean>> matchesCreateAttempt(
            HttpServletRequest request,
            @PathVariable UUID reference,
            @PathVariable UUID requestKey) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class,
                        "matchesCreateAttempt(HttpServletRequest,UUID,UUID)");
        try {
            requireEnabled();
            return noStore(
                    Map.of(
                            "matched",
                            service.matchesCreateAttempt(
                                    access.requireCustomer(request), reference, requestKey)));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "matchesCreateAttempt(HttpServletRequest,UUID,UUID)");
        }
    }

    /** Applies a versioned customer reply or reopen request to the customer's own case. */
    @PostMapping(CUSTOMER + "/{reference}")
    public ResponseEntity<Map<String, Object>> customerChange(
            HttpServletRequest request,
            @PathVariable UUID reference,
            @RequestBody CustomerSupportService.Change input) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class,
                        "customerChange(HttpServletRequest,UUID,CustomerSupportService.Change)");
        try {
            requireEnabled();
            var subject = access.requireCustomer(request);
            service.customerChange(subject, reference, input);
            return noStore(service.customerCase(subject, reference));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "customerChange(HttpServletRequest,UUID,CustomerSupportService.Change)");
        }
    }

    /** Lists cases in an authorized staff branch or the owner's general triage queue. */
    @GetMapping(STAFF)
    @PreAuthorize("hasAuthority('CUSTOMER_VIEW')")
    public ResponseEntity<List<Map<String, Object>>> staffCases(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "false") boolean backupOnly,
            @RequestParam(defaultValue = "0") int offset) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class, "staffCases(Long,String,boolean,int)");
        try {
            requireEnabled();
            return noStore(service.staffCases(environment, branchId, state, backupOnly, offset));
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "staffCases(Long,String,boolean,int)");
        }
    }

    /** Counts actionable assigned cases for the signed-in staff member without exposing details. */
    @GetMapping(STAFF + "/pending")
    @PreAuthorize("hasAuthority('CUSTOMER_VIEW')")
    public ResponseEntity<Map<String, Long>> staffPending() {
        long started = MethodTiming.start(CustomerSupportController.class, "staffPending()");
        try {
            requireEnabled();
            return noStore(Map.of("count", service.staffPending(environment)));
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "staffPending()");
        }
    }

    /** Reads the case audit for staff with access to the case's stored branch. */
    @GetMapping(STAFF + "/{reference}")
    @PreAuthorize("hasAuthority('CUSTOMER_VIEW')")
    public ResponseEntity<Map<String, Object>> staffCase(@PathVariable UUID reference) {
        long started = MethodTiming.start(CustomerSupportController.class, "staffCase(UUID)");
        try {
            requireEnabled();
            return noStore(service.staffCase(environment, reference));
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "staffCase(UUID)");
        }
    }

    /** Writes the requested case action without granting payment or refund permissions. */
    @PostMapping(STAFF + "/{reference}")
    @PreAuthorize("hasAuthority('CUSTOMER_VIEW')")
    public ResponseEntity<Void> staffChange(
            @PathVariable UUID reference, @RequestBody CustomerSupportService.Change input) {
        long started =
                MethodTiming.start(
                        CustomerSupportController.class,
                        "staffChange(UUID,CustomerSupportService.Change)");
        try {
            requireEnabled();
            service.staffChange(environment, reference, input);
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(
                    started,
                    CustomerSupportController.class,
                    "staffChange(UUID,CustomerSupportService.Change)");
        }
    }

    /**
     * A concurrently opened or reopened case keeps the active slot for its order. The failed
     * transaction contributes no history or notifications to either case.
     *
     * @return a conflict so the screen can refresh the current cases
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Map<String, String>> activeCaseConflict() {
        long started = MethodTiming.start(CustomerSupportController.class, "activeCaseConflict()");
        try {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of("message", "An open case already exists for this order."));
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "activeCaseConflict()");
        }
    }

    /** The support surface depends on verified customer sessions remaining available. */
    private boolean enabled() {
        long started = MethodTiming.start(CustomerSupportController.class, "enabled()");
        try {
            return flags.isCustomerSupport()
                    && flags.isCustomerOtpIdentity()
                    && ("DEV".equals(environment) || "PROD".equals(environment));
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "enabled()");
        }
    }

    /** Fails closed while the rollout flag or verified identity prerequisite is disabled. */
    private void requireEnabled() {
        long started = MethodTiming.start(CustomerSupportController.class, "requireEnabled()");
        try {
            if (!enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "requireEnabled()");
        }
    }

    /** Returns a private response that browsers and intermediaries must not cache. */
    private <T> ResponseEntity<T> noStore(T body) {
        long started = MethodTiming.start(CustomerSupportController.class, "noStore(T)");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
        } finally {
            MethodTiming.finish(started, CustomerSupportController.class, "noStore(T)");
        }
    }
}
