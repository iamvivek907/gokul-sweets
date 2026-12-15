package com.gokulsweets.restaurant.staff.notification;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/** Sends generic lock-screen alerts to FCM HTTP v1 or APNs HTTP/2. */
@Component
public class NativePushTransport {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .version(HttpClient.Version.HTTP_2)
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    @Value("${gokul.staff-native-push.fcm-account-base64:}")
    private String fcmAccount;

    @Value("${gokul.staff-native-push.apns-key-base64:}")
    private String apnsKey;

    @Value("${gokul.staff-native-push.apns-team:}")
    private String apnsTeam;

    @Value("${gokul.staff-native-push.apns-key-id:}")
    private String apnsKeyId;

    @Value("${gokul.staff-native-push.apns-topic:in.gokulsweets.staff.dev}")
    private String apnsTopic;

    @Value("${gokul.rider-push.apns-topic:in.gokulsweets.rider.dev}")
    private String riderTopic;

    @Value("${gokul.staff-native-push.apns-sandbox:true}")
    private boolean apnsSandbox;

    private Access google;
    private Access apple;

    /** Provider outcome without persisting provider responses or token material. */
    enum Result {
        SENT,
        INVALID,
        RETRY
    }

    /** Provider authorization scoped to this process. */
    private record Access(String bearer, String project, long expiresAt) {}

    /** Reports if credentials for the selected provider were supplied. */
    boolean configured(String platform) {
        final long started = MethodTiming.start(NativePushTransport.class, "configured(String)");
        try {
            return "ANDROID".equals(platform)
                    ? !fcmAccount.isBlank()
                    : "IOS".equals(platform)
                            && !apnsKey.isBlank()
                            && !apnsTeam.isBlank()
                            && !apnsKeyId.isBlank();
        } finally {
            MethodTiming.finish(started, NativePushTransport.class, "configured(String)");
        }
    }

    /** Sends a generic alert without transmitting order or customer data. */
    Result send(String platform, String token, String id, String kind) {
        final long started =
                MethodTiming.start(NativePushTransport.class, "send(String,String,String,String)");
        try {
            try {
                if (!configured(platform)) return Result.RETRY;
                String category =
                        "NEW_ORDER".equals(kind)
                                        || "ACCEPTANCE_DUE".equals(kind)
                                        || "TEST".equals(kind)
                                ? "orders"
                                : "escalations";
                String title =
                        "TEST".equals(kind)
                                ? "Gokul test alert"
                                : ("NEW_ORDER".equals(kind) || "ACCEPTANCE_DUE".equals(kind))
                                        ? "New paid order"
                                        : "Order response required";
                return "ANDROID".equals(platform)
                        ? android(
                                token,
                                id,
                                category,
                                title,
                                "queue",
                                Instant.now().getEpochSecond() + 90)
                        : ios(
                                token,
                                id,
                                category,
                                title,
                                "queue",
                                Instant.now().getEpochSecond() + 90);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return Result.RETRY;
            } catch (Exception unavailable) {
                // Provider errors can contain credentials. Health exposes status only.
                return Result.RETRY;
            }
        } finally {
            MethodTiming.finish(
                    started, NativePushTransport.class, "send(String,String,String,String)");
        }
    }

    /** Sends a generic offer alert to the rider app, expiring at the original offer deadline. */
    Result sendRider(String platform, String token, String id, long expiresAt) {
        final long started =
                MethodTiming.start(
                        NativePushTransport.class, "sendRider(String,String,String,long)");
        try {
            try {

                if (!configured(platform) || expiresAt <= Instant.now().getEpochSecond())
                    return Result.RETRY;
                return "ANDROID".equals(platform)
                        ? android(
                                token, id, "rider_offers", "New delivery offer", "rider", expiresAt)
                        : ios(token, id, "rider_offers", "New delivery offer", "rider", expiresAt);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return Result.RETRY;
            } catch (Exception unavailable) {
                return Result.RETRY;
            }
        } finally {
            MethodTiming.finish(
                    started, NativePushTransport.class, "sendRider(String,String,String,long)");
        }
    }

    /** Submits an Android data notification for locally deduplicated channel delivery. */
    private Result android(
            String token, String id, String category, String title, String route, long expiresAt)
            throws Exception {
        final long started =
                MethodTiming.start(
                        NativePushTransport.class,
                        "android(String,String,String,String,String,long)");
        try {
            var access = google();
            var payload =
                    Map.of(
                            "message",
                            Map.of(
                                    "token",
                                    token,
                                    "android",
                                    Map.of(
                                            "priority",
                                            "HIGH",
                                            "ttl",
                                            Math.max(0, expiresAt - Instant.now().getEpochSecond())
                                                    + "s"),
                                    "data",
                                    Map.of(
                                            "id",
                                            id,
                                            "category",
                                            category,
                                            "title",
                                            title,
                                            "route",
                                            route,
                                            "expiresAt",
                                            Long.toString(expiresAt))));
            var request =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            "https://fcm.googleapis.com/v1/projects/"
                                                    + access.project()
                                                    + "/messages:send"))
                            .header("Authorization", "Bearer " + access.bearer())
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(4))
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            json.writeValueAsString(payload)))
                            .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) return Result.SENT;
            if (response.statusCode() == 404 && response.body().contains("UNREGISTERED"))
                return Result.INVALID;
            return Result.RETRY;
        } finally {
            MethodTiming.finish(
                    started,
                    NativePushTransport.class,
                    "android(String,String,String,String,String,long)");
        }
    }

    /** Submits an APNs alert with a bounded expiry and stable collapse identifier. */
    private Result ios(
            String token, String id, String category, String title, String route, long expiresAt)
            throws Exception {
        final long started =
                MethodTiming.start(
                        NativePushTransport.class, "ios(String,String,String,String,String,long)");
        try {
            var payload =
                    Map.of(
                            "aps",
                            Map.of(
                                    "alert",
                                    Map.of(
                                            "title",
                                            title,
                                            "body",
                                            "rider".equals(route)
                                                    ? "Open Gokul Rider to review the offer."
                                                    : "Open Gokul Staff to check the queue."),
                                    "sound",
                                    "rider".equals(route) ? "default" : category + ".wav",
                                    "category",
                                    category),
                            "route",
                            route,
                            "expiresAt",
                            expiresAt);
            String host = apnsSandbox ? "api.sandbox.push.apple.com" : "api.push.apple.com";
            var request =
                    HttpRequest.newBuilder(URI.create("https://" + host + "/3/device/" + token))
                            .header("authorization", "bearer " + apple().bearer())
                            .header("apns-topic", "rider".equals(route) ? riderTopic : apnsTopic)
                            .header("apns-push-type", "alert")
                            .header("apns-collapse-id", id)
                            .header("apns-expiration", Long.toString(expiresAt))
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(4))
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            json.writeValueAsString(payload)))
                            .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) return Result.SENT;
            if (response.statusCode() == 410
                    || (response.statusCode() == 400 && response.body().contains("BadDeviceToken")))
                return Result.INVALID;
            return Result.RETRY;
        } finally {
            MethodTiming.finish(
                    started,
                    NativePushTransport.class,
                    "ios(String,String,String,String,String,long)");
        }
    }

    /** Exchanges a service account assertion for a short-lived FCM access token. */
    private synchronized Access google() throws Exception {
        final long started = MethodTiming.start(NativePushTransport.class, "google()");
        try {
            long now = Instant.now().getEpochSecond();
            if (google != null && google.expiresAt() > now + 60) return google;
            var account = json.readTree(Base64.getDecoder().decode(fcmAccount));
            String project = account.path("project_id").asText();
            if (!project.matches("[a-z0-9-]{5,40}"))
                throw new IllegalArgumentException("Invalid Firebase project");
            String authority = "https://oauth2.googleapis.com/token";
            String assertion =
                    sign(
                            Map.of("alg", "RS256", "typ", "JWT"),
                            Map.of(
                                    "iss",
                                    account.path("client_email").asText(),
                                    "aud",
                                    authority,
                                    "scope",
                                    "https://www.googleapis.com/auth/firebase.messaging",
                                    "iat",
                                    now,
                                    "exp",
                                    now + 3600),
                            account.path("private_key").asText(),
                            "RSA",
                            "SHA256withRSA");
            String form =
                    "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion="
                            + URLEncoder.encode(assertion, StandardCharsets.UTF_8);
            var request =
                    HttpRequest.newBuilder(URI.create(authority))
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .timeout(Duration.ofSeconds(4))
                            .POST(HttpRequest.BodyPublishers.ofString(form))
                            .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200)
                throw new IllegalStateException("Firebase authorization unavailable");
            var credential = json.readTree(response.body());
            String bearer = credential.path("access_token").asText();
            if (bearer.isBlank()) throw new IllegalStateException("Firebase access token missing");
            google = new Access(bearer, project, now + credential.path("expires_in").asInt(300));
            return google;
        } finally {
            MethodTiming.finish(started, NativePushTransport.class, "google()");
        }
    }

    /** Caches the signed APNs provider JWT within its allowed age. */
    private synchronized Access apple() throws Exception {
        final long started = MethodTiming.start(NativePushTransport.class, "apple()");
        try {
            long now = Instant.now().getEpochSecond();
            if (apple != null && apple.expiresAt() > now) return apple;
            String key = new String(Base64.getDecoder().decode(apnsKey), StandardCharsets.US_ASCII);
            String jwt =
                    sign(
                            Map.of("alg", "ES256", "kid", apnsKeyId),
                            Map.of("iss", apnsTeam, "iat", now),
                            key,
                            "EC",
                            "SHA256withECDSAinP1363Format");
            apple = new Access(jwt, "", now + 2700);
            return apple;
        } finally {
            MethodTiming.finish(started, NativePushTransport.class, "apple()");
        }
    }

    /** Signs a compact provider JWT using a private PKCS8 key. */
    private String sign(
            Map<String, ?> header,
            Map<String, ?> claims,
            String pem,
            String keyAlgorithm,
            String signatureAlgorithm)
            throws Exception {
        final long started =
                MethodTiming.start(
                        NativePushTransport.class,
                        "sign(Map<String,?>,Map<String,?>,String,String,String)");
        try {
            var url = Base64.getUrlEncoder().withoutPadding();
            String content =
                    url.encodeToString(json.writeValueAsBytes(header))
                            + "."
                            + url.encodeToString(json.writeValueAsBytes(claims));
            byte[] bytes =
                    Base64.getDecoder()
                            .decode(
                                    pem.replace("-----BEGIN PRIVATE KEY-----", "")
                                            .replace("-----END PRIVATE KEY-----", "")
                                            .replaceAll("\\s", ""));
            var privateKey =
                    KeyFactory.getInstance(keyAlgorithm)
                            .generatePrivate(new PKCS8EncodedKeySpec(bytes));
            var signature = Signature.getInstance(signatureAlgorithm);
            signature.initSign(privateKey);
            signature.update(content.getBytes(StandardCharsets.US_ASCII));
            return content + "." + url.encodeToString(signature.sign());
        } finally {
            MethodTiming.finish(
                    started,
                    NativePushTransport.class,
                    "sign(Map<String,?>,Map<String,?>,String,String,String)");
        }
    }
}
