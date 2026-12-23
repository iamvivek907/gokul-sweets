package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/** Immutable quote assumptions and current refund-adjusted contribution for finance review. */
@RestController
@RequiredArgsConstructor
public class AdminDeliveryEconomicsController {

    private final EnhancementProperties flags;

    private final JdbcTemplate jdbc;

    private final com.gokulsweets.restaurant.security.StaffAuthorizationService authorization;

    /**
     * Measures an authorized branch's delivery promises and completed rider work for an IST day.
     * Uses custody events as the evidence for elapsed time and keeps estimated payouts separate
     * from confirmed journey costs. An absent observation yields a null rate.
     *
     * @param branchId the authorized branch to report
     * @param date the business date in Asia/Kolkata
     * @return branch totals and rider measures without customer data
     */
    @GetMapping("/api/admin/delivery-economics/daily")
    @PreAuthorize("hasAuthority('REPORT_VIEW')")
    public ResponseEntity<Map<String, Object>> daily(
            @RequestParam long branchId, @RequestParam LocalDate date) {
        long started =
                MethodTiming.start(AdminDeliveryEconomicsController.class, "daily(long,LocalDate)");
        try {
            if (!flags.isDeliveryEconomics()) return ResponseEntity.notFound().build();
            authorization.requireBranchAccess(branchId);
            var branch =
                    jdbc.queryForMap(
                            """
WITH report_orders AS (
    SELECT o.id, o.order_status, s.contribution, s.journey_cost, a.actual_journey_cost,
           CASE WHEN p.state='DELIVERED' THEN partner.occurred_at
                ELSE d.recorded_at END AS recorded_at, p.state AS partner_state,
           ((w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata') AS due_at,
           COALESCE((SELECT SUM(COALESCE(refund_amount,amount)) FROM payments
                     WHERE order_id=o.id AND payment_status='REFUNDED'),0) AS refunded
    FROM orders o
    JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
    LEFT JOIN delivery_economics_snapshots s ON s.order_id=o.id
    LEFT JOIN delivery_pilot_assignments a ON a.order_id=o.id
    LEFT JOIN delivery_custody_events d ON d.order_id=o.id AND d.state='DELIVERED'
    LEFT JOIN delivery_partner_fallback p ON p.order_id=o.id
    LEFT JOIN LATERAL (
        SELECT audit.occurred_at FROM delivery_operations_audit audit
        WHERE audit.order_id=o.id AND audit.action='PARTNER_DELIVERED' ORDER BY audit.id DESC LIMIT 1
    ) partner ON p.state='DELIVERED'
    WHERE o.branch_id=? AND w.service_date=? AND o.fulfillment_type='DELIVERY'
      AND (o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY',
                              'OUT_FOR_DELIVERY','DELIVERED')
           OR (o.order_status='CANCELLED' AND EXISTS (
               SELECT 1 FROM payments paid WHERE paid.order_id=o.id
                 AND paid.payment_status IN ('PAID','REFUND_PENDING','REFUNDED','REFUND_FAILED'))))
)
SELECT count(*) FILTER (WHERE order_status<>'CANCELLED') AS "orders",
       count(contribution) AS "ordersWithCostSnapshot",
       count(contribution) FILTER (WHERE order_status='CANCELLED') AS "cancelledWithCostSnapshot",
       count(*) FILTER (WHERE order_status<>'CANCELLED'
                         AND ((order_status<>'DELIVERED' AND due_at<clock_timestamp())
                              OR recorded_at>due_at)) AS "missedPromises",
       count(*) FILTER (WHERE order_status='DELIVERED' AND recorded_at IS NULL)
           AS "deliveredWithoutTimestamp",
       count(*) FILTER (WHERE order_status='DELIVERED' AND partner_state='DELIVERED')
           AS "partnerDeliveries",
       round(avg(contribution + journey_cost - COALESCE(actual_journey_cost,journey_cost)
                 - refunded),2) AS "contributionPerOrder"
FROM report_orders
""",
                            branchId,
                            date);
            var riders =
                    jdbc.queryForList(
                            """
WITH scope AS (
    SELECT ?::bigint AS branch_id, ?::date AS business_date
), observed AS (
    SELECT r.id AS rider_id, r.display_name,
           count(*) AS jobs, t.estimated_payout, t.distance_metres,
           extract(epoch FROM (max(dropoff.recorded_at)-min(pickup.recorded_at))) AS actual_seconds,
           extract(epoch FROM (max(s.eta)-t.depart_at)) AS estimated_seconds
    FROM scope
    JOIN delivery_trips t ON t.branch_id=scope.branch_id
    JOIN delivery_pilot_riders r ON r.id=t.rider_id AND r.branch_id=t.branch_id
    JOIN delivery_trip_stops s ON s.trip_id=t.id
    JOIN delivery_custody_events pickup
      ON pickup.order_id=s.order_id AND pickup.state='DISPATCHED' AND pickup.trip_id=t.id
    JOIN delivery_custody_events dropoff
      ON dropoff.order_id=s.order_id AND dropoff.state='DELIVERED' AND dropoff.trip_id=t.id
    WHERE t.state='COMPLETED'
    GROUP BY t.id,r.id,r.display_name,scope.business_date
    HAVING (max(dropoff.recorded_at) AT TIME ZONE 'Asia/Kolkata')::date=scope.business_date
    UNION ALL
    SELECT r.id, r.display_name, 1, NULL, NULL,
           extract(epoch FROM (dropoff.recorded_at-pickup.recorded_at)), NULL
    FROM scope
    JOIN orders o ON o.branch_id=scope.branch_id AND o.order_status='DELIVERED'
    JOIN delivery_custody_events dropoff ON dropoff.order_id=o.id
         AND dropoff.state='DELIVERED' AND dropoff.trip_id IS NULL
    JOIN delivery_custody_events pickup ON pickup.order_id=o.id AND pickup.state='DISPATCHED'
         AND pickup.trip_id IS NULL AND pickup.rider_id=dropoff.rider_id
    JOIN delivery_pilot_riders r ON r.id=dropoff.rider_id AND r.branch_id=o.branch_id
    WHERE o.fulfillment_type='DELIVERY'
      AND dropoff.recorded_at>=pickup.recorded_at
      AND (dropoff.recorded_at AT TIME ZONE 'Asia/Kolkata')::date=scope.business_date
)
SELECT rider_id AS "riderId", display_name AS "riderName", sum(jobs) AS "jobs",
       round(avg(actual_seconds)/60,1) AS "averageActualMinutes",
       round(avg(estimated_seconds)/60,1) AS "averageEstimatedMinutes",
       round(3600*sum(jobs)/nullif(sum(actual_seconds),0),2) AS "jobsPerActiveHour",
       round(3600*sum(estimated_payout-distance_metres*?::numeric/1000)
             /nullif(sum(actual_seconds) FILTER (WHERE estimated_payout IS NOT NULL),0),2)
           AS "estimatedNetPerActiveHour"
FROM observed GROUP BY rider_id,display_name ORDER BY display_name,rider_id
""",
                            branchId,
                            date,
                            riderVehicleCostPerKm.max(BigDecimal.ZERO));
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            Map.of(
                                    "date",
                                    date,
                                    "branch",
                                    branch,
                                    "riders",
                                    riders,
                                    "estimatedVehicleCostPerKm",
                                    riderVehicleCostPerKm.max(BigDecimal.ZERO)));
        } finally {
            MethodTiming.finish(
                    started, AdminDeliveryEconomicsController.class, "daily(long,LocalDate)");
        }
    }

    @org.springframework.beans.factory.annotation.Value(
            "${gokul.delivery.economics.rider-vehicle-cost-per-km:3}")
    private BigDecimal riderVehicleCostPerKm = BigDecimal.valueOf(3);

    /**
     * Handles {@code GET /api/admin/orders/{orderId}/delivery-economics} for admin delivery
     * economics.
     *
     * <p>Reads {@code delivery_economics_snapshots}, {@code orders}, {@code payments}.
     *
     * @param orderId the order id supplied to this method
     * @return the {@code ResponseEntity<Map<String, Object>>} result
     */
    @GetMapping("/api/admin/orders/{orderId}/delivery-economics")
    @PreAuthorize("hasAuthority('REPORT_VIEW')")
    public ResponseEntity<Map<String, Object>> detail(@PathVariable long orderId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(AdminDeliveryEconomicsController.class, "detail(long)");
        try {
            if (!flags.isDeliveryEconomics()) return ResponseEntity.notFound().build();
            var results =
                    jdbc.query(
                            """
SELECT o.branch_id, o.order_number, o.subtotal, o.tax_amount, o.delivery_fee,
       s.version, s.food_cost, s.packaging_cost, s.labour_cost, s.waste_cost,
       s.payment_cost, s.journey_cost, s.remedy_cost, s.contribution,
       COALESCE((SELECT SUM(p.amount) FROM payments p WHERE p.order_id = o.id
           AND p.payment_status = 'REFUNDED'), 0) AS refunded
FROM orders o JOIN delivery_economics_snapshots s ON s.order_id = o.id WHERE o.id = ?
""",
                            (rs, index) -> {
                                BigDecimal refunded = rs.getBigDecimal("refunded");
                                return Map.<String, Object>ofEntries(
                                        Map.entry("branchId", rs.getLong("branch_id")),
                                        Map.entry("orderNumber", rs.getString("order_number")),
                                        Map.entry("version", rs.getString("version")),
                                        Map.entry("subtotal", rs.getBigDecimal("subtotal")),
                                        Map.entry("taxAmount", rs.getBigDecimal("tax_amount")),
                                        Map.entry("deliveryFee", rs.getBigDecimal("delivery_fee")),
                                        Map.entry("foodCost", rs.getBigDecimal("food_cost")),
                                        Map.entry(
                                                "packagingCost",
                                                rs.getBigDecimal("packaging_cost")),
                                        Map.entry("labourCost", rs.getBigDecimal("labour_cost")),
                                        Map.entry("wasteCost", rs.getBigDecimal("waste_cost")),
                                        Map.entry("paymentCost", rs.getBigDecimal("payment_cost")),
                                        Map.entry("journeyCost", rs.getBigDecimal("journey_cost")),
                                        Map.entry("remedyCost", rs.getBigDecimal("remedy_cost")),
                                        Map.entry(
                                                "quotedContribution",
                                                rs.getBigDecimal("contribution")),
                                        Map.entry("refundedAmount", refunded),
                                        Map.entry(
                                                "contributionAfterRefund",
                                                rs.getBigDecimal("contribution")
                                                        .subtract(refunded)));
                            },
                            orderId);
            if (results.isEmpty()) return ResponseEntity.notFound().build();
            authorization.requireBranchAccess(
                    ((Number) results.getFirst().get("branchId")).longValue());
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(results.getFirst());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminDeliveryEconomicsController.class,
                    "detail(long)");
        }
    }
}
