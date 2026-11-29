package com.scottsdicegame.backend.api.validation;

import com.scottsdicegame.backend.api.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestTimeZoneTest {

    @Test
    void leavesMissingHeadersToTheSavedAccountPreference() {
        assertThat(RequestTimeZone.parse(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTC", "America/New_York", "Asia/Kathmandu", "Pacific/Kiritimati", "+05:30"})
    void acceptsValidTimeZones(String value) {
        assertThat(RequestTimeZone.parse(value)).isEqualTo(ZoneId.of(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "America/Not_A_Zone", "EST", "../../etc/timezone"})
    void rejectsInvalidHeadersInsteadOfSilentlyUsingADifferentDay(String value) {
        assertThatThrownBy(() -> RequestTimeZone.parse(value)).isInstanceOfSatisfying(ApiException.class, exception -> {
            assertThat(exception.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(exception.getCode()).isEqualTo("INVALID_TIME_ZONE");
        });
    }

    @Test
    void rejectsTimeZonesThatCannotFitTheStoredPreference() {
        assertThatThrownBy(() -> RequestTimeZone.parse("a".repeat(101))).isInstanceOf(ApiException.class);
    }
}
