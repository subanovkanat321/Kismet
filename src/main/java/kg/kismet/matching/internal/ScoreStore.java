package kg.kismet.matching.internal;

import java.time.OffsetDateTime;
import java.util.Collection;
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

	/** Строка для записи: «для анкеты owner кандидат candidate подходит на percent». */
	public record Row(long owner, long candidate, int percent, int redFlags) {
	}

	/**
	 * Точечный пересчёт: строки дописываются к тому, что уже хранится. В чужой список строка попадает,
	 * только если проходит в его лучшие; списки, куда что-то попало, обрезаются до предела.
	 */
	public void merge(Collection<Row> rows, OffsetDateTime now) {
		repository.insert(rows, now, true);
	}

	/** Ночной пересчёт: прежнее стирается целиком, новое записывается. Списки приходят уже обрезанными. */
	public void replaceAll(Collection<Row> rows, OffsetDateTime now) {
		repository.deleteAll();
		repository.insert(rows, now, false);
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
