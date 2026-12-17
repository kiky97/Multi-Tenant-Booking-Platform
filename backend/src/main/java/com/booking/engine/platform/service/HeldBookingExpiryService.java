package com.booking.engine.platform.service;

import com.booking.engine.entity.Booking;
import com.booking.engine.entity.BookingStatus;
import com.booking.engine.platform.repository.BookingRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Releases slots whose payment was never completed. A booking stays HELD (and keeps blocking the
 * staff member's time) until Stripe reports a result; without this job an abandoned checkout would
 * block the slot forever. The PaymentIntent is cancelled at Stripe first, so the customer can no
 * longer pay for a booking that has been released; if it has already been paid (or is still
 * processing) the booking is left for the webhook to settle.
 */
@Service
public class HeldBookingExpiryService {
    private static final Logger log = LoggerFactory.getLogger(HeldBookingExpiryService.class);

    private final BookingRepository bookings;
    private final StripePaymentService stripePayments;
    private final TransactionTemplate transactions;
    private final Duration heldTtl;
    private final Clock clock;

    @Autowired
    public HeldBookingExpiryService(BookingRepository bookings, StripePaymentService stripePayments,
            PlatformTransactionManager transactionManager,
            @Value("${app.booking.held-ttl-minutes:30}") long heldTtlMinutes) {
        this(bookings, stripePayments, new TransactionTemplate(transactionManager), Duration.ofMinutes(heldTtlMinutes), Clock.systemUTC());
    }

    HeldBookingExpiryService(BookingRepository bookings, StripePaymentService stripePayments,
            TransactionTemplate transactions, Duration heldTtl, Clock clock) {
        this.bookings = bookings;
        this.stripePayments = stripePayments;
        this.transactions = transactions;
        this.heldTtl = heldTtl;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.booking.held-expiry-check-interval-ms:60000}")
    public void expireStaleHeldBookings() {
        Instant cutoff = clock.instant().minus(heldTtl);
        for (UUID bookingId : bookings.findIdsByStatusAndCreatedAtBefore(BookingStatus.HELD, cutoff)) {
            try {
                transactions.executeWithoutResult(status -> expire(bookingId));
            } catch (RuntimeException exception) {
                log.warn("event=held_booking_expiry_failed bookingId={} reason={}",
                        bookingId, exception.getClass().getSimpleName());
            }
        }
    }

    void expire(UUID bookingId) {
        Booking booking = bookings.findByIdForUpdate(bookingId).orElse(null);
        if (booking == null || booking.getStatus() != BookingStatus.HELD) return;
        String paymentIntentId = booking.getStripePaymentIntentId();
        if (paymentIntentId != null && !stripePayments.cancelUnpaidPaymentIntent(paymentIntentId)) return;
        booking.setStatus(BookingStatus.CANCELLED);
        bookings.save(booking);
        log.info("event=held_booking_expired bookingId={}", bookingId);
    }
}
