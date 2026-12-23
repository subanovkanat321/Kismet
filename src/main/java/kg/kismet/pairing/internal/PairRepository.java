package kg.kismet.pairing.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.pairing.PairStage;
import kg.kismet.shared.Sex;

@Repository
public class PairRepository {

	/** Состояние одной стороны пары. */
	public record SideState(String consent, int attempts, OffsetDateTime nextCallAt, String companionSealed, String met) {
	}

	public record Pair(long id, long maleProfileId, long femaleProfileId, PairStage stage, OffsetDateTime createdAt,
			OffsetDateTime callDueAt, OffsetDateTime pausedUntil, boolean resumedAfterPause, OffsetDateTime introducedAt,
			OffsetDateTime followup7At, OffsetDateTime followup30At, String closedReason, SideState male,
			SideState female) {

		public long other(long profileId) {
			return profileId == maleProfileId ? femaleProfileId : maleProfileId;
		}

		public long profile(Sex side) {
			return side == Sex.MALE ? maleProfileId : femaleProfileId;
		}

		public SideState state(Sex side) {
			return side == Sex.MALE ? male : female;
		}

		public Sex sideOf(long profileId) {
			return profileId == maleProfileId ? Sex.MALE : Sex.FEMALE;
		}

	}

	private final JdbcClient jdbc;

	PairRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	long insert(long maleProfileId, long femaleProfileId, OffsetDateTime now, OffsetDateTime callDueAt) {
		return jdbc.sql("""
				insert into pairs (male_profile_id, female_profile_id, stage, created_at, call_due_at)
				values (:male, :female, 'CALLING', :now, :due) returning id""")
			.param("male", maleProfileId)
			.param("female", femaleProfileId)
			.param("now", now)
			.param("due", callDueAt)
			.query(Long.class)
			.single();
	}

	public Optional<Pair> find(long id) {
		return jdbc.sql("select * from pairs where id = :id").param("id", id).query(PairRepository::pair).optional();
	}

	/** С блокировкой строки: два менеджера не запишут два звонка одновременно. */
	Optional<Pair> findForUpdate(long id) {
		return jdbc.sql("select * from pairs where id = :id for update").param("id", id).query(PairRepository::pair).optional();
	}

	public Optional<Pair> findBetween(long profileA, long profileB) {
		return jdbc.sql("""
				select * from pairs where (male_profile_id = :a and female_profile_id = :b)
				   or (male_profile_id = :b and female_profile_id = :a)""")
			.param("a", profileA)
			.param("b", profileB)
			.query(PairRepository::pair)
			.optional();
	}

	public List<Pair> findOf(long profileId) {
		return jdbc.sql("select * from pairs where male_profile_id = :id or female_profile_id = :id order by id desc")
			.param("id", profileId)
			.query(PairRepository::pair)
			.list();
	}

	/**
	 * Пары, где менеджеру есть что делать: звонки, проверка через 7 и 30 дней, дела главного.
	 * Пары на паузе и знакомства, где оба звонка «как дела» уже сделаны, сюда не попадают: дел по ним
	 * нет, а копятся такие пары всё время работы сервиса. Условие повторяет частичный индекс
	 * pairs_tasks_idx (миграция V17) — менять их нужно вместе.
	 */
	List<Pair> findActive() {
		return jdbc.sql("""
				select * from pairs
				where stage in ('CALLING', 'ESCALATED') or (stage = 'INTRODUCED' and followup30_at is null)
				order by call_due_at""").query(PairRepository::pair).list();
	}

	/**
	 * Числа для показателей. Просроченный звонок считается так же, как в списке дел менеджера: у стороны,
	 * которая ещё не сказала «да», вышел её срок — личный («перезвонить через два дня») или общий.
	 */
	public java.util.Map<String, Integer> stats(OffsetDateTime now) {
		var stats = new java.util.LinkedHashMap<String, Integer>();
		jdbc.sql("""
				select count(*), count(*) filter (where introduced_at is not null),
				       count(*) filter (where male_met = 'YES' or female_met = 'YES'),
				       count(*) filter (where stage = 'ENGAGED'),
				       count(*) filter (where stage = 'CALLING' and (
				           (male_consent is distinct from 'YES' and coalesce(male_next_call_at, call_due_at) < :now)
				           or (female_consent is distinct from 'YES' and coalesce(female_next_call_at, call_due_at) < :now)))
				from pairs""")
			.param("now", now)
			.query((rs, n) -> {
				stats.put("pairs", rs.getInt(1));
				stats.put("introduced", rs.getInt(2));
				stats.put("met", rs.getInt(3));
				stats.put("engaged", rs.getInt(4));
				stats.put("callsOverdue", rs.getInt(5));
				return 0;
			})
			.single();
		return stats;
	}

	void setStage(long id, PairStage stage) {
		jdbc.sql("update pairs set stage = :stage where id = :id").param("id", id).param("stage", stage.name()).update();
	}

	/**
	 * Закрывает пару, если она ещё не закрыта, и говорит, закрыл ли её именно этот вызов.
	 * <p>
	 * Условие стоит в самом запросе, а не в проверке перед ним: закрыть пару могут двое сразу (она
	 * нажала «остановить», а он в ту же секунду её заблокировал). База выполняет два UPDATE одной
	 * строки по очереди, и второй уже видит стадию CLOSED — он ничего не меняет и возвращает false.
	 */
	boolean close(long id, String reason, OffsetDateTime now) {
		return jdbc.sql("""
				update pairs set stage = 'CLOSED', closed_at = :now, closed_reason = :reason,
				    male_companion_sealed = null, female_companion_sealed = null
				where id = :id and stage <> 'CLOSED'""")
			.param("id", id)
			.param("now", now)
			.param("reason", reason)
			.update() == 1;
	}

	/** Сватовство или никах: телефоны сопровождающих больше не нужны и стираются. */
	void engage(long id) {
		jdbc.sql("""
				update pairs set stage = 'ENGAGED', male_companion_sealed = null, female_companion_sealed = null
				where id = :id""").param("id", id).update();
	}

	void pause(long id, OffsetDateTime until) {
		jdbc.sql("update pairs set stage = 'PAUSED', paused_until = :until where id = :id").param("id", id).param("until", until).update();
	}

	/**
	 * Паузы, срок которых вышел, возвращаются к звонкам: попытки считаются заново, срок звонка — новый.
	 * Личный срок «перезвонить через два дня» тоже стирается: он вышел, пока пара стояла на паузе,
	 * и дело появилось бы у менеджера уже просроченным.
	 */
	List<Long> resumePaused(OffsetDateTime now, OffsetDateTime callDueAt) {
		return jdbc.sql("""
				update pairs set stage = 'CALLING', resumed_after_pause = true, paused_until = null,
				    male_attempts = 0, female_attempts = 0, male_next_call_at = null, female_next_call_at = null,
				    call_due_at = :due
				where stage = 'PAUSED' and paused_until <= :now returning id""")
			.param("now", now)
			.param("due", callDueAt)
			.query(Long.class)
			.list();
	}

	/**
	 * Главный менеджер вернул пару к звонкам. Отсчёт начинается заново, как после паузы: попытки
	 * с нуля и новый срок. Со старым сроком дело вернулось бы к менеджеру сразу «просроченным»,
	 * хотя звонить, пока пара ждала решения, он не мог.
	 */
	void resumeEscalated(long id, OffsetDateTime callDueAt) {
		jdbc.sql("""
				update pairs set stage = 'CALLING', male_attempts = 0, female_attempts = 0,
				    male_next_call_at = null, female_next_call_at = null, call_due_at = :due
				where id = :id""").param("id", id).param("due", callDueAt).update();
	}

	void introduce(long id, OffsetDateTime now) {
		jdbc.sql("update pairs set stage = 'INTRODUCED', introduced_at = :now where id = :id").param("id", id).param("now", now).update();
	}

	void setConsent(long id, Sex side, String consent, OffsetDateTime nextCallAt, String companionSealed) {
		var p = prefix(side);
		jdbc.sql("update pairs set " + p + "_consent = :consent, " + p + "_next_call_at = :next, " + p
				+ "_companion_sealed = :companion where id = :id")
			.param("id", id)
			.param("consent", consent)
			.param("next", nextCallAt)
			.param("companion", companionSealed)
			.update();
	}

	int addAttempt(long id, Sex side) {
		var p = prefix(side);
		return jdbc.sql("update pairs set " + p + "_attempts = " + p + "_attempts + 1 where id = :id returning " + p + "_attempts")
			.param("id", id)
			.query(Integer.class)
			.single();
	}

	void setMet(long id, Sex side, String answer) {
		jdbc.sql("update pairs set " + prefix(side) + "_met = :answer where id = :id").param("id", id).param("answer", answer).update();
	}

	void markFollowup(long id, boolean day30, OffsetDateTime now) {
		jdbc.sql("update pairs set " + (day30 ? "followup30_at" : "followup7_at") + " = :now where id = :id")
			.param("id", id)
			.param("now", now)
			.update();
	}

	/** Телефоны сопровождающих во всех парах анкеты, включая давно закрытые. */
	void eraseCompanionsOf(long profileId) {
		jdbc.sql("""
				update pairs set male_companion_sealed = null, female_companion_sealed = null
				where (male_profile_id = :id or female_profile_id = :id)
				  and (male_companion_sealed is not null or female_companion_sealed is not null)""")
			.param("id", profileId)
			.update();
	}

	void eraseNotesOf(long profileId) {
		jdbc.sql("""
				update pair_events set note = null
				where note is not null and pair_id in (
				    select id from pairs where male_profile_id = :id or female_profile_id = :id)""")
			.param("id", profileId)
			.update();
	}

	void addEvent(long pairId, Long actorUserId, String type, String note, OffsetDateTime now) {
		jdbc.sql("insert into pair_events (pair_id, actor_user_id, type, note, created_at) values (:pair, :actor, :type, :note, :now)")
			.param("pair", pairId)
			.param("actor", actorUserId)
			.param("type", type)
			.param("note", note)
			.param("now", now)
			.update();
	}

	/** Имя колонки строится только из значения перечисления, не из данных запроса. */
	private static String prefix(Sex side) {
		return side == Sex.MALE ? "male" : "female";
	}

	private static Pair pair(ResultSet rs, int row) throws SQLException {
		return new Pair(rs.getLong("id"), rs.getLong("male_profile_id"), rs.getLong("female_profile_id"),
				PairStage.valueOf(rs.getString("stage")), rs.getObject("created_at", OffsetDateTime.class),
				rs.getObject("call_due_at", OffsetDateTime.class), rs.getObject("paused_until", OffsetDateTime.class),
				rs.getBoolean("resumed_after_pause"), rs.getObject("introduced_at", OffsetDateTime.class),
				rs.getObject("followup7_at", OffsetDateTime.class), rs.getObject("followup30_at", OffsetDateTime.class),
				rs.getString("closed_reason"), side(rs, "male"), side(rs, "female"));
	}

	private static SideState side(ResultSet rs, String p) throws SQLException {
		return new SideState(rs.getString(p + "_consent"), rs.getInt(p + "_attempts"),
				rs.getObject(p + "_next_call_at", OffsetDateTime.class), rs.getString(p + "_companion_sealed"),
				rs.getString(p + "_met"));
	}

}
