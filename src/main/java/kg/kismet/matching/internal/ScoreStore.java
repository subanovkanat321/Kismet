package kg.kismet.matching.internal;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.stereotype.Component;

import kg.kismet.matching.Matching.Candidate;

/** Хранилище процентов для сервиса подбора. */
@Component
public class ScoreStore {

	private final ScoreRepository repository;

	ScoreStore(ScoreRepository repository) {
		this.repository = repository;
	}

	public void deleteAllOf(long profileId) {
		repository.deleteAllOf(profileId);
	}

	public void save(long owner, long candidate, int percent, int redFlags, OffsetDateTime now) {
		repository.save(owner, candidate, percent, redFlags, now);
	}

	public void prune() {
		repository.prune();
	}

	/** Сколько лучших кандидатов хранится у анкеты, не больше. */
	public int kept() {
		return repository.kept();
	}

	public int countFor(long owner) {
		return repository.countFor(owner);
	}

	public List<Candidate> listFor(long owner) {
		return repository.listFor(owner).stream().map(row -> new Candidate(row.candidateId(), row.percent())).toList();
	}

}
