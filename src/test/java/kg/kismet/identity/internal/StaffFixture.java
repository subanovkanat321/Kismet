package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.springframework.boot.test.context.TestComponent;

import kg.kismet.shared.DataProtection;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Для тестов: создаёт менеджера с уже настроенным вторым шагом входа и код приглашения. */
@TestComponent
public class StaffFixture {

	public record Staff(long id, String phone, String password, String totpSecret) {
	}

	private final RegistrationService registration;

	private final UserRepository users;

	private final InviteRepository invites;

	private final DataProtection protection;

	private final Clock clock;

	StaffFixture(RegistrationService registration, UserRepository users, InviteRepository invites,
			DataProtection protection, Clock clock) {
		this.registration = registration;
		this.users = users;
		this.invites = invites;
		this.protection = protection;
		this.clock = clock;
	}

	public Staff create(Role role, Sex managesSex, String phone, String password) {
		long id = registration.createStaff(null, role, phone, password, managesSex);
		var secret = Totp.newSecret();
		users.setTotp(id, protection.seal(secret, UserRepository.totpContext(id)), true);
		return new Staff(id, phone, password, secret);
	}

	public String totpCode(Staff staff) {
		return Totp.code(staff.totpSecret(), clock.instant().getEpochSecond() / 30);
	}

	public String invite(long createdBy) {
		var now = OffsetDateTime.now(clock);
		return invites.create(createdBy, now, now.plusDays(30));
	}

}
