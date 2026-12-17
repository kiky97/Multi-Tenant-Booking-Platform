package com.booking.engine.platform.security;

import com.booking.engine.entity.Membership;
import com.booking.engine.entity.MembershipRole;
import com.booking.engine.entity.Organization;
import com.booking.engine.platform.repository.MembershipRepository;
import com.booking.engine.platform.repository.OrganizationRepository;
import com.booking.engine.platform.service.OrganizationCatalog;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Resolves the caller's per-organization {@link Membership} and enforces a minimum
 * {@link MembershipRole}. This is the single source of truth for "can the current user do X in
 * organization Y" — replaces the old provider-ownership check now that an organization can have
 * more than one member with different privilege levels.
 */
@Component
public class MembershipGuard {
    private final OrganizationCatalog organizationCatalog;
    private final OrganizationRepository organizations;
    private final MembershipRepository memberships;

    public MembershipGuard(OrganizationCatalog organizationCatalog, OrganizationRepository organizations,
            MembershipRepository memberships) {
        this.organizationCatalog = organizationCatalog;
        this.organizations = organizations;
        this.memberships = memberships;
    }

    public Organization require(UUID organizationId, MembershipRole minimumRole) {
        requireExisting(organizationId);
        Membership membership = memberships.findByUserIdAndOrganizationId(currentUserId(), organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Not a member of this organization"));
        if (!membership.getRole().satisfies(minimumRole)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, minimumRole + " role or higher is required");
        }
        return organizations.getReferenceById(organizationId);
    }

    /** Checks that the organization exists without requiring the caller to be a member of it (for
     * customer-facing actions). Reads through the cache; the returned entity is a zero-query JPA
     * proxy, not a second lookup. */
    public Organization requireExisting(UUID organizationId) {
        organizationCatalog.summaryOf(organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"));
        return organizations.getReferenceById(organizationId);
    }

    /** True when the caller is a member of the organization with at least {@code minimumRole}. */
    public boolean hasRole(UUID organizationId, MembershipRole minimumRole) {
        return memberships.findByUserIdAndOrganizationId(currentUserId(), organizationId)
                .map(membership -> membership.getRole().satisfies(minimumRole))
                .orElse(false);
    }

    public UUID currentUserId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        Object principal = authentication == null ? null : authentication.getPrincipal();
        if (!(principal instanceof PlatformPrincipal platformPrincipal)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required");
        }
        return platformPrincipal.userId();
    }
}
