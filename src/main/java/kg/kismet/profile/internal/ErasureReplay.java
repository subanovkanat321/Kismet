package kg.kismet.profile.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** При старте стирает анкеты, которые человек уже удалял, но которые вернулись с резервной копией. */
@Component
class ErasureReplay {

	private static final Logger log = LoggerFactory.getLogger(ErasureReplay.class);

	private final ErasureJournal journal;

	private final ProfileRepository repository;

	private final ProfileService profiles;

	private final TransactionTemplate transactions;

	ErasureReplay(ErasureJournal journal, ProfileRepository repository, ProfileService profiles,
			TransactionTemplate transactions) {
		this.journal = journal;
		this.repository = repository;
		this.profiles = profiles;
		this.transactions = transactions;
	}

	@EventListener(ApplicationReadyEvent.class)
	void onStart() {
		int erased = replay();
		if (erased > 0) {
			log.warn("По журналу удалений заново стёрто анкет: {}. Похоже, база восстановлена из копии", erased);
		}
	}

	/** @return сколько анкет стёрто заново */
	int replay() {
		int erased = 0;
		for (var entry : journal.read()) {
			if (repository.existsCreatedAt(entry.profileId(), entry.createdAt())) {
				transactions.executeWithoutResult(status -> profiles.delete(null, entry.profileId(), "profile.erased_again"));
				erased++;
			}
		}
		return erased;
	}

}
