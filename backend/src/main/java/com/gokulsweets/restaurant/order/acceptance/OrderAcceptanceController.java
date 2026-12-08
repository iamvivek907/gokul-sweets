package com.gokulsweets.restaurant.order.acceptance;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Serves branch-scoped acceptance through the existing staff session and CSRF filters. */
@RestController
@RequestMapping("/api/admin/order-acceptance")
@RequiredArgsConstructor
public class OrderAcceptanceController {

    private final OrderAcceptance acceptance;

    /**
     * Reads the urgent desk without mutating acceptance.
     *
     * @param branchId branch visible to the authenticated staff member
     * @return branch acceptance records
     */
    @GetMapping
    public List<OrderAcceptance.Decision> queue(@RequestParam long branchId) {
        final long started = MethodTiming.start(OrderAcceptanceController.class, "queue(long)");
        try {
            return acceptance.queue(branchId);
        } finally {
            MethodTiming.finish(started, OrderAcceptanceController.class, "queue(long)");
        }
    }

    /**
     * Reads branch acceptance configuration and eligible roster choices.
     *
     * @param branchId branch administered by the current staff member
     * @return branch policy and checkout pause
     */
    @GetMapping("/branches/{branchId}")
    public OrderAcceptance.Settings settings(@PathVariable long branchId) {
        final long started = MethodTiming.start(OrderAcceptanceController.class, "settings(long)");
        try {
            return acceptance.settings(branchId);
        } finally {
            MethodTiming.finish(started, OrderAcceptanceController.class, "settings(long)");
        }
    }

    /**
     * Writes the roster for future paid orders.
     *
     * @param branchId managed branch
     * @param policy future order enrollment policy
     */
    @PutMapping("/branches/{branchId}")
    public void configure(@PathVariable long branchId, @RequestBody OrderAcceptance.Policy policy) {
        final long started =
                MethodTiming.start(
                        OrderAcceptanceController.class, "configure(long,OrderAcceptance.Policy)");
        try {
            acceptance.configure(branchId, policy);
        } finally {
            MethodTiming.finish(
                    started,
                    OrderAcceptanceController.class,
                    "configure(long,OrderAcceptance.Policy)");
        }
    }

    /**
     * Explicitly resumes the checkout pause reviewed by the assigned staff member.
     *
     * @param branchId branch administered by the current staff member
     * @param pauseToken current pause token from branch settings
     */
    @PostMapping("/branches/{branchId}/resume")
    public void resume(@PathVariable long branchId, @RequestParam UUID pauseToken) {
        final long started =
                MethodTiming.start(OrderAcceptanceController.class, "resume(long,UUID)");
        try {
            acceptance.resume(branchId, pauseToken);
        } finally {
            MethodTiming.finish(started, OrderAcceptanceController.class, "resume(long,UUID)");
        }
    }

    /**
     * Returns the authoritative branch decision after one idempotent command.
     *
     * @param number order reference
     * @param requestKey command key carried across retries
     * @param command decision body
     * @return persisted decision for the order
     */
    @PostMapping("/{number}/decision")
    public OrderAcceptance.Decision decide(
            @PathVariable String number,
            @RequestHeader("Idempotency-Key") UUID requestKey,
            @RequestBody OrderAcceptance.Command command) {
        final long started =
                MethodTiming.start(
                        OrderAcceptanceController.class,
                        "decide(String,UUID,OrderAcceptance.Command)");
        try {
            return acceptance.decide(number, requestKey, command);
        } finally {
            MethodTiming.finish(
                    started,
                    OrderAcceptanceController.class,
                    "decide(String,UUID,OrderAcceptance.Command)");
        }
    }
}
