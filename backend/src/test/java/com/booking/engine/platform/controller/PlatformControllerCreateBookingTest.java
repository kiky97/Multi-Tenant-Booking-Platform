package com.booking.engine.platform.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.booking.engine.entity.BookingStatus;
import com.booking.engine.entity.Customer;
import com.booking.engine.entity.Membership;
import com.booking.engine.entity.MembershipRole;
import com.booking.engine.entity.Organization;
import com.booking.engine.entity.Service;
import com.booking.engine.entity.Staff;
import com.booking.engine.entity.User;
import com.booking.engine.entity.UserRole;
import com.booking.engine.platform.repository.AuditLogRepository;
import com.booking.engine.platform.repository.AvailabilityRepository;
import com.booking.engine.platform.repository.BookingRepository;
import com.booking.engine.platform.repository.CustomerRepository;
import com.booking.engine.platform.repository.MembershipRepository;
import com.booking.engine.platform.repository.OrganizationRepository;
import com.booking.engine.platform.repository.PaymentRepository;
import com.booking.engine.platform.repository.ReviewRepository;
import com.booking.engine.platform.repository.ServiceRepository;
import com.booking.engine.platform.repository.StaffRepository;
import com.booking.engine.platform.repository.UserRepository;
import com.booking.engine.platform.security.MembershipGuard;
import com.booking.engine.platform.security.PlatformPrincipal;
import com.booking.engine.platform.service.AuditLogService;
import com.booking.engine.platform.service.AvailabilityCatalog;
import com.booking.engine.platform.service.BookingSlotPolicy;
import com.booking.engine.platform.service.BookingAnalyticsService;
import com.booking.engine.platform.service.OrganizationCatalog;
import com.booking.engine.platform.service.OrganizationServiceCatalog;
import com.booking.engine.platform.service.RedisBookingHoldService;
import com.booking.engine.platform.service.StripePaymentService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * Verifies that confirming a booking requires burning a valid Redis slot hold first: this is the
 * mechanism that actually prevents two concurrent customers from double-booking the same staff
 * member's time slot, so a stale/forged/missing hold token must never reach the database.
 */
class PlatformControllerCreateBookingTest {

    private OrganizationRepository organizations;
    private MembershipRepository memberships;
    private CustomerRepository customers;
    private StaffRepository staff;
    private ServiceRepository services;
    private BookingRepository bookings;
    private RedisBookingHoldService holds;
    private StripePaymentService stripePayments;
    private BookingSlotPolicy slotPolicy;
    private ReviewRepository reviews;
    private PlatformController controller;
    private UUID ownerId;
    private User customerUser;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID customerId = UUID.randomUUID();
    private final UUID staffId = UUID.randomUUID();
    private final UUID serviceId = UUID.randomUUID();
    private final Instant startTime = Instant.parse("2026-01-01T10:00:00Z");
    private final Instant endTime = startTime.plusSeconds(1800);

    @BeforeEach
    void setUp() {
        UserRepository users = mock(UserRepository.class);
        memberships = mock(MembershipRepository.class);
        customers = mock(CustomerRepository.class);
        organizations = mock(OrganizationRepository.class);
        services = mock(ServiceRepository.class);
        staff = mock(StaffRepository.class);
        AvailabilityRepository availability = mock(AvailabilityRepository.class);
        bookings = mock(BookingRepository.class);
        reviews = mock(ReviewRepository.class);
        OrganizationServiceCatalog serviceCatalog = mock(OrganizationServiceCatalog.class);
        AvailabilityCatalog availabilityCatalog = mock(AvailabilityCatalog.class);
        holds = mock(RedisBookingHoldService.class);
        stripePayments = mock(StripePaymentService.class);
        OrganizationCatalog organizationCatalog = mock(OrganizationCatalog.class);
        MembershipGuard guard = new MembershipGuard(organizationCatalog, organizations, memberships);
        BookingAnalyticsService analyticsService = mock(BookingAnalyticsService.class);
        PaymentRepository paymentRepository = mock(PaymentRepository.class);
        AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        slotPolicy = mock(BookingSlotPolicy.class);

        controller = new PlatformController(users, customers, organizations, services, staff,
                availability, bookings, reviews, memberships, serviceCatalog, availabilityCatalog, holds, guard,
                stripePayments, analyticsService, paymentRepository, auditLogRepository, auditLogService, slotPolicy);

        User owner = new User();
        owner.setId(UUID.randomUUID());
        ownerId = owner.getId();

        Organization organization = new Organization();
        organization.setId(organizationId);

        Membership membership = new Membership();
        membership.setUser(owner);
        membership.setOrganization(organization);
        membership.setRole(MembershipRole.OWNER);

        customerUser = new User();
        customerUser.setId(UUID.randomUUID());
        customerUser.setEmail("customer@example.com");

        Customer customer = new Customer();
        customer.setId(customerId);
        customer.setUser(customerUser);

        Staff staffMember = new Staff();
        staffMember.setId(staffId);
        staffMember.setOrganization(organization);

        Service service = new Service();
        service.setId(serviceId);
        service.setOrganization(organization);
        service.setDurationMinutes(30);
        service.setPrice(BigDecimal.TEN);

        when(organizationCatalog.summaryOf(organizationId))
                .thenReturn(Optional.of(new OrganizationCatalog.OrganizationSummary(organizationId, "Org", "Europe/Zurich")));
        when(organizations.getReferenceById(organizationId)).thenReturn(organization);
        when(memberships.findByUserIdAndOrganizationId(owner.getId(), organizationId)).thenReturn(Optional.of(membership));
        when(customers.findById(customerId)).thenReturn(Optional.of(customer));
        when(staff.findById(staffId)).thenReturn(Optional.of(staffMember));
        when(services.findById(serviceId)).thenReturn(Optional.of(service));
        when(bookings.existsByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
                eq(staffId), any(), eq(endTime), eq(startTime))).thenReturn(false);
        when(bookings.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(bookings.saveAndFlush(any())).thenAnswer(invocation -> {
            com.booking.engine.entity.Booking saved = invocation.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });
        when(customers.findByUserId(customerUser.getId())).thenReturn(Optional.of(customer));
        when(stripePayments.createPaymentIntentForBooking(any(BigDecimal.class), any(), any()))
                .thenReturn(new StripePaymentService.PaymentIntentSnapshot("pi_test", "pi_test_secret", "requires_payment_method"));

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new PlatformPrincipal(owner.getId(), UserRole.PROVIDER), null));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void bookingIsRejectedWhenTheHoldIsMissingOrExpired() {
        when(holds.consume("expired-token", organizationId, staffId, startTime, endTime, ownerId)).thenReturn(false);
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(customerId, staffId, serviceId, startTime, "expired-token");

        assertThatThrownBy(() -> controller.createBooking(organizationId, request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode().value())
                        .isEqualTo(409));

        verify(bookings, never()).saveAndFlush(any());
    }

    @Test
    void bookingSucceedsAndConsumesTheHoldWhenItIsValid() {
        when(holds.consume("valid-token", organizationId, staffId, startTime, endTime, ownerId)).thenReturn(true);
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(customerId, staffId, serviceId, startTime, "valid-token");

        PlatformController.BookingView view = controller.createBooking(organizationId, request);

        assertThat(view.status()).isEqualTo(BookingStatus.HELD);
        assertThat(view.staffId()).isEqualTo(staffId);
        assertThat(view.clientSecret()).isEqualTo("pi_test_secret");
        verify(holds).consume("valid-token", organizationId, staffId, startTime, endTime, ownerId);
        verify(stripePayments).createPaymentIntentForBooking(eq(BigDecimal.TEN), eq("customer@example.com"), any());
    }

    @Test
    void overlappingBookingRejectedByTheDatabaseBecomesAConflictWithoutAPaymentIntent() throws Exception {
        when(holds.consume("valid-token", organizationId, staffId, startTime, endTime, ownerId)).thenReturn(true);
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataIntegrityViolationException("overlap"))
                .when(bookings).saveAndFlush(any());
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(customerId, staffId, serviceId, startTime, "valid-token");

        assertThat(statusOf(() -> controller.createBooking(organizationId, request))).isEqualTo(409);
        verify(stripePayments, never()).createPaymentIntentForBooking(any(), any(), any());
    }

    @Test
    void slotPolicyViolationStopsTheBookingBeforeTheHoldIsBurned() {
        org.mockito.Mockito.doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "past"))
                .when(slotPolicy).validate(organizationId, staffId, startTime, endTime);
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(customerId, staffId, serviceId, startTime, "valid-token");

        assertThat(statusOf(() -> controller.createBooking(organizationId, request))).isEqualTo(400);
        verify(holds, never()).consume(any(), any(), any(), any(), any(), any());
    }

    @Test
    void staffBookingWithoutACustomerIdIsRejected() {
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(null, staffId, serviceId, startTime, "valid-token");

        assertThat(statusOf(() -> controller.createBooking(organizationId, request))).isEqualTo(400);
    }

    @Test
    void customerCanBookForThemselves() {
        actAs(customerUser.getId(), UserRole.CUSTOMER);
        when(holds.consume("valid-token", organizationId, staffId, startTime, endTime, customerUser.getId())).thenReturn(true);
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(null, staffId, serviceId, startTime, "valid-token");

        PlatformController.BookingView view = controller.createBooking(organizationId, request);

        assertThat(view.customerId()).isEqualTo(customerId);
    }

    @Test
    void customerCannotBookInSomeoneElsesName() {
        actAs(customerUser.getId(), UserRole.CUSTOMER);
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(UUID.randomUUID(), staffId, serviceId, startTime, "valid-token");

        assertThat(statusOf(() -> controller.createBooking(organizationId, request))).isEqualTo(403);
        verify(bookings, never()).saveAndFlush(any());
    }

    @Test
    void customerWithAConfirmedBookingCanReviewTheOrganization() {
        actAs(customerUser.getId(), UserRole.CUSTOMER);
        when(bookings.existsByOrganizationIdAndCustomerIdAndStatusIn(eq(organizationId), eq(customerId), any())).thenReturn(true);
        when(reviews.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        PlatformController.ReviewView view = controller.createReview(organizationId, new PlatformController.ReviewRequest(5, "great"));

        assertThat(view.customerId()).isEqualTo(customerId);
    }

    @Test
    void reviewWithoutABookingOrByStaffIsRejected() {
        assertThat(statusOf(() -> controller.createReview(organizationId, new PlatformController.ReviewRequest(5, "x"))))
                .isEqualTo(403);

        actAs(customerUser.getId(), UserRole.CUSTOMER);
        assertThat(statusOf(() -> controller.createReview(organizationId, new PlatformController.ReviewRequest(5, "x"))))
                .isEqualTo(403);
        verify(reviews, never()).save(any());
    }

    @Test
    void customerCanReadOnlyTheirOwnBooking() {
        com.booking.engine.entity.Booking booking = new com.booking.engine.entity.Booking();
        booking.setId(UUID.randomUUID());
        Customer owner = customers.findById(customerId).orElseThrow();
        booking.setCustomer(owner);
        Staff member = staff.findById(staffId).orElseThrow();
        booking.setStaff(member);
        booking.setService(services.findById(serviceId).orElseThrow());
        when(bookings.findById(booking.getId())).thenReturn(Optional.of(booking));

        actAs(customerUser.getId(), UserRole.CUSTOMER);
        assertThat(controller.myBooking(booking.getId()).id()).isEqualTo(booking.getId());

        actAs(UUID.randomUUID(), UserRole.CUSTOMER);
        assertThat(statusOf(() -> controller.myBooking(booking.getId()))).isEqualTo(404);
    }

    private static void actAs(UUID userId, UserRole role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new PlatformPrincipal(userId, role), null));
    }

    private static int statusOf(Runnable action) {
        try {
            action.run();
        } catch (ResponseStatusException exception) {
            return exception.getStatusCode().value();
        }
        throw new AssertionError("Expected ResponseStatusException");
    }

    @Test
    void bookingIsRejectedWhenCallerHasNoMembershipInTheOrganization() {
        when(memberships.findByUserIdAndOrganizationId(any(UUID.class), eq(organizationId))).thenReturn(Optional.empty());
        PlatformController.BookingRequest request =
                new PlatformController.BookingRequest(customerId, staffId, serviceId, startTime, "any-token");

        assertThatThrownBy(() -> controller.createBooking(organizationId, request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode().value())
                        .isEqualTo(403));

        verify(bookings, never()).save(any());
    }
}
