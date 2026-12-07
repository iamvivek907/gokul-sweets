package in.gokulsweets.mobile.core;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/** Read-only connectivity check shared by the Staff and Rider DEV clients. */
final class EnvironmentProbe {
    private EnvironmentProbe() {}

    /**
     * Checks the public storefront configuration endpoint with bounded timeouts.
     *
     * @return whether the configured backend responded successfully without a redirect
     */
    static boolean isAvailable() {
        HttpURLConnection connection = null;
        try {
            URL endpoint = new URL(BuildConfig.API_ORIGIN + "/api/storefront/features");
            connection = (HttpURLConnection) endpoint.openConnection();
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(5_000);
            connection.setInstanceFollowRedirects(false);
            return connection.getResponseCode() == HttpURLConnection.HTTP_OK;
        } catch (IOException unavailable) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
