package in.gokulsweets.mobile.core;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Calls versioned endpoints without redirecting, caching or logging credentials. */
public final class PrivateApi {
    private PrivateApi() {}

    /** Preserves the server status for callers that need to distinguish expiry from network loss. */
    public static final class Rejected extends IOException {
        public final int status;

        Rejected(int status) {
            super("Request failed (" + status + ")");
            this.status = status;
        }
    }

    /** Sends a bounded HTTPS request and parses a response with no persistent cache. */
    public static JSONObject request(String path, String method, String token, JSONObject body, String key)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(
                BuildConfig.API_ORIGIN + "/api/mobile/v1/" + path).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(5_000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (key != null) connection.setRequestProperty("Idempotency-Key", key);
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                try (var stream = connection.getOutputStream()) {
                    stream.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new Rejected(status);
            if (status == 202 || status == 204) return new JSONObject();
            try (InputStream response = connection.getInputStream()) {
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int count; (count = response.read(buffer)) != -1; ) {
                    if (result.size() + count > 128 * 1024) throw new IOException("Response too large");
                    result.write(buffer, 0, count);
                }
                return new JSONObject(result.toString(StandardCharsets.UTF_8.name()));
            }
        } finally {
            connection.disconnect();
        }
    }
}
