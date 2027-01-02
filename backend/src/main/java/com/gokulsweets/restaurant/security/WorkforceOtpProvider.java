package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/** Server-only transport for the configured workforce MSG91 widget. */
@Service
@RequiredArgsConstructor
public class WorkforceOtpProvider {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(WorkforceOtpProvider.class);
    private final Environment settings;
    private final ObjectMapper mapper;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    /** Calls only the documented fixed MSG91 APIs with server credentials and bounded inputs. */
    public String request(String action, Map<String, String> input) {
        final long started =
                MethodTiming.start(
                        WorkforceOtpProvider.class, "request(String,Map<String,String>)");
        try {
            if (!"sendOtp".equals(action) && !"verifyOtp".equals(action))
                throw new IllegalArgumentException("Unsupported provider action");
            try {
                var payload = new java.util.HashMap<>(input);
                payload.put("widgetId", settings.getProperty("gokul.workforce-otp.widget-id", ""));
                var request =
                        HttpRequest.newBuilder(
                                        URI.create("https://api.msg91.com/api/v5/widget/" + action))
                                .timeout(Duration.ofSeconds(5))
                                .header("content-type", "application/json")
                                .header(
                                        "authkey",
                                        settings.getProperty("gokul.msg91.server-authkey", ""))
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                mapper.writeValueAsString(payload)))
                                .build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    log.warn(
                            "Workforce OTP provider {} failed: HTTP {}",
                            action,
                            response.statusCode());
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                }
                var data = mapper.readTree(response.body());
                String message = data.path("message").asText("");
                if (!"success".equals(data.path("type").asText())
                        || message.isBlank()
                        || message.length() > ("sendOtp".equals(action) ? 512 : 4096)) {
                    if ("sendOtp".equals(action)) {
                        log.warn(
                                "Workforce OTP provider send rejected: category={}",
                                failureCategory(message));
                    }
                    throw new ResponseStatusException(
                            "verifyOtp".equals(action)
                                    ? HttpStatus.UNAUTHORIZED
                                    : HttpStatus.SERVICE_UNAVAILABLE);
                }
                return message;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("Workforce OTP provider {} interrupted", action);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            } catch (ResponseStatusException e) {
                throw e;
            } catch (HttpTimeoutException e) {
                log.warn("Workforce OTP provider {} timed out", action);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            } catch (Exception e) {
                log.warn("Workforce OTP provider {} transport or response failure", action);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
        } finally {
            MethodTiming.finish(
                    started, WorkforceOtpProvider.class, "request(String,Map<String,String>)");
        }
    }

    /** Classify a provider response without returning or logging any raw provider text. */
    static String failureCategory(String message) {
        final long started =
                MethodTiming.start(WorkforceOtpProvider.class, "failureCategory(String)");
        try {
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("captcha")) return "captcha";
            if (lower.contains("invisible")) return "invisible-verification";
            if (lower.contains("authkey") || lower.contains("authentication"))
                return "authentication";
            if (lower.contains("widget")) return "widget";
            if (lower.contains("limit")) return "rate-limit";
            if (lower.contains("template")) return "template";
            return "provider-rejected";
        } finally {
            MethodTiming.finish(started, WorkforceOtpProvider.class, "failureCategory(String)");
        }
    }
}
