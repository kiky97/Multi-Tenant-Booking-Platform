package com.booking.engine.platform.service;

import com.booking.engine.entity.BookingStatus;
import com.booking.engine.platform.repository.AvailabilityRepository;
import com.booking.engine.platform.repository.BookingRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Business rules a requested booking window must satisfy before a hold or a booking is created:
 * it starts in the future, falls entirely inside one of the staff member's weekly availability
 * windows (in the organization's own timezone), and doesn't overlap a booking that still blocks
 * the slot.
 */
@Service
public class BookingSlotPolicy {
    public static final List<BookingStatus> BLOCKING_STATUSES = List.of(BookingStatus.HELD, BookingStatus.CONFIRMED);

    private final AvailabilityRepository availability;
    private final BookingRepository bookings;
    private final OrganizationCatalog organizations;
    private final Clock clock;

    @Autowired
    public BookingSlotPolicy(AvailabilityRepository availability, BookingRepository bookings,
            OrganizationCatalog organizations) {
        this(availability, bookings, organizations, Clock.systemUTC());
    }

    public BookingSlotPolicy(AvailabilityRepository availability, BookingRepository bookings,
            OrganizationCatalog organizations, Clock clock) {
        this.availability = availability;
        this.bookings = bookings;
        this.organizations = organizations;
        this.clock = clock;
    }

    public void validate(UUID organizationId, UUID staffId, Instant startTime, Instant endTime) {
        if (!startTime.isAfter(clock.instant())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startTime must be in the future");
        }
        ZoneId zone = ZoneId.of(organizations.summaryOf(organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"))
                .timezone());
        ZonedDateTime start = startTime.atZone(zone);
        ZonedDateTime end = endTime.atZone(zone);
        if (!start.toLocalDate().equals(end.toLocalDate())) {
            throw outsideAvailability();
        }
        LocalTime from = start.toLocalTime();
        LocalTime to = end.toLocalTime();
        boolean withinAvailability = availability.findAllByStaffIdAndDayOfWeek(staffId, start.getDayOfWeek()).stream()
                .anyMatch(slot -> !from.isBefore(slot.getStartTime()) && !to.isAfter(slot.getEndTime()));
        if (!withinAvailability) {
            throw outsideAvailability();
        }
        ensureNotAlreadyBooked(staffId, startTime, endTime);
    }

    public void ensureNotAlreadyBooked(UUID staffId, Instant startTime, Instant endTime) {
        if (bookings.existsByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
                staffId, BLOCKING_STATUSES, endTime, startTime)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Staff member is already booked for this time");
        }
    }

    private static ResponseStatusException outsideAvailability() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "The requested time is outside the staff member's availability");
    }
}
