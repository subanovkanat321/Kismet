package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Панель менеджера: коды приглашения и (только главный) другие менеджеры. */
@RestController
@RequestMapping("/api/admin/v1")
class StaffController {

	private final InviteRepository invites;

	private final RegistrationService registration;

	private final UserRepository users;

	private final AuditLog audit;

	private final Clock clock;

	private final Duration inviteValidFor;

	StaffController(InviteRepository invites, RegistrationService registration, UserRepository users, AuditLog audit,
			Clock clock, @Value("${kismet.invites.valid-for}") Duration inviteValidFor) {
		this.invites = invites;
		this.registration = registration;
		this.users = users;
		this.audit = audit;
		this.clock = clock;
		this.inviteValidFor = inviteValidFor;
	}

	record ManagerRequest(@NotBlank String phone, @NotNull @Size(min = 10, max = 100) String password,
			@NotNull Sex managesSex) {
	}

	record Created(long id) {
	}

	record StaffMember(long id, Role role, Sex managesSex, boolean totpConfirmed, boolean active) {
	}

	@PostMapping("/invites")
	@ResponseStatus(HttpStatus.CREATED)
	InviteRepository.Invite createInvite(@AuthenticationPrincipal CurrentUser user) {
		var now = OffsetDateTime.now(clock);
		var code = invites.create(user.id(), now, now.plus(inviteValidFor));
		audit.record(user.id(), "invite.created", "invite", null);
		return new InviteRepository.Invite(code, now, now.plus(inviteValidFor), false);
	}

	@GetMapping("/invites")
	List<InviteRepository.Invite> myInvites(@AuthenticationPrincipal CurrentUser user) {
		return invites.createdBy(user.id());
	}

	@PostMapping("/managers")
	@ResponseStatus(HttpStatus.CREATED)
	@PreAuthorize("hasRole('CHIEF_MANAGER')")
	Created createManager(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody ManagerRequest body) {
		return new Created(registration.createStaff(user.id(), Role.MANAGER, body.phone(), body.password(),
				body.managesSex()));
	}

	@GetMapping("/managers")
	@PreAuthorize("hasRole('CHIEF_MANAGER')")
	List<StaffMember> managers() {
		return users.findStaff()
			.stream()
			.map(row -> new StaffMember(row.id(), row.role(), row.managesSex(), row.totpConfirmed(), row.active()))
			.toList();
	}

}
