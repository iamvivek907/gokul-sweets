package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

class DeliveryTimingTest {
    private final LocalDate date = LocalDate.of(2026, 12, 23);

    @Test
    void aStartedCapacityWindowCanStillOfferAnArrivalAndPaymentDeadline() {
        var capacity = new DeliveryTiming.Interval(date.atTime(11, 0), date.atTime(12, 0));
        var plan =
                DeliveryTiming.select(
                        capacity,
                        List.of(
                                new DeliveryTiming.Interval(
                                        date.atTime(10, 0), date.atTime(12, 0))),
                        date.atTime(11, 15),
                        date.atTime(11, 35),
                        15 * 60,
                        10 * 60,
                        null);
        assertThat(plan).isNotNull();
        assertThat(plan.earliest()).isEqualTo(date.atTime(11, 40));
        assertThat(plan.end()).isEqualTo(date.atTime(12, 0));
        var window =
                new DeliveryCapacityService.Window(
                        1,
                        2,
                        date,
                        plan.start().toLocalTime(),
                        plan.end().toLocalTime(),
                        1,
                        0,
                        false,
                        plan.earliest(),
                        plan);
        assertThat(DeliveryCapacityService.latestPaymentAt(window, null))
                .isEqualTo(date.atTime(11, 35));
    }

    @Test
    void preparationAndTransitMustFitWithinCommonDishAvailability() {
        var capacity = new DeliveryTiming.Interval(date.atTime(11, 0), date.atTime(12, 0));
        var service =
                List.of(new DeliveryTiming.Interval(date.atTime(11, 20), date.atTime(11, 55)));
        var plan =
                DeliveryTiming.select(capacity, service, date.atTime(11, 0), null, 600, 600, null);
        assertThat(plan).isNotNull();
        assertThat(plan.earliest()).isEqualTo(date.atTime(11, 40));
        assertThat(plan.end()).isEqualTo(date.atTime(11, 55));
        assertThat(
                        DeliveryTiming.select(
                                capacity,
                                service,
                                date.atTime(11, 0),
                                null,
                                600,
                                600,
                                date.atTime(11, 35)))
                .isNull();
        assertThat(
                        DeliveryTiming.select(
                                capacity, service, date.atTime(11, 35), null, 600, 600, null))
                .isNull();
        assertThat(
                        DeliveryTiming.select(
                                capacity,
                                service,
                                date.atTime(11, 0),
                                date.atTime(11, 55),
                                600,
                                600,
                                null))
                .isNull();
    }
}
