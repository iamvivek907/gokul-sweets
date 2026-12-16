package in.gokulsweets.mobile.core;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Checks only the public catalogue of published, signed Android releases. Never sends a device
 * credential to the website and never forces installation.
 */
public final class AndroidUpdates {
    private AndroidUpdates() {}

    public static boolean updateAvailable(int installedBuild) throws Exception {
        HttpURLConnection connection =
                (HttpURLConnection)
                        new URL(BuildConfig.APP_CATALOGUE + "/android-version").openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4000);
            connection.setRequestProperty("Accept", "application/json");
            if (connection.getResponseCode() != 200) return false;
            try (var stream = connection.getInputStream()) {
                var bytes = new ByteArrayOutputStream();
                var buffer = new byte[1024];
                for (int count; (count = stream.read(buffer)) != -1; ) {
                    if (bytes.size() + count > 8192) return false;
                    bytes.write(buffer, 0, count);
                }
                JSONObject release = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
                return release.optBoolean("available", false)
                        && release.optLong("build", -1) > installedBuild
                        && release.optLong("build", -1) <= 2_100_000_000;
            }
        } finally {
            connection.disconnect();
        }
    }
}
