package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

class DeliveryLocationProbeTest {

    @Test
    void largeUnavailableCatalogueDefersInsteadOfExhaustingMenuWorkersOrClaimingNoStock() {
        var portions =
                LongStream.rangeClosed(1, 100)
                        .mapToObj(id -> new CreateOrderItemRequest(id, 1, null))
                        .toList();
        var calls = new AtomicInteger();
        var result =
                DeliveryCapacityService.probeLocationProducts(
                        portions,
                        group -> {
                            calls.incrementAndGet();
                            return false;
                        },
                        () -> 0);
        assertThat(calls.get()).isEqualTo(12);
        assertThat(result)
                .isEqualTo(new DeliveryCapacityService.LocationAvailability(true, false, true));
    }

    @Test
    void completedScanAndFoundItemReturnDefiniteResults() {
        var portions = List.of(new CreateOrderItemRequest(1L, 1, null));
        assertThat(DeliveryCapacityService.probeLocationProducts(portions, group -> false, () -> 0))
                .isEqualTo(new DeliveryCapacityService.LocationAvailability(true, false));
        assertThat(DeliveryCapacityService.probeLocationProducts(portions, group -> true, () -> 0))
                .isEqualTo(new DeliveryCapacityService.LocationAvailability(true, true));
    }

    @Test
    void elapsedBudgetDefersBeforeStartingAnotherExpensiveQuote() {
        var portions =
                LongStream.rangeClosed(1, 20)
                        .mapToObj(id -> new CreateOrderItemRequest(id, 1, null))
                        .toList();
        var ticker = new AtomicLong();
        var calls = new AtomicInteger();
        var result =
                DeliveryCapacityService.probeLocationProducts(
                        portions,
                        group -> {
                            calls.incrementAndGet();
                            ticker.set(2_000_000_000L);
                            return false;
                        },
                        ticker::get);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(result.menuCheckRequired()).isTrue();
        assertThat(result.availableNow()).isFalse();
    }
}
