package com.scottsdicegame.backend.api.validation;

import com.scottsdicegame.backend.api.exception.ApiException;
import org.springframework.http.HttpStatus;

import java.time.DateTimeException;
import java.time.ZoneId;

public final class RequestTimeZone {

    public static final String HEADER = "X-Time-Zone";

    // An omitted header uses the account's saved zone; new accounts default to UTC.
    public static ZoneId parse(String value) {
        if (value == null) return null;
        try {
            if (value.length() > 100) throw new DateTimeException("Time zone is too long.");
            return ZoneId.of(value);
        } catch (DateTimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_ZONE",
                    "X-Time-Zone must contain a valid time zone, such as America/New_York.");
        }
    }

    private RequestTimeZone() {
    }
}
