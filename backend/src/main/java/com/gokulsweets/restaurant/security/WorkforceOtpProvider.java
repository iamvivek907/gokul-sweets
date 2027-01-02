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
import java.time.Duration;
import java.util.Map;

/** Server-only transport for the configured workforce MSG91 widget. */
@Service
@RequiredArgsConstructor
public class WorkforceOtpProvider {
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
                if (response.statusCode() != 200)
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                var data = mapper.readTree(response.body());
                String message = data.path("message").asText("");
                if (!"success".equals(data.path("type").asText())
                        || message.isBlank()
                        || message.length() > ("sendOtp".equals(action) ? 512 : 4096))
                    throw new ResponseStatusException(
                            "verifyOtp".equals(action)
                                    ? HttpStatus.UNAUTHORIZED
                                    : HttpStatus.SERVICE_UNAVAILABLE);
                return message;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            } catch (ResponseStatusException e) {
                throw e;
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
        } finally {
            MethodTiming.finish(
                    started, WorkforceOtpProvider.class, "request(String,Map<String,String>)");
        }
    }
}
