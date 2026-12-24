package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.springframework.boot.test.context.TestComponent;

import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Для тестов: создаёт менеджера и код приглашения. */
@TestComponent
public class StaffFixture {

	public record Staff(long id, String email, String password) {
	}

	private final RegistrationService registration;

	private final InviteRepository invites;

	private final Clock clock;

	StaffFixture(RegistrationService registration, InviteRepository invites, Clock clock) {
		this.registration = registration;
		this.invites = invites;
		this.clock = clock;
	}

	public Staff create(Role role, Sex managesSex, String email, String password) {
		long id = registration.createStaff(null, role, email, password, managesSex);
		return new Staff(id, email, password);
	}

	public String invite(long createdBy) {
		var now = OffsetDateTime.now(clock);
		return invites.create(createdBy, now, now.plusDays(30));
	}

	/** Код приглашения, срок которого уже вышел. */
	public String expiredInvite(long createdBy) {
		var now = OffsetDateTime.now(clock);
		return invites.create(createdBy, now.minusDays(31), now.minusDays(1));
	}

}
