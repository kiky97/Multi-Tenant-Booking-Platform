package com.booking.engine.platform.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.booking.engine.entity.Availability;
import com.booking.engine.entity.Booking;
import com.booking.engine.entity.Organization;
import com.booking.engine.entity.Service;
import com.booking.engine.entity.Staff;
import com.booking.engine.platform.repository.AvailabilityRepository;
import com.booking.engine.platform.repository.BookingRepository;
import com.booking.engine.platform.repository.ServiceRepository;
import com.booking.engine.platform.repository.StaffRepository;
import com.booking.engine.platform.service.OrganizationCatalog;
import com.booking.engine.platform.service.OrganizationServiceCatalog;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class PublicCatalogControllerTest {
    private final UUID organizationId = UUID.randomUUID();
    private final LocalDate monday = LocalDate.parse("2026-03-02");
    private Staff member;
    private Service service;
    private BookingRepository bookings;
    private StaffRepository staff;
    private OrganizationServiceCatalog serviceCatalog;
    private PublicCatalogController controller;

    @BeforeEach
    void setUp() {
        Organization organization = new Organization();
        organization.setId(organizationId);
        member = new Staff();
        member.setId(UUID.randomUUID());
        member.setName("Ann");
        member.setOrganization(organization);
        service = new Service();
        service.setId(UUID.randomUUID());
        service.setOrganization(organization);
        service.setDurationMinutes(60);
        Availability window = new Availability();
        window.setDayOfWeek(DayOfWeek.MONDAY);
        window.setStartTime(LocalTime.of(9, 0));
        window.setEndTime(LocalTime.of(11, 0));

        OrganizationCatalog organizations = mock(OrganizationCatalog.class);
        when(organizations.summaryOf(organizationId)).thenReturn(
                Optional.of(new OrganizationCatalog.OrganizationSummary(organizationId, "Salon", "UTC")));
        serviceCatalog = mock(OrganizationServiceCatalog.class);
        ServiceRepository services = mock(ServiceRepository.class);
        when(services.findById(service.getId())).thenReturn(Optional.of(service));
        staff = mock(StaffRepository.class);
        when(staff.findById(member.getId())).thenReturn(Optional.of(member));
        AvailabilityRepository availability = mock(AvailabilityRepository.class);
        when(availability.findAllByStaffIdAndDayOfWeek(member.getId(), DayOfWeek.MONDAY)).thenReturn(List.of(window));
        bookings = mock(BookingRepository.class);
        controller = new PublicCatalogController(organizations, serviceCatalog, services, staff, availability, bookings,
                Clock.fixed(Instant.parse("2026-03-01T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void slotsSkipTimesThatOverlapAnExistingBooking() {
        Booking taken = new Booking();
        taken.setStartTime(Instant.parse("2026-03-02T09:30:00Z"));
        taken.setEndTime(Instant.parse("2026-03-02T10:00:00Z"));
        when(bookings.findAllByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
                eq(member.getId()), any(), any(), any())).thenReturn(List.of(taken));

        List<PublicCatalogController.SlotView> slots = controller.slots(organizationId, member.getId(), service.getId(), monday);

        // 60-minute service in 09:00-11:00 at 15-minute steps; only 10:00 avoids the 09:30-10:00 booking.
        assertThat(slots).extracting(PublicCatalogController.SlotView::startTime)
                .containsExactly(Instant.parse("2026-03-02T10:00:00Z"));
    }

    @Test
    void slotsAreEmptyOnADayWithoutAvailability() {
        assertThat(controller.slots(organizationId, member.getId(), service.getId(), monday.plusDays(1))).isEmpty();
    }

    @Test
    void staffAndServicesFromAnotherOrganizationAreNotFound() {
        assertThatThrownBy(() -> controller.slots(UUID.randomUUID(), member.getId(), service.getId(), monday))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void publicCatalogExposesOnlyStorefrontFields() {
        when(staff.findAllByOrganizationId(organizationId)).thenReturn(List.of(member));
        when(serviceCatalog.servicesFor(organizationId)).thenReturn(List.of(
                new OrganizationServiceCatalog.ServiceSummary(service.getId(), "Cut", 60, BigDecimal.TEN)));

        assertThat(controller.organization(organizationId).name()).isEqualTo("Salon");
        assertThat(controller.staff(organizationId)).containsExactly(new PublicCatalogController.StaffView(member.getId(), "Ann"));
        assertThat(controller.services(organizationId)).hasSize(1);
    }
}
