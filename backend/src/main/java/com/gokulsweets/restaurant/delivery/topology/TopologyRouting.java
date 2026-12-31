package com.gokulsweets.restaurant.delivery.topology;

import java.util.Map;
import java.util.Optional;

/** Two-wheeler isochrones and directional route observations from one configured dataset. */
public interface TopologyRouting {
    /** Longitude and latitude in WGS84. */
    record Point(double latitude, double longitude) {}

    /** A directional estimate in seconds and metres. */
    record Ride(double seconds, double metres) {}

    /** Returns cumulative contours keyed by travel minutes. */
    Map<Integer, String> contours(Point origin);

    /** Estimates the ride from the branch or pickup to the destination. */
    Optional<Ride> route(Point from, Point to);

    /** Estimates a customer delivery with a bounded unmapped doorstep allowance. */
    Optional<Ride> deliveryRoute(Point from, Point to);
}
