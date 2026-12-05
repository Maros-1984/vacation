package com.vranec.model.fischer;

import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.time.LocalDate;
import java.time.LocalTime;

@Value
@Builder
@Jacksonized
public class FlightDate {

    // "2027-07-17T12:40", or just "2027-07-17" while the flight schedule is not published yet.
    String from;

    public LocalDate getFromDate() {
        return LocalDate.parse(from.substring(0, 10));
    }

    public LocalTime getFromTime() {
        return from.length() > 10 ? LocalTime.parse(from.substring(11)) : null;
    }
}
