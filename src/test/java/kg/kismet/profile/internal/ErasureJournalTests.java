package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;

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

	@Test
	void deletedProfileIsErasedAgainAfterRestoreFromBackup() {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var createdAt = createdAt(id);
		assertThat(person.browser().delete("/api/v1/profiles/" + id)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(journal.read()).anyMatch(entry -> entry.profileId() == id && entry.createdAt().isEqual(createdAt));

		// «Восстановление из копии»: строка анкеты снова в базе
		restore(id, person.userId(), createdAt);
		assertThat(replay.replay()).isEqualTo(1);

		assertThat(exists(id)).isFalse();
		assertThat(replay.replay()).isZero();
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
