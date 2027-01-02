package com.gokulsweets.restaurant.staff.notification;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.UUID;

/** Test-only access to the package-private provider contract. */
public final class RiderPushTestTransport {
    public static NativePushTransport invalid(String token, UUID offer, Runnable renew) {
        var transport = mock(NativePushTransport.class);
        when(transport.configured("ANDROID")).thenReturn(true);
        when(transport.sendRider(eq("ANDROID"), eq(token), eq(offer.toString()), anyLong()))
                .thenAnswer(
                        invocation -> {
                            renew.run();
                            return NativePushTransport.Result.INVALID;
                        });
        return transport;
    }

    public static void currentInvalid(NativePushTransport transport, String token, UUID offer) {
        doReturn(NativePushTransport.Result.INVALID)
                .when(transport)
                .sendRider(eq("ANDROID"), eq(token), eq(offer.toString()), anyLong());
    }
}
