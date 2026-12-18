package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Base64;
import java.util.HexFormat;

/** Sign-in using a branch-approved, high-entropy device password. */
public record ApprovedDeviceLogin(String username, String password, String installation) {
    /** Token returned by both native sign-in endpoints. */
    public record Session(String token) {}

    /** Derives a distinct session token so a lost reply can be retried without rotating again. */
    public String sessionToken(String role) {
        final long started = MethodTiming.start(ApprovedDeviceLogin.class, "sessionToken(String)");
        try {
            if (username == null
                    || username.isBlank()
                    || username.length() > 100
                    || password == null
                    || !password.matches("[A-Za-z0-9_-]{43}")
                    || installation == null
                    || !installation.matches("[0-9a-f-]{36}")) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            byte[] digest =
                    HexFormat.of()
                            .parseHex(
                                    StaffSessionService.hash(
                                            "mobile-login:"
                                                    + role
                                                    + ":"
                                                    + password
                                                    + ":"
                                                    + installation));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } finally {
            MethodTiming.finish(started, ApprovedDeviceLogin.class, "sessionToken(String)");
        }
    }
}
