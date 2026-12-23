package kg.kismet.profile.internal;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import kg.kismet.identity.AccountDeleted;
import kg.kismet.identity.Accounts;

/** Аккаунт удалён: вместе с ним уходят анкеты, которые держались только на нём. */
@Component
class AccountListener {

	private final ProfileRepository repository;

	private final ProfileService profiles;

	private final ErasureJournal journal;

	private final Accounts accounts;

	AccountListener(ProfileRepository repository, ProfileService profiles, ErasureJournal journal, Accounts accounts) {
		this.journal = journal;
		this.accounts = accounts;
		this.repository = repository;
		this.profiles = profiles;
	}

	@EventListener
	void on(AccountDeleted event) {
		// Чтобы телефон и пароль не вернулись, если базу восстановят из старой копии
		accounts.createdAt(event.userId())
			.ifPresent(createdAt -> journal.recordAfterCommit(new ErasureJournal.AccountErased(event.userId(), createdAt)));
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
