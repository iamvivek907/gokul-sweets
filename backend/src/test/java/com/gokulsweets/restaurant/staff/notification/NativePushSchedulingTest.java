package com.gokulsweets.restaurant.staff.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.delivery.DeliveryTrips;
import com.gokulsweets.restaurant.delivery.RiderDevices;
import com.gokulsweets.restaurant.security.StaffDeviceSessions;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

class NativePushSchedulingTest {
    @Test
    void staffWorkersReplenishIndependently() throws Exception {
        var sessions = mock(StaffDeviceSessions.class);
        var alerts = mock(StaffOrderAlerts.class);
        var transport = mock(NativePushTransport.class);
        when(sessions.available()).thenReturn(true);
        when(alerts.enabled()).thenReturn(true);
        when(transport.configured("ANDROID")).thenReturn(true);
        var push = spy(new NativeStaffPush(sessions, alerts, transport, mock(JdbcTemplate.class)));
        try {
            verifyReplenishment(
                    push,
                    push::schedule,
                    pending ->
                            doAnswer(
                                            inv -> {
                                                pending.run();
                                                return null;
                                            })
                                    .when(push)
                                    .dispatch(eq("ANDROID")));
        } finally {
            push.close();
        }
    }

    @Test
    void riderWorkersReplenishIndependently() throws Exception {
        var trips = mock(DeliveryTrips.class);
        var transport = mock(NativePushTransport.class);
        when(trips.available()).thenReturn(true);
        when(transport.configured("ANDROID")).thenReturn(true);
        var push =
                spy(
                        new RiderOfferPush(
                                mock(RiderDevices.class),
                                trips,
                                transport,
                                mock(JdbcTemplate.class)));
        try {
            verifyReplenishment(
                    push,
                    push::schedule,
                    pending ->
                            doAnswer(
                                            inv -> {
                                                pending.run();
                                                return null;
                                            })
                                    .when(push)
                                    .dispatch(eq("ANDROID")));
        } finally {
            push.close();
        }
    }

    private void verifyReplenishment(
            Object push, Runnable schedule, java.util.function.Consumer<Runnable> stub)
            throws Exception {
        var firstBlocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var replacement = new CountDownLatch(1);
        var calls = new AtomicInteger();
        stub.accept(
                () -> {
                    int call = calls.incrementAndGet();
                    if (call == 1) {
                        firstBlocked.countDown();
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    if (call > 3) replacement.countDown();
                });
        try {
            schedule.run();
            assertThat(firstBlocked.await(5, TimeUnit.SECONDS)).isTrue();
            var slots = (Semaphore) ReflectionTestUtils.getField(push, "androidSlots");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (slots.availablePermits() != 2 && System.nanoTime() < deadline) Thread.sleep(5);
            assertThat(slots.availablePermits()).isEqualTo(2);
            schedule.run();
            assertThat(replacement.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
        }
    }

    @Test
    void saturatedAndroidLaneLeavesAppleCapacityAvailable() throws Exception {
        var trips = mock(DeliveryTrips.class);
        var transport = mock(NativePushTransport.class);
        when(trips.available()).thenReturn(true);
        when(transport.configured("ANDROID")).thenReturn(true);
        when(transport.configured("IOS")).thenReturn(true);
        var push =
                spy(
                        new RiderOfferPush(
                                mock(RiderDevices.class),
                                trips,
                                transport,
                                mock(JdbcTemplate.class)));
        var android = new CountDownLatch(3);
        var release = new CountDownLatch(1);
        var apple = new CountDownLatch(3);
        doAnswer(
                        inv -> {
                            android.countDown();
                            release.await(10, TimeUnit.SECONDS);
                            return null;
                        })
                .when(push)
                .dispatch(eq("ANDROID"));
        doAnswer(
                        inv -> {
                            apple.countDown();
                            return null;
                        })
                .when(push)
                .dispatch(eq("IOS"));
        try {
            push.schedule();
            assertThat(android.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(apple.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            push.close();
        }
    }

    @Test
    void appleAuthorizationDoesNotWaitOnGoogleRefreshLock() throws Exception {
        var transport = new NativePushTransport();
        ReflectionTestUtils.setField(transport, "apnsKey", "invalid-key!");
        ReflectionTestUtils.setField(transport, "apnsTeam", "test-team");
        ReflectionTestUtils.setField(transport, "apnsKeyId", "test-key");
        ReflectionTestUtils.setField(transport, "riderTopic", "test-topic");
        // The fake key fails locally. No real notification or network request is made.
        var googleLock = ReflectionTestUtils.getField(transport, "googleLock");
        try (var executor = Executors.newSingleThreadExecutor()) {
            synchronized (googleLock) {
                var result =
                        executor.submit(
                                () ->
                                        transport.sendRider(
                                                "IOS",
                                                "test-token",
                                                "test-id",
                                                Instant.now().getEpochSecond() + 60));
                assertThat(result.get(3, TimeUnit.SECONDS))
                        .isEqualTo(NativePushTransport.Result.RETRY);
            }
        }
    }
}
