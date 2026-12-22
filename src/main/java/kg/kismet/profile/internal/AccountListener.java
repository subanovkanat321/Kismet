package kg.kismet.profile.internal;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import kg.kismet.identity.AccountDeleted;

/** Аккаунт удалён: вместе с ним уходят анкеты, которые держались только на нём. */
@Component
class AccountListener {

	private final ProfileRepository repository;

	private final ProfileService profiles;

	AccountListener(ProfileRepository repository, ProfileService profiles) {
		this.repository = repository;
		this.profiles = profiles;
	}

	@EventListener
	void on(AccountDeleted event) {
		// Свою анкету уже стёр отзыв согласия; проверяем на случай, если согласия не было
		repository.findByOwner(event.userId())
			.ifPresent(profile -> profiles.delete(event.userId(), profile.id(), "profile.deleted_with_account"));
		for (var profile : repository.findByRepresentative(event.userId())) {
			if (profile.ownerUserId() == null) {
				// Анкета родственника, которую человек так и не принял: кроме представителя, она никому не нужна
				profiles.delete(event.userId(), profile.id(), "profile.deleted_with_account");
			}
		}
		// Принятые анкеты принадлежат самим людям и остаются; связь с удалённым аккаунтом снимается
		repository.detachRepresentative(event.userId());
	}

}
