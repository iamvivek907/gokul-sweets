package com.gokulsweets.restaurant.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Properties;

class MobileDeviceDefaultsTest {
    private static final String STAFF = "gokul.staff-device-sessions.enabled";
    private static final String RIDER = "gokul.rider-devices.enabled";
    private static final String SECURE_STAFF = "gokul.features.secure-staff-sessions";

    @Test
    void approvedMobileDeviceEnrollmentDefaultsOnOnlyForDev() throws IOException {
        var dev = config(Map.of("GOKUL_DEPLOYMENT_ENVIRONMENT", "DEV"));
        assertThat(dev.getRequiredProperty(STAFF, Boolean.class)).isTrue();
        assertThat(dev.getRequiredProperty(RIDER, Boolean.class)).isTrue();
        assertThat(dev.getRequiredProperty(SECURE_STAFF, Boolean.class)).isTrue();

        for (var overrides :
                List.<Map<String, Object>>of(
                        Map.of("GOKUL_DEPLOYMENT_ENVIRONMENT", "PROD"),
                        Map.of(),
                        Map.of("GOKUL_DEPLOYMENT_ENVIRONMENT", "UNKNOWN"))) {
            var environment = config(overrides);
            assertThat(environment.getRequiredProperty(STAFF, Boolean.class)).isFalse();
            assertThat(environment.getRequiredProperty(RIDER, Boolean.class)).isFalse();
        }
    }

    @Test
    void explicitSettingsOverrideTheEnvironmentDefaultsIndependently() throws IOException {
        var dev =
                config(
                        Map.of(
                                "GOKUL_DEPLOYMENT_ENVIRONMENT",
                                "DEV",
                                "GOKUL_STAFF_DEVICE_SESSIONS_ENABLED",
                                "false"));
        assertThat(dev.getRequiredProperty(STAFF, Boolean.class)).isFalse();
        assertThat(dev.getRequiredProperty(RIDER, Boolean.class)).isTrue();

        var prod =
                config(
                        Map.of(
                                "GOKUL_DEPLOYMENT_ENVIRONMENT",
                                "PROD",
                                "GOKUL_RIDER_DEVICES_ENABLED",
                                "true"));
        assertThat(prod.getRequiredProperty(STAFF, Boolean.class)).isFalse();
        assertThat(prod.getRequiredProperty(RIDER, Boolean.class)).isTrue();
    }

    private PropertySourcesPropertyResolver config(Map<String, Object> overrides)
            throws IOException {
        var properties = new Properties();
        try (var stream = getClass().getResourceAsStream("/application.properties")) {
            assertThat(stream).isNotNull();
            properties.load(stream);
        }
        var sources = new MutablePropertySources();
        sources.addFirst(new MapPropertySource("overrides", overrides));
        sources.addLast(new PropertiesPropertySource("application", properties));
        return new PropertySourcesPropertyResolver(sources);
    }
}
