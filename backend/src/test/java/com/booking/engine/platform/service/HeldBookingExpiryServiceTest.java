package com.booking.engine.platform.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.booking.engine.entity.Booking;
import com.booking.engine.entity.BookingStatus;
import com.booking.engine.platform.repository.BookingRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class HeldBookingExpiryServiceTest {
    private final Instant now = Instant.parse("2026-03-01T12:00:00Z");
    private BookingRepository bookings;
    private StripePaymentService stripePayments;
    private HeldBookingExpiryService service;
    private Booking booking;

    @BeforeEach
    void setUp() {
        bookings = mock(BookingRepository.class);
        stripePayments = mock(StripePaymentService.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new HeldBookingExpiryService(bookings, stripePayments, new TransactionTemplate(transactionManager),
                Duration.ofMinutes(30), Clock.fixed(now, ZoneOffset.UTC));

        booking = new Booking();
        booking.setId(UUID.randomUUID());
        booking.setStatus(BookingStatus.HELD);
        booking.setStripePaymentIntentId("pi_123");
        when(bookings.findIdsByStatusAndCreatedAtBefore(BookingStatus.HELD, now.minus(Duration.ofMinutes(30))))
                .thenReturn(List.of(booking.getId()));
        when(bookings.findByIdForUpdate(booking.getId())).thenReturn(Optional.of(booking));
    }

    @Test
    void staleUnpaidBookingIsCancelledAfterItsPaymentIntentIsCancelled() {
        when(stripePayments.cancelUnpaidPaymentIntent("pi_123")).thenReturn(true);

        service.expireStaleHeldBookings();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        verify(bookings).save(booking);
    }

    @Test
    void bookingWhosePaymentCantBeCancelledIsLeftForTheWebhook() {
        when(stripePayments.cancelUnpaidPaymentIntent("pi_123")).thenReturn(false);

        service.expireStaleHeldBookings();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.HELD);
        verify(bookings, never()).save(any());
    }

    @Test
    void bookingSettledInTheMeantimeIsNotTouched() {
        booking.setStatus(BookingStatus.CONFIRMED);

        service.expireStaleHeldBookings();

        verify(stripePayments, never()).cancelUnpaidPaymentIntent(any());
        verify(bookings, never()).save(any());
    }

    @Test
    void oneFailingBookingDoesNotStopTheRest() {
        UUID broken = UUID.randomUUID();
        when(bookings.findIdsByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of(broken, booking.getId()));
        when(bookings.findByIdForUpdate(broken)).thenThrow(new IllegalStateException("db"));
        when(stripePayments.cancelUnpaidPaymentIntent("pi_123")).thenReturn(true);

        service.expireStaleHeldBookings();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }
}
