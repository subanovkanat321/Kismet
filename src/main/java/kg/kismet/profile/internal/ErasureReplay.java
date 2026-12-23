package kg.kismet.profile.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.consent.Consents;
import kg.kismet.identity.Accounts;
import kg.kismet.profile.internal.ErasureJournal.AccountErased;
import kg.kismet.profile.internal.ErasureJournal.ConsentWithdrawal;
import kg.kismet.profile.internal.ErasureJournal.Entry;
import kg.kismet.profile.internal.ErasureJournal.ProfileErased;
import kg.kismet.shared.Failures;

/**
 * При старте стирает то, что человек уже стирал, но что вернулось с резервной копией базы:
 * удалённые анкеты и аккаунты, данные по отозванным согласиям.
 */
@Component
class ErasureReplay {

	private static final Logger log = LoggerFactory.getLogger(ErasureReplay.class);

	private final ErasureJournal journal;

	private final ProfileRepository repository;

	private final ProfileService profiles;

	private final Accounts accounts;

	private final Consents consents;

	private final TransactionTemplate transactions;

	ErasureReplay(ErasureJournal journal, ProfileRepository repository, ProfileService profiles, Accounts accounts,
			Consents consents, TransactionTemplate transactions) {
		this.journal = journal;
		this.repository = repository;
		this.profiles = profiles;
		this.accounts = accounts;
		this.consents = consents;
		this.transactions = transactions;
	}

	@EventListener(ApplicationReadyEvent.class)
	void onStart() {
		int erased = replay();
		if (erased > 0) {
			log.warn("По журналу удалений заново стёрто записей: {}. Похоже, база восстановлена из копии", erased);
		}
	}

	/** @return сколько удалений пришлось повторить */
	int replay() {
		int erased = 0;
		for (var entry : journal.read()) {
			// Каждая запись — в своей транзакции: сбой на одной не мешает остальным
			try {
				if (Boolean.TRUE.equals(transactions.execute(status -> again(entry)))) {
					erased++;
				}
			}
			catch (RuntimeException e) {
				// Без текста ошибки: это ошибка базы, в ней бывают данные строки
				log.error("Запись журнала удалений не повторена: {}: {}", entry.getClass().getSimpleName(), Failures.describe(e));
			}
		}
		return erased;
	}

	private boolean again(Entry entry) {
		return switch (entry) {
			case ProfileErased profile -> {
				boolean returned = repository.existsCreatedAt(profile.profileId(), profile.createdAt());
				if (returned) {
					profiles.delete(null, profile.profileId(), "profile.erased_again");
				}
				yield returned;
			}
			case AccountErased account -> accounts.eraseAgain(account.userId(), account.createdAt());
			case ConsentWithdrawal consent -> accounts.createdAt(consent.userId())
				.filter(consent.userCreatedAt()::isEqual)
				.isPresent() && consents.withdrawAgain(consent.userId(), consent.purpose(), consent.withdrawnAt());
		};
	}

}
