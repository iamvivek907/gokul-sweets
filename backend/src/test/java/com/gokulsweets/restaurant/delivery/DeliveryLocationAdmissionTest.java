package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

class DeliveryLocationAdmissionTest {
    @Test
    void concurrentLocationChecksAreBoundedAndLeaveMenuAvailable() throws Exception {
        var capacity = mock(DeliveryCapacityService.class);
        var controller =
                new DeliveryCapacityController(
                        capacity,
                        mock(StaffAuthorizationService.class),
                        mock(DeliveryOrderPreparationService.class));
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var request = new DeliveryCapacityService.LocationRequest(1L, "226001", 26.85, 80.94);
        var available = new DeliveryCapacityService.LocationAvailability(true, true);
        when(capacity.enabled()).thenReturn(true);
        when(capacity.locationAvailability(request))
                .thenAnswer(
                        invocation -> {
                            entered.countDown();
                            if (!release.await(5, TimeUnit.SECONDS))
                                throw new IllegalStateException("Test release timed out");
                            return available;
                        });
        var menu = new DeliveryCapacityService.MenuPreview(List.of(1L));
        when(capacity.menuPreview(null, null)).thenReturn(menu);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> controller.locationCheck(request));
            var second = executor.submit(() -> controller.locationCheck(request));
            try {
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                var excess = controller.locationCheck(request);
                assertThat(excess.getStatusCode().value()).isEqualTo(429);
                assertThat(excess.getHeaders().getFirst("Retry-After")).isEqualTo("2");
                assertThat(controller.menuPreview(null, null, false).getBody()).isEqualTo(menu);
            } finally {
                release.countDown();
            }
            assertThat(first.get(3, TimeUnit.SECONDS).getBody()).isEqualTo(available);
            assertThat(second.get(3, TimeUnit.SECONDS).getBody()).isEqualTo(available);
        }
        assertThat(controller.locationCheck(request).getBody()).isEqualTo(available);
    }
}
