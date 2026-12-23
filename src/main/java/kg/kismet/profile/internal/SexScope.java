package kg.kismet.profile.internal;

import org.springframework.stereotype.Component;

import kg.kismet.identity.ManagerScope;
import kg.kismet.shared.CurrentUser;

/** Менеджер работает с аккаунтом участника, если ведёт анкеты его пола. Нет анкеты — только главный (это решает вызывающий). */
@Component
class SexScope implements ManagerScope {

	private final ProfileRepository repository;

	SexScope(ProfileRepository repository) {
		this.repository = repository;
	}

	@Override
	public boolean covers(CurrentUser manager, long userId) {
		return repository.findByOwner(userId).filter(profile -> manager.manages(profile.sex())).isPresent();
	}

}
