package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/** Spatial schema opt-in is independent of branch rollout and regular Flyway history. */
@Component
public class RoadTopologySettings implements ApplicationRunner {
    private final JdbcConnectionDetails connection;
    private final boolean enabled;
    private final String routingUrl;
    private final String profile;
    private final String dataset;
    private final boolean verified;
    private volatile boolean ready;

    public RoadTopologySettings(
            JdbcConnectionDetails connection,
            @Value("${gokul.delivery.topology.enabled:false}") boolean enabled,
            @Value("${gokul.delivery.topology.valhalla-url:}") String routingUrl,
            @Value("${gokul.delivery.topology.costing:motor_scooter}") String profile,
            @Value("${gokul.delivery.topology.dataset:}") String dataset,
            @Value("${gokul.delivery.topology.profile-verified:false}") boolean verified) {
        this.connection = connection;
        this.enabled = enabled;
        this.routingUrl = routingUrl;
        this.profile = profile;
        this.dataset = dataset;
        this.verified = verified;
        if (!profile.equals("motorcycle") && !profile.equals("motor_scooter"))
            throw new IllegalArgumentException("Choose an explicit two-wheeler routing profile.");
        if (enabled && !routingUrl.isBlank() && dataset.isBlank())
            throw new IllegalArgumentException("Set the routing dataset revision.");
    }

    /** Bootstraps PostGIS only on databases explicitly provisioned for spatial delivery. */
    @Override
    public void run(ApplicationArguments args) {
        long started = MethodTiming.start(RoadTopologySettings.class, "run(ApplicationArguments)");
        try {
            if (!enabled) return;
            // Flyway needs its metadata and migration connections together. Use its own
            // connections so application pools with a single connection can still start.
            Flyway.configure()
                    .dataSource(
                            connection.getJdbcUrl(),
                            connection.getUsername(),
                            connection.getPassword())
                    .table("delivery_topology_schema_history")
                    .locations("classpath:db/topology")
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load()
                    .migrate();
            ready = true;
        } finally {
            MethodTiming.finish(started, RoadTopologySettings.class, "run(ApplicationArguments)");
        }
    }

    /** Returns whether the spatial schema has completed its migrations. */
    public boolean ready() {
        long started = MethodTiming.start(RoadTopologySettings.class, "ready()");
        try {
            return ready;
        } finally {
            MethodTiming.finish(started, RoadTopologySettings.class, "ready()");
        }
    }

    /** Returns whether the configured routing profile has passed operator verification. */
    public boolean verified() {
        long started = MethodTiming.start(RoadTopologySettings.class, "verified()");
        try {
            return verified && !routingUrl.isBlank();
        } finally {
            MethodTiming.finish(started, RoadTopologySettings.class, "verified()");
        }
    }

    /** Returns the server-to-server endpoint for the selected routing dataset. */
    public String routingUrl() {
        long started = MethodTiming.start(RoadTopologySettings.class, "routingUrl()");
        try {
            return routingUrl;
        } finally {
            MethodTiming.finish(started, RoadTopologySettings.class, "routingUrl()");
        }
    }

    /** Returns the configured two-wheeler costing profile. */
    public String costing() {
        long started = MethodTiming.start(RoadTopologySettings.class, "costing()");
        try {
            return profile;
        } finally {
            MethodTiming.finish(started, RoadTopologySettings.class, "costing()");
        }
    }

    /** Identifies the provider profile and data used for versioned coverage. */
    public String revision() {
        long started = MethodTiming.start(RoadTopologySettings.class, "revision()");
        try {
            return profile + "/" + dataset;
        } finally {
            MethodTiming.finish(started, RoadTopologySettings.class, "revision()");
        }
    }
}
