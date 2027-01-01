package com.gokulsweets.restaurant.delivery.topology;

import java.util.Map;
import java.util.Optional;

/** Two-wheeler isochrones and directional route observations from one configured dataset. */
public interface TopologyRouting {
    /** Longitude and latitude in WGS84. */
    record Point(double latitude, double longitude) {}

    /** A directional estimate in seconds and metres. */
    record Ride(double seconds, double metres) {}

    /** A verified ride, a known inaccessible pin, or an inconclusive provider response. */
    record RouteAttempt(Optional<Ride> ride, boolean unreachable, boolean merchantAccessFailed) {
        /** Preserves the ordinary provider and customer-pin outcomes. */
        public RouteAttempt(Optional<Ride> ride, boolean unreachable) {
            this(ride, unreachable, false);
        }
    }

    /** Returns cumulative contours keyed by travel minutes. */
    Map<Integer, String> contours(Point origin);

    /** Estimates the ride from the branch or pickup to the destination. */
    Optional<Ride> route(Point from, Point to);

    /** Checks a customer destination and distinguishes unreachable pins from provider failures. */
    RouteAttempt deliveryRoute(Point from, Point to);
}
