package kg.kismet.pairing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;

/**
 * Обновление базы, в которой уже есть пары прежнего устройства — когда обоим звонил менеджер.
 * Остальные тесты проходят миграции на пустой базе и таких строк не видят. Здесь отдельная схема
 * доводится до версии 20, в неё кладутся пары в прежних стадиях, и применяются остальные миграции.
 */
@IntegrationTest
class PairUpgradeTests {

	@Autowired
	DataSource dataSource;

	@Autowired
	JdbcClient jdbc;

	@Test
	void pairsOfOldDesignSurviveUpgrade() {
		var schema = "upgrade_" + Long.toHexString(System.nanoTime());
		try {
			migrate(schema, "20");
			var heard = OffsetDateTime.parse("2026-11-03T10:00:00+06:00");
			var heardLater = OffsetDateTime.parse("2026-11-05T12:30:00+06:00");
			// Менеджер девушек услышал о давлении: дело ждёт главного менеджера
			long hers = oldPair(schema, 1, "ESCALATED", null, null);
			event(schema, hers, "CALL_FEMALE_PRESSURE", heard);
			// Сначала давление услышали у девушки, главный менеджер вернул пару, потом — у парня
			long his = oldPair(schema, 2, "ESCALATED", null, null);
			event(schema, his, "CALL_FEMALE_PRESSURE", heard);
			event(schema, his, "ESCALATION_RESUMED", heard.plusHours(3));
			event(schema, his, "CALL_MALE_PRESSURE", heardLater);
			// В истории не осталось, с чьей стороны было давление
			long unknown = oldPair(schema, 3, "ESCALATED", null, null);
			// Обычные пары: менеджеры ещё звонили; одна — на паузе «не дозвонились»
			long calling = oldPair(schema, 4, "CALLING", "THINKING", "YES");
			long paused = oldPair(schema, 5, "PAUSED", "YES", null);
			// Телефоны уже переданы; когда-то в этой паре тоже разбирали давление
			long introduced = oldPair(schema, 6, "INTRODUCED", "YES", "YES");
			event(schema, introduced, "CALL_FEMALE_PRESSURE", heard);
			long closed = oldPair(schema, 7, "CLOSED", null, null);
			event(schema, closed, "CALL_MALE_PRESSURE", heard);
			// До того как услышать о давлении, менеджеры по нескольку раз не дозванивались
			for (long pairId : new long[] { hers, his, unknown, calling }) {
				jdbc.sql("update " + schema + ".pairs set male_attempts = 2, female_attempts = 1 where id = :id").param("id", pairId).update();
			}

			migrate(schema, null);

			// Дела о давлении дошли до главного менеджера: у каждого есть сторона и время того звонка
			assertThat(row(schema, hers)).containsEntry("stage", "ESCALATED").containsEntry("male_pressure_at", null);
			assertThat(instant(row(schema, hers).get("female_pressure_at"))).isEqualTo(heard.toInstant());
			assertThat(row(schema, his)).containsEntry("stage", "ESCALATED").containsEntry("female_pressure_at", null);
			assertThat(instant(row(schema, his).get("male_pressure_at"))).isEqualTo(heardLater.toInstant());
			assertThat(row(schema, unknown)).containsEntry("stage", "ESCALATED").containsEntry("male_pressure_at", null);
			assertThat(row(schema, unknown).get("female_pressure_at")).isNotNull();
			// Счёт «не дозвонились» у человека, чьё дело ушло главному менеджеру, начинается с нуля; счёт
			// второго человека и счёт в обычной паре не тронуты
			assertThat(row(schema, hers)).containsEntry("female_attempts", 0).containsEntry("male_attempts", 2);
			assertThat(row(schema, his)).containsEntry("male_attempts", 0).containsEntry("female_attempts", 1);
			assertThat(row(schema, unknown)).containsEntry("female_attempts", 0).containsEntry("male_attempts", 2);
			assertThat(row(schema, calling)).containsEntry("male_attempts", 2).containsEntry("female_attempts", 1);
			// Остальным парам отметка о давлении не приписана
			for (long pairId : new long[] { calling, paused, introduced, closed }) {
				assertThat(row(schema, pairId)).as("пара %s", pairId)
					.containsEntry("male_pressure_at", null)
					.containsEntry("female_pressure_at", null);
			}
			// Пары, где менеджеры ещё звонили, теперь решают сами. «Подумаю» записывал менеджер — согласием
			// самого человека это не было; его «да» остаётся
			assertThat(row(schema, calling)).containsEntry("stage", "MUTUAL")
				.containsEntry("male_consent", null)
				.containsEntry("female_consent", "YES");
			assertThat(row(schema, paused)).containsEntry("stage", "MUTUAL").containsEntry("male_consent", "YES");
			assertThat(row(schema, introduced)).containsEntry("stage", "INTRODUCED");
			assertThat(row(schema, closed)).containsEntry("stage", "CLOSED");
			// Всем, кто ещё решает, срок дан заново: прежний срок звонка мог давно пройти
			for (long pairId : new long[] { hers, his, unknown, calling, paused }) {
				assertThat(instant(row(schema, pairId).get("decide_by"))).as("пара %s", pairId)
					.isAfter(OffsetDateTime.now().plusDays(13).toInstant());
			}
		}
		finally {
			// Схему создал этот тест, имя — только из цифр и латинских букв
			jdbc.sql("drop schema if exists " + schema + " cascade").update();
		}
	}

	private void migrate(String schema, String target) {
		var settings = Flyway.configure().dataSource(dataSource).schemas(schema).locations("classpath:db/migration");
		if (target != null) {
			settings.target(target);
		}
		settings.load().migrate();
	}

	/** Пара в том виде, в каком она хранилась до версии 21: срок звонка менеджера давно прошёл. */
	private long oldPair(String schema, long number, String stage, String maleConsent, String femaleConsent) {
		return jdbc.sql("insert into " + schema + """
				.pairs (male_profile_id, female_profile_id, stage, created_at, call_due_at, introduced_at, male_consent, female_consent)
				values (:male, :female, :stage, :created, :due, :introduced, :maleConsent, :femaleConsent) returning id""")
			.param("male", 1000 + number)
			.param("female", 2000 + number)
			.param("stage", stage)
			.param("created", OffsetDateTime.parse("2026-11-01T09:00:00+06:00"))
			.param("due", OffsetDateTime.parse("2026-11-02T09:00:00+06:00"))
			.param("introduced", stage.equals("INTRODUCED") ? OffsetDateTime.parse("2026-11-04T09:00:00+06:00") : null)
			.param("maleConsent", maleConsent)
			.param("femaleConsent", femaleConsent)
			.query(Long.class)
			.single();
	}

	private void event(String schema, long pairId, String type, OffsetDateTime at) {
		jdbc.sql("insert into " + schema + ".pair_events (pair_id, type, created_at) values (:pair, :type, :at)")
			.param("pair", pairId)
			.param("type", type)
			.param("at", at)
			.update();
	}

	private Map<String, Object> row(String schema, long pairId) {
		return jdbc.sql("select * from " + schema + ".pairs where id = :id").param("id", pairId).query().singleRow();
	}

	private static java.time.Instant instant(Object value) {
		return value instanceof java.sql.Timestamp timestamp ? timestamp.toInstant() : ((OffsetDateTime) value).toInstant();
	}

}
