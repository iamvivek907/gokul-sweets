package com.gokulsweets.restaurant.order.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.order.dto.UpdatePendingOrderRequest;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.enums.PickupType;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.payment.repository.PaymentRepository;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/** A stale update must be rejected while holding the order lock, before any mutation. */
class PendingCheckoutRevisionTest {
    @Test
    void staleRevisionCannotOverwriteCommittedCheckout() {
        var repository = mock(OrderRepository.class);
        var payments = mock(PaymentRepository.class);
        var order = mock(Order.class);
        var winningRevision = LocalDateTime.of(2026, 12, 15, 15, 0, 1);
        when(order.getOrderStatus()).thenReturn(OrderStatus.PENDING_PAYMENT);
        when(order.getReservationExpiresAt())
                .thenReturn(LocalDateTime.now(ZoneId.of("Asia/Kolkata")).plusHours(1));
        when(order.getUpdatedAt()).thenReturn(winningRevision);
        when(repository.findForUpdate("A")).thenReturn(Optional.of(order));
        var service =
                new OrderService(
                        repository,
                        payments,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        var stale =
                new UpdatePendingOrderRequest(
                        2L, PickupType.NORMAL, List.of(), null, winningRevision.minusSeconds(1));
        assertThatThrownBy(() -> service.updatePendingCheckout("A", stale))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("reservation changed");
        verify(repository).findForUpdate("A");
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(payments);
    }
}
