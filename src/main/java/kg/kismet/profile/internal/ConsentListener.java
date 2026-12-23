package kg.kismet.profile.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import kg.kismet.consent.ConsentWithdrawn;
import kg.kismet.identity.Accounts;
import kg.kismet.profile.ProfileChanged;
import kg.kismet.profile.ProfileStatus;

import org.springframework.context.ApplicationEventPublisher;

/**
 * Отзыв согласия стирает данные сразу, в той же транзакции, что и сам отзыв (обычный
 * синхронный обработчик, а не отложенное событие): «согласие отозвано, а данные ещё лежат»
 * не бывает даже на секунду.
 */
@Component
class ConsentListener {

	private final ProfileRepository repository;

	private final ProfileService profiles;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final ErasureJournal journal;

	private final Accounts accounts;

	ConsentListener(ProfileRepository repository, ProfileService profiles, ApplicationEventPublisher events, Clock clock,
			ErasureJournal journal, Accounts accounts) {
		this.journal = journal;
		this.accounts = accounts;
		this.repository = repository;
		this.profiles = profiles;
		this.events = events;
		this.clock = clock;
	}

	@EventListener
	void on(ConsentWithdrawn event) {
		// Чтобы данные по отозванному согласию не вернулись, если базу восстановят из старой копии
		accounts.createdAt(event.userId())
			.ifPresent(createdAt -> journal.recordAfterCommit(new ErasureJournal.ConsentWithdrawal(event.userId(), createdAt,
					event.purpose(), OffsetDateTime.now(clock))));
		var profile = repository.findByOwner(event.userId()).orElse(null);
		if (profile == null) {
			return;
		}
		switch (event.purpose()) {
			case HEALTH -> repository.clearHealth(event.userId());
			case RELIGION -> {
				// Без ответов о религии тест неполный: анкета уходит из подбора обратно в черновик
				repository.clearPartnerReligion(event.userId());
				repository.changeStatus(profile.id(), List.of(ProfileStatus.SUBMITTED, ProfileStatus.APPROVED),
						ProfileStatus.DRAFT, null, OffsetDateTime.now(clock));
				events.publishEvent(new ProfileChanged(profile.id()));
			}
			case PROFILE -> profiles.delete(event.userId(), profile.id(), "profile.deleted_on_withdrawal");
			case PHOTO -> {
				// Сами фото стирает модуль media; анкета без фото в подборе не участвует
				repository.changeStatus(profile.id(), List.of(ProfileStatus.SUBMITTED, ProfileStatus.APPROVED),
						ProfileStatus.DRAFT, null, OffsetDateTime.now(clock));
				events.publishEvent(new ProfileChanged(profile.id()));
			}
		}
	}

}
