package com.booking.engine.platform.repository;

import com.booking.engine.entity.Membership;
import com.booking.engine.entity.MembershipRole;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MembershipRepository extends JpaRepository<Membership, UUID> {
    Optional<Membership> findByUserIdAndOrganizationId(UUID userId, UUID organizationId);
    Optional<Membership> findByIdAndOrganizationId(UUID id, UUID organizationId);
    List<Membership> findAllByOrganizationId(UUID organizationId);
    long countByOrganizationIdAndRole(UUID organizationId, MembershipRole role);
    boolean existsByUserIdAndOrganizationId(UUID userId, UUID organizationId);

    /** Locks the organization's owner rows so two owners removing each other concurrently can't
     * both pass the "keep at least one owner" check. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Membership m where m.organization.id = :organizationId and m.role = :role")
    List<Membership> lockAllByOrganizationIdAndRole(@Param("organizationId") UUID organizationId,
            @Param("role") MembershipRole role);
}
