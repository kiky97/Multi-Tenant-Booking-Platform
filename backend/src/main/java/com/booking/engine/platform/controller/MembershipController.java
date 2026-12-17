package com.booking.engine.platform.controller;

import com.booking.engine.entity.AuditAction;
import com.booking.engine.entity.Membership;
import com.booking.engine.entity.MembershipRole;
import com.booking.engine.entity.Organization;
import com.booking.engine.entity.Staff;
import com.booking.engine.entity.User;
import com.booking.engine.platform.repository.MembershipRepository;
import com.booking.engine.platform.repository.StaffRepository;
import com.booking.engine.platform.repository.UserRepository;
import com.booking.engine.platform.security.MembershipGuard;
import com.booking.engine.platform.service.AuditLogService;
import jakarta.transaction.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Manages who belongs to an organization and at what {@link MembershipRole}. Inviting and
 * removing members is OWNER-only; anyone in the organization can see the team list. */
@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/memberships")
public class MembershipController {
    private final MembershipRepository memberships;
    private final UserRepository users;
    private final StaffRepository staff;
    private final MembershipGuard guard;
    private final AuditLogService auditLog;

    public MembershipController(MembershipRepository memberships, UserRepository users, StaffRepository staff,
            MembershipGuard guard, AuditLogService auditLog) {
        this.memberships = memberships;
        this.users = users;
        this.staff = staff;
        this.guard = guard;
        this.auditLog = auditLog;
    }

    @GetMapping
    public List<MembershipView> list(@PathVariable UUID organizationId) {
        guard.require(organizationId, MembershipRole.STAFF);
        return memberships.findAllByOrganizationId(organizationId).stream().map(this::membershipView).toList();
    }

    @PostMapping
    @Transactional
    public MembershipView invite(@PathVariable UUID organizationId, @Valid @RequestBody InviteRequest request) {
        Organization organization = guard.require(organizationId, MembershipRole.OWNER);
        User invitee = users.findByEmailIgnoreCase(request.email())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No account found for that email; ask them to register first"));
        if (memberships.existsByUserIdAndOrganizationId(invitee.getId(), organizationId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This user is already a member of the organization");
        }

        // Validate the staff link before writing anything, so a rejected link can't leave a
        // half-created membership behind.
        Staff member = null;
        if (request.staffId() != null) {
            member = staff.findById(request.staffId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff not found"));
            if (!member.getOrganization().getId().equals(organizationId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Staff does not belong to this organization");
            }
            if (member.getUser() != null && !member.getUser().getId().equals(invitee.getId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Staff is already linked to a different account");
            }
            // staff.user_id is unique: an account can back only one staff profile.
            Staff finalMember = member;
            staff.findByUserId(invitee.getId())
                    .filter(linked -> !linked.getId().equals(finalMember.getId()))
                    .ifPresent(linked -> {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "This account is already linked to another staff profile");
                    });
        }

        Membership membership = new Membership();
        membership.setUser(invitee);
        membership.setOrganization(organization);
        membership.setRole(request.role());
        memberships.save(membership);

        if (member != null) {
            member.setUser(invitee);
            staff.save(member);
        }

        auditLog.record(organization, guard.currentUserId(), AuditAction.MEMBERSHIP_INVITED, "MEMBERSHIP",
                membership.getId(), "invited " + invitee.getEmail() + " as " + request.role());
        return membershipView(membership);
    }

    @DeleteMapping("/{membershipId}")
    @Transactional
    public void remove(@PathVariable UUID organizationId, @PathVariable UUID membershipId) {
        Organization organization = guard.require(organizationId, MembershipRole.OWNER);
        Membership membership = memberships.findByIdAndOrganizationId(membershipId, organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Membership not found"));
        // Lock the owner rows first, so two owners removing each other at the same time are
        // serialized and can't both pass the "last owner" check.
        if (membership.getRole() == MembershipRole.OWNER
                && memberships.lockAllByOrganizationIdAndRole(organizationId, MembershipRole.OWNER).size() <= 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An organization must keep at least one owner");
        }
        memberships.delete(membership);
        // A removed member must no longer be tied to this organization's staff schedule.
        for (Staff linked : staff.findAllByOrganizationIdAndUserId(organizationId, membership.getUser().getId())) {
            linked.setUser(null);
            staff.save(linked);
        }
        auditLog.record(organization, guard.currentUserId(), AuditAction.MEMBERSHIP_REMOVED, "MEMBERSHIP",
                membershipId, "removed " + membership.getUser().getEmail() + " (" + membership.getRole() + ")");
    }

    private MembershipView membershipView(Membership membership) {
        return new MembershipView(membership.getId(), membership.getUser().getId(), membership.getUser().getEmail(),
                membership.getRole());
    }

    public record InviteRequest(@NotBlank @Email String email, @NotNull MembershipRole role, UUID staffId) {}
    public record MembershipView(UUID id, UUID userId, String email, MembershipRole role) {}
}
