package com.gokulsweets.restaurant.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WorkforceOtpProviderTest {
    @ParameterizedTest
    @CsvSource({
        "Invalid CAPTCHA token, captcha",
        "Invisible verification is enabled, invisible-verification",
        "Invalid authkey for widget, authentication",
        "Invalid Widget ID, widget",
        "Rate limit exceeded, rate-limit",
        "SMS template rejected, template",
        "Sensitive provider text 123456, provider-rejected"
    })
    void diagnosticNeverReturnsProviderText(String message, String category) {
        assertThat(WorkforceOtpProvider.failureCategory(message)).isEqualTo(category);
    }
}
