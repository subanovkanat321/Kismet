package kg.kismet.matching.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.matching.Matching.Candidate;

/**
 * Запись результатов подбора. Каждый тест работает в транзакции и откатывает её: таблица общая для
 * всех тестов, а номера анкет здесь выдуманные.
 */
@IntegrationTest
class ScoreStoreTests {

	/** Выдуманные номера анкет — далеко от настоящих. */
	private static final long FAKE = 9_000_000_000L;

	/** Сколько строк пишется в большом тесте: больше двух пачек по тысяче и ещё неполная. */
	private static final int OWNERS = 500;

	@Autowired
	ScoreStore scores;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	MutableClock clock;

	/** Строк больше, чем помещается в одну команду: ни одна не теряется и не задваивается на стыке пачек. */
	@Test
	void manyRowsAreWrittenInBatchesWithoutLossOrDuplicates() {
		var rows = new ArrayList<ScoreStore.Row>();
		for (int owner = 0; owner < OWNERS; owner++) {
			for (int candidate = 0; candidate < 5; candidate++) {
				rows.add(new ScoreStore.Row(FAKE + owner, FAKE + 1_000_000 + candidate, 50 + candidate, candidate));
			}
		}
		transactions.executeWithoutResult(tx -> {
			scores.replaceAll(rows, now());

			assertThat(jdbc.sql("select count(*) from match_scores").query(Long.class).single()).isEqualTo(rows.size());
			// Лучшие первыми, все пять на месте — и у первой анкеты, и у последней (она в неполной пачке)
			for (long owner : new long[] { FAKE, FAKE + OWNERS - 1 }) {
				assertThat(scores.listFor(owner)).extracting(Candidate::percent).containsExactly(54, 53, 52, 51, 50);
			}

			// Дописать по одной строке в каждый список — как точечный пересчёт одной анкеты
			var one = new ArrayList<ScoreStore.Row>();
			for (int owner = 0; owner < OWNERS; owner++) {
				one.add(new ScoreStore.Row(FAKE + owner, FAKE + 2_000_000, 99, 0));
			}
			scores.merge(one, now());
			assertThat(jdbc.sql("select count(*) from match_scores").query(Long.class).single())
				.isEqualTo(rows.size() + OWNERS);
			assertThat(scores.listFor(FAKE + OWNERS - 1).getFirst()).isEqualTo(new Candidate(FAKE + 2_000_000, 99));
			tx.setRollbackOnly();
		});
	}

	/**
	 * В полный список новая строка попадает, только если она не хуже худшей; при равном проценте место
	 * достаётся анкете с меньшим номером — так же, как при показе.
	 */
	@Test
	void fullListTakesOnlyRowsThatAreNotWorseThanItsWorst() {
		long owner = FAKE + 5_000_000;
		int kept = scores.kept();
		transactions.executeWithoutResult(tx -> {
			var full = new ArrayList<ScoreStore.Row>();
			for (int i = 0; i < kept; i++) {
				full.add(new ScoreStore.Row(owner, FAKE + 900 + i, 50 + 10 * i, 0));
			}
			scores.merge(full, now());
			assertThat(scores.countFor(owner)).isEqualTo(kept);

			scores.merge(List.of(
					// хуже худшего — не нужна
					new ScoreStore.Row(owner, FAKE + 1, 40, 0),
					// лучше худшего — вытесняет его
					new ScoreStore.Row(owner, FAKE + 2, 55, 0)), now());
			assertThat(scores.countFor(owner)).isEqualTo(kept);
			assertThat(scores.listFor(owner)).extracting(Candidate::profileId).contains(FAKE + 2).doesNotContain(FAKE + 1, FAKE + 900);

			// Тот же процент, что у нынешнего худшего (55, анкета FAKE + 2), но номер меньше — занимает его место
			scores.merge(List.of(new ScoreStore.Row(owner, FAKE + 1, 55, 0)), now());
			assertThat(scores.listFor(owner)).extracting(Candidate::profileId).contains(FAKE + 1).doesNotContain(FAKE + 2);
			// Тот же процент, но номер больше — остаётся за списком
			scores.merge(List.of(new ScoreStore.Row(owner, FAKE + 3, 55, 0)), now());
			assertThat(scores.listFor(owner)).extracting(Candidate::profileId).contains(FAKE + 1).doesNotContain(FAKE + 3);
			assertThat(scores.countFor(owner)).isEqualTo(kept);
			tx.setRollbackOnly();
		});
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock);
	}

}
