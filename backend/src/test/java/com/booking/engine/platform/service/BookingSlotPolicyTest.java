package com.booking.engine.platform.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.booking.engine.entity.Availability;
import com.booking.engine.platform.repository.AvailabilityRepository;
import com.booking.engine.platform.repository.BookingRepository;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class BookingSlotPolicyTest {
    private final UUID organizationId = UUID.randomUUID();
    private final UUID staffId = UUID.randomUUID();
    // 2026-03-02 is a Monday; Europe/Zurich is UTC+1 in March before DST.
    private final Instant now = Instant.parse("2026-03-01T12:00:00Z");
    private AvailabilityRepository availability;
    private BookingRepository bookings;
    private BookingSlotPolicy policy;

    @BeforeEach
    void setUp() {
        availability = mock(AvailabilityRepository.class);
        bookings = mock(BookingRepository.class);
        OrganizationCatalog organizations = mock(OrganizationCatalog.class);
        when(organizations.summaryOf(organizationId)).thenReturn(
                Optional.of(new OrganizationCatalog.OrganizationSummary(organizationId, "Org", "Europe/Zurich")));
        Availability monday = new Availability();
        monday.setDayOfWeek(DayOfWeek.MONDAY);
        monday.setStartTime(LocalTime.of(9, 0));
        monday.setEndTime(LocalTime.of(17, 0));
        when(availability.findAllByStaffIdAndDayOfWeek(staffId, DayOfWeek.MONDAY)).thenReturn(List.of(monday));
        policy = new BookingSlotPolicy(availability, bookings, organizations, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void acceptsAFutureSlotInsideAvailabilityInTheOrganizationsTimezone() {
        // 08:00Z = 09:00 Zurich.
        assertThatCode(() -> policy.validate(organizationId, staffId,
                Instant.parse("2026-03-02T08:00:00Z"), Instant.parse("2026-03-02T08:30:00Z")))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsSlotsInThePast() {
        assertThat(status(() -> policy.validate(organizationId, staffId,
                Instant.parse("2026-02-23T08:00:00Z"), Instant.parse("2026-02-23T08:30:00Z")))).isEqualTo(400);
    }

    @Test
    void rejectsSlotsOutsideAvailability() {
        // 07:30Z = 08:30 Zurich, before opening.
        assertThat(status(() -> policy.validate(organizationId, staffId,
                Instant.parse("2026-03-02T07:30:00Z"), Instant.parse("2026-03-02T08:00:00Z")))).isEqualTo(400);
        // 15:45Z-16:15Z = 16:45-17:15 Zurich, runs past closing.
        assertThat(status(() -> policy.validate(organizationId, staffId,
                Instant.parse("2026-03-02T15:45:00Z"), Instant.parse("2026-03-02T16:15:00Z")))).isEqualTo(400);
        // Tuesday has no availability at all.
        assertThat(status(() -> policy.validate(organizationId, staffId,
                Instant.parse("2026-03-03T08:00:00Z"), Instant.parse("2026-03-03T08:30:00Z")))).isEqualTo(400);
    }

    @Test
    void rejectsSlotsThatOverlapAnExistingBooking() {
        when(bookings.existsByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
                eq(staffId), any(), any(), any())).thenReturn(true);

        assertThat(status(() -> policy.validate(organizationId, staffId,
                Instant.parse("2026-03-02T08:00:00Z"), Instant.parse("2026-03-02T08:30:00Z")))).isEqualTo(409);
    }

    private static int status(Runnable action) {
        try {
            action.run();
        } catch (ResponseStatusException exception) {
            return exception.getStatusCode().value();
        }
        throw new AssertionError("Expected ResponseStatusException");
    }
}
