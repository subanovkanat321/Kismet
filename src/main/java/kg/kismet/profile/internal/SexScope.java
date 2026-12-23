package kg.kismet.profile.internal;

import org.springframework.stereotype.Component;

import kg.kismet.identity.ManagerScope;
import kg.kismet.shared.CurrentUser;

/** Менеджер работает с аккаунтом участника, если ведёт анкеты его пола. Нет анкеты или пола — только главный. */
@Component
class SexScope implements ManagerScope {

	private final ProfileRepository repository;

	SexScope(ProfileRepository repository) {
		this.repository = repository;
	}

	@Override
	public boolean covers(CurrentUser manager, long userId) {
		return manager.managesSex() != null && repository.findByOwner(userId)
			.filter(profile -> profile.sex() == manager.managesSex())
			.isPresent();
	}

}
