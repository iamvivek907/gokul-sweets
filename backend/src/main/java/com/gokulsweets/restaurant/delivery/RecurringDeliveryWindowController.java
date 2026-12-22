package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/branches/{branchId}/delivery-zones/{zoneId}/recurring-windows")
@PreAuthorize("hasAuthority('BRANCH_MANAGE')")
public class RecurringDeliveryWindowController {
    private final RecurringDeliveryWindows recurring;
    private final StaffAuthorizationService authorization;

    @GetMapping
    public List<RecurringDeliveryWindows.Template> list(
            @PathVariable long branchId, @PathVariable long zoneId) {
        authorization.requireBranchAccess(branchId);
        return recurring.list(branchId, zoneId);
    }

    @PutMapping
    public RecurringDeliveryWindows.Template save(
            @PathVariable long branchId,
            @PathVariable long zoneId,
            @Valid @RequestBody RecurringDeliveryWindows.Configuration input) {
        authorization.requireBranchAccess(branchId);
        var template = recurring.save(branchId, zoneId, input);
        recurring.materialize(template.id());
        return template;
    }
}
