package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Branch-authorized HTTP operations for recurring delivery schedules. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/branches/{branchId}/delivery-zones/{zoneId}/recurring-windows")
@PreAuthorize("hasAuthority('BRANCH_MANAGE')")
public class RecurringDeliveryWindowController {
    private final RecurringDeliveryWindows recurring;
    private final StaffAuthorizationService authorization;

    /** Returns recurring delivery schedules after checking staff branch access. */
    @GetMapping
    public List<RecurringDeliveryWindows.Template> list(
            @PathVariable long branchId, @PathVariable long zoneId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindowController.class, "list(long,long)");
        try {
            authorization.requireBranchAccess(branchId);
            return recurring.list(branchId, zoneId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    RecurringDeliveryWindowController.class,
                    "list(long,long)");
        }
    }

    /**
     * Validates staff branch access, persists the recurring schedule, and generates eligible
     * windows.
     */
    @PutMapping
    public RecurringDeliveryWindows.Template save(
            @PathVariable long branchId,
            @PathVariable long zoneId,
            @Valid @RequestBody RecurringDeliveryWindows.Configuration input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        RecurringDeliveryWindowController.class,
                        "save(long,long,RecurringDeliveryWindows.Configuration)");
        try {
            authorization.requireBranchAccess(branchId);
            var template = recurring.save(branchId, zoneId, input);
            recurring.materialize(template.id());
            return template;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    RecurringDeliveryWindowController.class,
                    "save(long,long,RecurringDeliveryWindows.Configuration)");
        }
    }

    /** Explicitly recovers archived-zone rider availability for an existing legacy schedule. */
    @PostMapping("/{templateId}/recover-legacy")
    public int recoverLegacy(
            @PathVariable long branchId, @PathVariable long zoneId, @PathVariable long templateId) {
        long started =
                MethodTiming.start(
                        RecurringDeliveryWindowController.class, "recoverLegacy(long,long,long)");
        try {
            authorization.requireBranchAccess(branchId);
            return recurring.recoverLegacy(branchId, zoneId, templateId);
        } finally {
            MethodTiming.finish(
                    started,
                    RecurringDeliveryWindowController.class,
                    "recoverLegacy(long,long,long)");
        }
    }
}
