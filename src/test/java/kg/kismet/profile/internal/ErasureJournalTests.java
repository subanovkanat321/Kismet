package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

/** Удалённая анкета не возвращается, даже если базу восстановили из копии, сделанной до удаления. */
@IntegrationTest
class ErasureJournalTests {

	@Autowired
	TestWorld world;

	@Autowired
	ErasureJournal journal;

	@Autowired
	ErasureReplay replay;

	@Autowired
	JdbcClient jdbc;

	/** Папка журнала в тестах — из {@code src/test/resources/config/application.yaml}. */
	private static final Path JOURNAL_FOLDER = Path.of("target/erasure-journal");

	@Test
	void deletedProfileIsErasedAgainAfterRestoreFromBackup() {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var createdAt = createdAt(id);
		assertThat(person.browser().delete("/api/v1/profiles/" + id)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(journal.read()).anyMatch(entry -> entry instanceof ErasureJournal.ProfileErased erased
				&& erased.profileId() == id && erased.createdAt().isEqual(createdAt));

		// «Восстановление из копии»: строка анкеты снова в базе
		restore(id, person.userId(), createdAt);
		assertThat(replay.replay()).isEqualTo(1);

		assertThat(exists(id)).isFalse();
		assertThat(replay.replay()).isZero();
	}

	/**
	 * Время записи строки берётся с часов приложения, как все времена в проекте. В тестах эти часы
	 * стоят на месте (пока тест их не переведёт), поэтому время в строке совпадает с ними до секунды.
	 */
	@Test
	void journalLineIsStampedByApplicationClock() throws Exception {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		assertThat(person.browser().delete("/api/v1/profiles/" + id)).hasStatus(HttpStatus.NO_CONTENT);

		var line = journalLines().stream().filter(row -> row.startsWith(id + ";")).findFirst().orElseThrow();
		var writtenAt = OffsetDateTime.parse(line.substring(line.lastIndexOf(';') + 1));
		assertThat(writtenAt.toInstant()).isEqualTo(clock.instant());
	}

	/**
	 * Строки журнала как они лежат в файле. Имя файла в тестах случайное и известно только самому
	 * журналу, поэтому читаем всю его папку: номера анкет в одном прогоне не повторяются.
	 */
	private List<String> journalLines() throws IOException {
		var lines = new ArrayList<String>();
		try (var files = Files.list(JOURNAL_FOLDER)) {
			for (var file : files.toList()) {
				lines.addAll(Files.readAllLines(file));
			}
		}
		return lines;
	}

	/** После восстановления номера выдаются заново: тот же номер может достаться другому человеку. */
	@Test
	void anotherProfileWithTheSameNumberIsLeftAlone() {
		var person = world.withFilledProfile(Sex.MALE, 2);
		long id = world.profileOf(person);
		var createdAt = createdAt(id);
		assertThat(person.browser().delete("/api/v1/profiles/" + id)).hasStatus(HttpStatus.NO_CONTENT);

		restore(id, person.userId(), createdAt.plusSeconds(5));

		assertThat(replay.replay()).isZero();
		assertThat(exists(id)).isTrue();
		jdbc.sql("delete from profiles where id = :id").param("id", id).update();
	}

	/** Удалённый аккаунт: телефон и пароль не возвращаются вместе с резервной копией. */
	@Test
	void deletedAccountIsErasedAgainAfterRestoreFromBackup() {
		var person = world.withFilledProfile(Sex.MALE, 2);
		var before = jdbc.sql("select phone_sealed, phone_index, password_hash from users where id = :id")
			.param("id", person.userId())
			.query((rs, n) -> new Object[] { rs.getString(1), rs.getBytes(2), rs.getString(3) })
			.single();
		assertThat(person.browser().post("/api/v1/auth/account/delete", "{\"password\":\"" + TestWorld.PASSWORD + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(journal.read()).anyMatch(entry -> entry instanceof ErasureJournal.AccountErased erased
				&& erased.userId() == person.userId());
		assertThat(replay.replay()).isZero();

		// «Восстановление из копии»: в строке аккаунта снова телефон и пароль
		jdbc.sql("update users set phone_sealed = :sealed, phone_index = :index, password_hash = :hash, status = 'ACTIVE' where id = :id")
			.param("sealed", before[0])
			.param("index", before[1])
			.param("hash", before[2])
			.param("id", person.userId())
			.update();
		assertThat(replay.replay()).isEqualTo(1);

		assertThat(jdbc.sql("select phone_sealed || '|' || password_hash || '|' || status from users where id = :id")
			.param("id", person.userId())
			.query(String.class)
			.single()).isEqualTo("||DELETED");
		assertThat(world.browser()
			.post("/api/v1/auth/login", "{\"phone\":\"" + person.phone() + "\",\"password\":\"" + TestWorld.PASSWORD + "\"}"))
			.hasStatus(HttpStatus.UNAUTHORIZED);
	}

	/**
	 * Отозванное согласие: данные по нему не возвращаются с резервной копией. Согласие, которое
	 * человек дал заново уже после отзыва, остаётся.
	 */
	@Test
	void withdrawnConsentIsWithdrawnAgainAfterRestoreButLaterConsentStays() {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		assertThat(person.browser().put("/api/v1/consents/HEALTH", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().put("/api/v1/profiles/" + id, TestWorld.fullProfileJson(Sex.FEMALE).replace("\"healthNote\":null", "\"healthNote\":\"Астма\"")))
			.hasStatusOk();
		var given = jdbc.sql("select given_at from consents where user_id = :user and purpose = 'HEALTH'")
			.param("user", person.userId())
			.query(OffsetDateTime.class)
			.single();
		clock.advance(java.time.Duration.ofHours(1));
		assertThat(person.browser().delete("/api/v1/consents/HEALTH")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(replay.replay()).isZero();

		// «Восстановление из копии», сделанной до отзыва: согласие снова действует, запись о здоровье на месте
		jdbc.sql("update consents set withdrawn_at = null where user_id = :user and purpose = 'HEALTH'").param("user", person.userId()).update();
		jdbc.sql("update profiles set health_sealed = 'returned-with-backup' where id = :id").param("id", id).update();
		assertThat(replay.replay()).isEqualTo(1);

		assertThat(jdbc.sql("select count(*) from consents where user_id = :user and purpose = 'HEALTH' and withdrawn_at is null")
			.param("user", person.userId())
			.query(Integer.class)
			.single()).isZero();
		assertThat(jdbc.sql("select count(*) from profiles where id = :id and health_sealed is null").param("id", id).query(Integer.class).single())
			.isEqualTo(1);
		assertThat(given).isNotNull();

		// Человек дал согласие заново, уже после отзыва: его повтор журнала не трогает
		clock.advance(java.time.Duration.ofHours(1));
		assertThat(person.browser().put("/api/v1/consents/HEALTH", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(replay.replay()).isZero();
		assertThat(jdbc.sql("select count(*) from consents where user_id = :user and purpose = 'HEALTH' and withdrawn_at is null")
			.param("user", person.userId())
			.query(Integer.class)
			.single()).isEqualTo(1);
	}

	@Autowired
	kg.kismet.MutableClock clock;

	private OffsetDateTime createdAt(long id) {
		return jdbc.sql("select created_at from profiles where id = :id").param("id", id).query(OffsetDateTime.class).single();
	}

	private void restore(long id, long owner, OffsetDateTime createdAt) {
		jdbc.sql("insert into profiles (id, owner_user_id, created_at, name) overriding system value values (:id, :owner, :at, 'Имя')")
			.param("id", id)
			.param("owner", owner)
			.param("at", createdAt)
			.update();
	}

	private boolean exists(long id) {
		return jdbc.sql("select count(*) from profiles where id = :id").param("id", id).query(Integer.class).single() > 0;
	}

}
