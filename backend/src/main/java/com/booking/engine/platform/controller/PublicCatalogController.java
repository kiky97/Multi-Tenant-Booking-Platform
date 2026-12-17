package com.booking.engine.platform.controller;

import com.booking.engine.entity.Availability;
import com.booking.engine.entity.Booking;
import com.booking.engine.entity.Service;
import com.booking.engine.entity.Staff;
import com.booking.engine.platform.repository.AvailabilityRepository;
import com.booking.engine.platform.repository.BookingRepository;
import com.booking.engine.platform.repository.ServiceRepository;
import com.booking.engine.platform.repository.StaffRepository;
import com.booking.engine.platform.service.BookingSlotPolicy;
import com.booking.engine.platform.service.OrganizationCatalog;
import com.booking.engine.platform.service.OrganizationServiceCatalog;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Unauthenticated, read-only storefront API for an organization's public website: who it is,
 * what it offers, who works there, and which slots are still free. Exposes nothing about
 * customers, bookings or members — free slots are computed server-side so booking details never
 * leave the server.
 */
@RestController
@RequestMapping("/api/v1/public/organizations/{organizationId}")
public class PublicCatalogController {
    private static final Duration SLOT_STEP = Duration.ofMinutes(15);

    private final OrganizationCatalog organizations;
    private final OrganizationServiceCatalog serviceCatalog;
    private final ServiceRepository services;
    private final StaffRepository staff;
    private final AvailabilityRepository availability;
    private final BookingRepository bookings;
    private final Clock clock;

    @Autowired
    public PublicCatalogController(OrganizationCatalog organizations, OrganizationServiceCatalog serviceCatalog,
            ServiceRepository services, StaffRepository staff, AvailabilityRepository availability,
            BookingRepository bookings) {
        this(organizations, serviceCatalog, services, staff, availability, bookings, Clock.systemUTC());
    }

    PublicCatalogController(OrganizationCatalog organizations, OrganizationServiceCatalog serviceCatalog,
            ServiceRepository services, StaffRepository staff, AvailabilityRepository availability,
            BookingRepository bookings, Clock clock) {
        this.organizations = organizations;
        this.serviceCatalog = serviceCatalog;
        this.services = services;
        this.staff = staff;
        this.availability = availability;
        this.bookings = bookings;
        this.clock = clock;
    }

    @GetMapping
    public OrganizationView organization(@PathVariable UUID organizationId) {
        OrganizationCatalog.OrganizationSummary summary = summary(organizationId);
        return new OrganizationView(summary.id(), summary.name(), summary.timezone());
    }

    @GetMapping("/services")
    public List<ServiceView> services(@PathVariable UUID organizationId) {
        summary(organizationId);
        return serviceCatalog.servicesFor(organizationId).stream()
                .map(service -> new ServiceView(service.id(), service.name(), service.durationMinutes(), service.price()))
                .toList();
    }

    @GetMapping("/staff")
    public List<StaffView> staff(@PathVariable UUID organizationId) {
        summary(organizationId);
        return staff.findAllByOrganizationId(organizationId).stream()
                .map(member -> new StaffView(member.getId(), member.getName()))
                .toList();
    }

    /** Free start times for {@code serviceId} with {@code staffId} on {@code date} (in the
     * organization's timezone): inside the staff member's availability, in the future, and not
     * overlapping a HELD or CONFIRMED booking. */
    @GetMapping("/slots")
    public List<SlotView> slots(@PathVariable UUID organizationId, @RequestParam UUID staffId,
            @RequestParam UUID serviceId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        ZoneId zone = ZoneId.of(summary(organizationId).timezone());
        Staff member = staff.findById(staffId).filter(s -> s.getOrganization().getId().equals(organizationId))
                .orElseThrow(() -> notFound("Staff"));
        Service service = services.findById(serviceId).filter(s -> s.getOrganization().getId().equals(organizationId))
                .orElseThrow(() -> notFound("Service"));
        Duration duration = Duration.ofMinutes(service.getDurationMinutes());

        Instant dayStart = date.atStartOfDay(zone).toInstant();
        Instant dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant();
        List<Booking> taken = bookings.findAllByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
                member.getId(), BookingSlotPolicy.BLOCKING_STATUSES, dayEnd, dayStart);
        Instant now = clock.instant();

        List<SlotView> slots = new ArrayList<>();
        List<Availability> windows = new ArrayList<>(
                availability.findAllByStaffIdAndDayOfWeek(member.getId(), date.getDayOfWeek()));
        windows.sort(Comparator.comparing(Availability::getStartTime));
        for (Availability window : windows) {
            LocalDateTime windowEnd = date.atTime(window.getEndTime());
            for (LocalDateTime start = date.atTime(window.getStartTime());
                    !start.plus(duration).isAfter(windowEnd); start = start.plus(SLOT_STEP)) {
                Instant slotStart = start.atZone(zone).toInstant();
                Instant slotEnd = slotStart.plus(duration);
                boolean free = slotStart.isAfter(now) && taken.stream().noneMatch(booking ->
                        booking.getStartTime().isBefore(slotEnd) && booking.getEndTime().isAfter(slotStart));
                if (free) slots.add(new SlotView(slotStart, slotEnd));
            }
        }
        return slots;
    }

    private OrganizationCatalog.OrganizationSummary summary(UUID organizationId) {
        return organizations.summaryOf(organizationId).orElseThrow(() -> notFound("Organization"));
    }

    private static ResponseStatusException notFound(String name) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, name + " not found");
    }

    public record OrganizationView(UUID id, String name, String timezone) { }
    public record ServiceView(UUID id, String name, Integer durationMinutes, BigDecimal price) { }
    public record StaffView(UUID id, String name) { }
    public record SlotView(Instant startTime, Instant endTime) { }
}
