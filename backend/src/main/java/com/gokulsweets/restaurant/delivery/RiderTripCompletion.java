package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/** Completes an assigned stop under the authenticated rider's trip scope. */
@Service
@RequiredArgsConstructor
public class RiderTripCompletion {
    private final RiderDevices devices;
    private final DeliveryTrips trips;
    private final OrderRepository orders;
    private final DeliveryCompletionEffects effects;
    private final JdbcTemplate jdbc;
    private final com.gokulsweets.restaurant.order.service.PickupCodeService codes;

    /**
     * Completes a dispatched order for its own rider with the standard loyalty and notification
     * effects.
     */
    @Transactional(
            noRollbackFor =
                    com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class)
    public void complete(String bearer, UUID trip, long orderId, String code) {
        final long started =
                MethodTiming.start(RiderTripCompletion.class, "complete(String,UUID,long,String)");
        try {
            if (!trips.available()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var rider = devices.workspace(bearer);
            var numbers =
                    jdbc.queryForList(
                            """
SELECT o.order_number FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
JOIN orders o ON o.id=s.order_id WHERE t.id=? AND t.rider_id=? AND t.branch_id=? AND o.id=? AND o.branch_id=t.branch_id
""",
                            String.class,
                            trip,
                            rider.riderId(),
                            rider.branchId(),
                            orderId);
            if (numbers.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var order =
                    orders.findForUpdate(numbers.getFirst())
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.riderId());
            rider = devices.workspace(bearer);
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_pilot_assignments a JOIN delivery_trips t ON t.id=a.trip_id
  WHERE a.order_id=? AND a.trip_id=? AND a.rider_id=? AND t.branch_id=? AND
  ((a.state='DISPATCHED' AND t.state='IN_PROGRESS') OR a.state='DELIVERED'))
""",
                            Boolean.class,
                            orderId,
                            trip,
                            rider.riderId(),
                            rider.branchId())))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Stop has not been dispatched.");
            if (order.getOrderStatus() == OrderStatus.DELIVERED) return;
            if (order.getOrderStatus() != OrderStatus.OUT_FOR_DELIVERY)
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
WHERE o.id=? AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'<=clock_timestamp())
""",
                            Boolean.class,
                            orderId)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Delivery window has not started.");
            codes.verifyDeliveryAndConsume(order, code);
            if (orders.transitionStatus(
                            orderId, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)
                    == 1) {
                effects.finish(orderId, numbers.getFirst(), "RIDER:" + rider.riderId());
                jdbc.update(
                        "INSERT INTO delivery_trip_events(trip_id,kind,detail) VALUES"
                                + " (?,'DELIVERY_CODE_OK',?)",
                        trip,
                        "Order " + orderId + " handed over using customer code");
            }
        } finally {
            MethodTiming.finish(
                    started, RiderTripCompletion.class, "complete(String,UUID,long,String)");
        }
    }
}
