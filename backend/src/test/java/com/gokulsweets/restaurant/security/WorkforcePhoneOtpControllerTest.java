package com.gokulsweets.restaurant.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.gokulsweets.restaurant.customer.identity.IdentityClientConnection;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

class WorkforcePhoneOtpControllerTest {
    private final WorkforcePhoneOtp otp = mock(WorkforcePhoneOtp.class);
    private final WorkforcePhoneOtpController controller =
            new WorkforcePhoneOtpController(
                    otp, new IdentityClientConnection(new MockEnvironment()));

    @AfterEach
    void close() {
        controller.closeVerification();
    }

    @Test
    void concurrentUnknownChallengesDoNotOccupyProviderWorkersOrServletThreads() throws Exception {
        UUID unknown = UUID.randomUUID();
        UUID known = UUID.randomUUID();
        when(otp.verificationCandidate("rider", known, null)).thenReturn(true);
        when(otp.verifyWithin(
                        eq("rider"),
                        eq(known),
                        eq("123456"),
                        isNull(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenReturn(new ApprovedDeviceLogin.Session("test-session"));

        try (var callers = Executors.newFixedThreadPool(8)) {
            var tasks =
                    new ArrayList<
                            java.util.concurrent.Future<
                                    org.springframework.web.context.request.async.DeferredResult<
                                            ResponseEntity<ApprovedDeviceLogin.Session>>>>();
            // More concurrent failures than the old global limit, spread across distinct sources.
            for (int i = 0; i < 24; i++) {
                String source = "192.0.2." + (1 + i / 6);
                tasks.add(
                        callers.submit(
                                () ->
                                        controller.verify(
                                                "rider",
                                                new WorkforcePhoneOtpController.Verify(
                                                        unknown, "123456"),
                                                requestFrom(source))));
            }
            for (var task : tasks) assertThat(task.get(3, TimeUnit.SECONDS).hasResult()).isFalse();

            var valid =
                    controller.verify(
                            "rider",
                            new WorkforcePhoneOtpController.Verify(known, "123456"),
                            requestFrom("192.0.2.90"));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!valid.hasResult() && System.nanoTime() < until) Thread.sleep(10);
            assertThat(valid.getResult())
                    .isEqualTo(
                            ResponseEntity.ok()
                                    .cacheControl(org.springframework.http.CacheControl.noStore())
                                    .body(new ApprovedDeviceLogin.Session("test-session")));
            verify(otp, times(1))
                    .verifyWithin(
                            anyString(),
                            any(UUID.class),
                            anyString(),
                            isNull(),
                            any(BooleanSupplier.class),
                            any(BooleanSupplier.class));
        }
    }

    @Test
    void asyncFailureHasUniformStatusAndSourceAdmissionExpires() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        UUID unknown = UUID.randomUUID();
        var pending =
                mvc.perform(
                                post("/api/mobile/v1/rider/otp/verify")
                                        .secure(true)
                                        .with(
                                                r -> {
                                                    r.setRemoteAddr("192.0.2.80");
                                                    return r;
                                                })
                                        .contentType("application/json")
                                        .content(
                                                "{\"challenge\":\""
                                                        + unknown
                                                        + "\",\"otp\":\"123456\"}"))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        for (int i = 0; i < 7; i++) {
            controller.verify(
                    "rider",
                    new WorkforcePhoneOtpController.Verify(unknown, "123456"),
                    requestFrom("192.0.2.80"));
        }
        assertThatThrownBy(
                        () ->
                                controller.verify(
                                        "rider",
                                        new WorkforcePhoneOtpController.Verify(unknown, "123456"),
                                        requestFrom("192.0.2.80")))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error ->
                                assertThat(error.getStatusCode())
                                        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS));

        verify(otp, times(8)).limitVerification("rider", "192.0.2.80");
        UUID known = UUID.randomUUID();
        when(otp.verificationCandidate("rider", known, null)).thenReturn(true);
        when(otp.verifyWithin(
                        eq("rider"),
                        eq(known),
                        eq("123456"),
                        isNull(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        var providerFailure =
                mvc.perform(
                                post("/api/mobile/v1/rider/otp/verify")
                                        .secure(true)
                                        .with(
                                                r -> {
                                                    r.setRemoteAddr("192.0.2.81");
                                                    return r;
                                                })
                                        .contentType("application/json")
                                        .content(
                                                "{\"challenge\":\""
                                                        + known
                                                        + "\",\"otp\":\"123456\"}"))
                        .andExpect(request().asyncStarted())
                        .andReturn();

        // Both failure paths use the same public status and asynchronous response mechanism.
        assertThat(pending.getAsyncResult(13_000L)).isInstanceOf(ResponseStatusException.class);
        mvc.perform(asyncDispatch(pending)).andExpect(status().isUnauthorized());
        assertThat(providerFailure.getAsyncResult(13_000L))
                .isInstanceOf(ResponseStatusException.class);
        mvc.perform(asyncDispatch(providerFailure)).andExpect(status().isUnauthorized());
        assertThat(
                        controller.verify(
                                "rider",
                                new WorkforcePhoneOtpController.Verify(unknown, "123456"),
                                requestFrom("192.0.2.80")))
                .isNotNull();
        verify(otp, never())
                .verifyWithin(
                        anyString(),
                        eq(unknown),
                        anyString(),
                        isNull(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
        verify(otp, times(1))
                .verifyWithin(
                        eq("rider"),
                        eq(known),
                        eq("123456"),
                        isNull(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
    }

    @Test
    void failureDeadlineDoesNotOverrideCommitInProgress() throws Exception {
        UUID known = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(otp.verificationCandidate("rider", known, null)).thenReturn(true);
        when(otp.verifyWithin(
                        eq("rider"),
                        eq(known),
                        eq("123456"),
                        isNull(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenAnswer(
                        call -> {
                            BooleanSupplier begin = call.getArgument(5);
                            assertThat(begin.getAsBoolean()).isTrue();
                            entered.countDown();
                            if (!finish.await(14, TimeUnit.SECONDS))
                                throw new IllegalStateException("Commit test timed out");
                            return new ApprovedDeviceLogin.Session("committed-token");
                        });
        var first =
                controller.verify(
                        "rider",
                        new WorkforcePhoneOtpController.Verify(known, "123456"),
                        requestFrom("192.0.2.77"));
        try {
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            var absent =
                    controller.verify(
                            "rider",
                            new WorkforcePhoneOtpController.Verify(unknown, "123456"),
                            requestFrom("192.0.2.78"));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(13);
            while (!absent.hasResult() && System.nanoTime() < until) Thread.sleep(10);
            assertThat(absent.getResult()).isInstanceOf(ResponseStatusException.class);
            assertThat(first.hasResult()).isFalse();
        } finally {
            finish.countDown();
        }
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!first.hasResult() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(first.getResult())
                .isEqualTo(
                        ResponseEntity.ok()
                                .cacheControl(org.springframework.http.CacheControl.noStore())
                                .body(new ApprovedDeviceLogin.Session("committed-token")));
    }

    @ParameterizedTest
    @CsvSource({
        "staff,legacy", "rider,legacy",
        "staff,missing", "rider,missing",
        "staff,false", "rider,false",
        "staff,null", "rider,null"
    })
    void normalOtpAcceptsExistingNativeRequestFormats(String role, String flag) throws Exception {
        UUID challenge = UUID.randomUUID();
        UUID key = "legacy".equals(flag) ? null : UUID.randomUUID();
        when(otp.verificationCandidate(role, challenge, key)).thenReturn(true);
        when(otp.verifyWithin(
                        eq(role),
                        eq(challenge),
                        eq("123456"),
                        eq(key),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenAnswer(
                        call -> {
                            BooleanSupplier begin = call.getArgument(5);
                            assertThat(begin.getAsBoolean()).isTrue();
                            return new ApprovedDeviceLogin.Session("verified-session");
                        });
        String body =
                "{\"challenge\":\""
                        + challenge
                        + "\",\"otp\":\"123456\""
                        + (key == null ? "" : ",\"recoveryKey\":\"" + key + "\"")
                        + ("legacy".equals(flag) || "missing".equals(flag)
                                ? ""
                                : ",\"recoveryOnly\":" + flag)
                        + "}";
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var request =
                mvc.perform(
                                post("/api/mobile/v1/" + role + "/otp/verify")
                                        .secure(true)
                                        .contentType("application/json")
                                        .content(body))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        assertThat(request.getAsyncResult(3000)).isInstanceOf(ResponseEntity.class);
        mvc.perform(asyncDispatch(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("verified-session"));
        verify(otp)
                .verifyWithin(
                        eq(role),
                        eq(challenge),
                        eq("123456"),
                        eq(key),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
        verify(otp, never()).receiptCandidate(anyString(), any(), any());
        verify(otp, never())
                .recoverWithin(
                        anyString(),
                        any(),
                        any(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"staff", "rider"})
    void recoveryRequiresKeyAndCannotIncludeOtp(String role) throws Exception {
        UUID challenge = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        for (String body :
                new String[] {
                    "{\"challenge\":\"" + challenge + "\",\"recoveryOnly\":true}",
                    "{\"challenge\":\""
                            + challenge
                            + "\",\"recoveryOnly\":true,\"otp\":\"123456\",\"recoveryKey\":\""
                            + key
                            + "\"}",
                    "{\"challenge\":\"" + challenge + "\",\"recoveryKey\":\"" + key + "\"}"
                }) {
            mvc.perform(
                            post("/api/mobile/v1/" + role + "/otp/verify")
                                    .secure(true)
                                    .contentType("application/json")
                                    .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(request().asyncNotStarted());
        }
        verify(otp, never()).verificationCandidate(anyString(), any(), any());
        verify(otp, never()).receiptCandidate(anyString(), any(), any());
        verify(otp, never())
                .recoverWithin(
                        anyString(),
                        any(),
                        any(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
        verify(otp, never())
                .verifyWithin(
                        anyString(),
                        any(),
                        any(),
                        any(),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"staff", "rider"})
    void receiptOnlyRequestDoesNotEnterOtpVerificationPath(String role) throws Exception {
        UUID challenge = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        when(otp.receiptCandidate(role, challenge, key)).thenReturn(true);
        when(otp.recoverWithin(
                        eq(role),
                        eq(challenge),
                        eq(key),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenAnswer(
                        call -> {
                            BooleanSupplier begin = call.getArgument(4);
                            assertThat(begin.getAsBoolean()).isTrue();
                            return new ApprovedDeviceLogin.Session("recovered-session");
                        });
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var request =
                mvc.perform(
                                post("/api/mobile/v1/" + role + "/otp/verify")
                                        .secure(true)
                                        .contentType("application/json")
                                        .content(
                                                "{\"challenge\":\""
                                                        + challenge
                                                        + "\",\"recoveryKey\":\""
                                                        + key
                                                        + "\",\"recoveryOnly\":true}"))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        assertThat(request.getAsyncResult(3000)).isInstanceOf(ResponseEntity.class);
        mvc.perform(asyncDispatch(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("recovered-session"));
        verify(otp, never()).verificationCandidate(anyString(), any(UUID.class), any(UUID.class));
        verify(otp, never())
                .verifyWithin(
                        anyString(),
                        any(UUID.class),
                        anyString(),
                        any(UUID.class),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
    }

    @Test
    void lateReceiptCheckRecoversCommitThatWasAbsentAtAdmission() throws Exception {
        UUID challenge = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        when(otp.receiptCandidate("rider", challenge, key)).thenReturn(false);
        var visible = new java.util.concurrent.atomic.AtomicBoolean();
        when(otp.recoverWithin(
                        eq("rider"),
                        eq(challenge),
                        eq(key),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenAnswer(
                        call -> {
                            assertThat(visible.get()).isTrue();
                            BooleanSupplier begin = call.getArgument(4);
                            assertThat(begin.getAsBoolean()).isTrue();
                            return new ApprovedDeviceLogin.Session("late-receipt");
                        });
        var response =
                controller.verify(
                        "rider",
                        new WorkforcePhoneOtpController.Verify(challenge, null, key, true),
                        requestFrom("192.0.2.91"));
        assertThat(response.hasResult()).isFalse();
        visible.set(true);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!response.hasResult() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(response.getResult())
                .isEqualTo(
                        ResponseEntity.ok()
                                .cacheControl(org.springframework.http.CacheControl.noStore())
                                .body(new ApprovedDeviceLogin.Session("late-receipt")));
        verify(otp, never())
                .verifyWithin(
                        anyString(),
                        any(UUID.class),
                        anyString(),
                        any(UUID.class),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class));
    }

    @Test
    void pendingProvenReceiptIsUncertainButUnknownAndUnprovenRemainUnauthorized() throws Exception {
        UUID pending = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        when(otp.provenReceiptPending("rider", pending, key)).thenReturn(true);
        when(otp.recoverWithin(
                        eq("rider"),
                        any(UUID.class),
                        eq(key),
                        any(BooleanSupplier.class),
                        any(BooleanSupplier.class)))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        var first =
                controller.verify(
                        "rider",
                        new WorkforcePhoneOtpController.Verify(pending, null, key, true),
                        requestFrom("192.0.2.92"));
        var second =
                controller.verify(
                        "rider",
                        new WorkforcePhoneOtpController.Verify(unknown, null, key, true),
                        requestFrom("192.0.2.93"));
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(16);
        while ((!first.hasResult() || !second.hasResult()) && System.nanoTime() < until)
            Thread.sleep(10);
        assertThat(first.getResult())
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e ->
                                assertThat(e.getStatusCode())
                                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(second.getResult())
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    private MockHttpServletRequest requestFrom(String source) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(source);
        request.setSecure(true);
        return request;
    }
}
