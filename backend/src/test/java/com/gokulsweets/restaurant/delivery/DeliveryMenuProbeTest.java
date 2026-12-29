package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

class DeliveryMenuProbeTest {
    @Test
    void slowFailedGroupReportsUncheckedProductsRatherThanFalseUnavailability() {
        var portions =
                LongStream.rangeClosed(1, 10)
                        .mapToObj(id -> new CreateOrderItemRequest(id, 1, null))
                        .toList();
        var clock = new AtomicLong();
        var result =
                DeliveryCapacityService.probeMenuProducts(
                        portions,
                        group -> {
                            clock.addAndGet(3_000_000_000L);
                            return group.size() == 1;
                        },
                        true,
                        clock::get);
        assertThat(result.availableProductIds()).containsExactly(1L);
        assertThat(result.uncheckedProductIds())
                .containsExactly(2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
    }

    @Test
    void legacyClientGetsCompleteResultsAndGroupSuccessChecksEveryPortion() {
        var portions =
                List.of(
                        new CreateOrderItemRequest(1L, 1, null),
                        new CreateOrderItemRequest(2L, 1, null));
        var result =
                DeliveryCapacityService.probeMenuProducts(
                        portions, group -> true, false, () -> 0L);
        assertThat(result.availableProductIds()).containsExactly(1L, 2L);
        assertThat(result.uncheckedProductIds()).isEmpty();
    }
}
