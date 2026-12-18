package com.booking.engine.platform.repository;

import com.booking.engine.entity.Booking;
import com.booking.engine.entity.BookingStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BookingRepository extends JpaRepository<Booking, UUID> {
    List<Booking> findAllByOrganizationIdOrderByStartTime(UUID organizationId);
    List<Booking> findAllByOrganizationIdAndStaffIdOrderByStartTime(UUID organizationId, UUID staffId);
    boolean existsByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
            UUID staffId, List<BookingStatus> statuses, Instant endTime, Instant startTime);
    List<Booking> findAllByStaffIdAndStatusInAndStartTimeLessThanAndEndTimeGreaterThan(
            UUID staffId, List<BookingStatus> statuses, Instant endTime, Instant startTime);
    boolean existsByOrganizationIdAndCustomerIdAndStatusIn(
            UUID organizationId, UUID customerId, List<BookingStatus> statuses);
    Optional<Booking> findByStripePaymentIntentId(String stripePaymentIntentId);

    /** Row-locks the booking so concurrent webhook deliveries (and the expiry job) for the same
     * PaymentIntent are applied one at a time instead of both seeing HELD. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.stripePaymentIntentId = :paymentIntentId")
    Optional<Booking> findByStripePaymentIntentIdForUpdate(@Param("paymentIntentId") String paymentIntentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") UUID id);

    @Query("select b.id from Booking b where b.status = :status and b.createdAt < :cutoff")
    List<UUID> findIdsByStatusAndCreatedAtBefore(@Param("status") BookingStatus status, @Param("cutoff") Instant cutoff);
}
