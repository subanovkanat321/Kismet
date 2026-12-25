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

	/**
	 * Состояние одной стороны пары.
	 *
	 * @param consent «YES» — человек согласился обменяться телефонами; пусто — ещё нет
	 * @param attempts сколько раз менеджер не дозвонился по просьбе о помощи
	 * @param helpAt когда человек попросил менеджера помочь; пусто — не просил
	 * @param pressureAt когда человек сообщил, что на него давят; пусто — не сообщал
	 * @param engagedAt когда человек отметил «мы договорились о сватовстве или никахе»
	 */
	public record SideState(String consent, int attempts, String companionSealed, String met, OffsetDateTime helpAt,
			OffsetDateTime pressureAt, OffsetDateTime engagedAt) {

		public boolean agreed() {
			return "YES".equals(consent);
		}

	}

	/** @param decideBy до какого времени двоим нужно обменяться телефонами: позже пара закрывается сама */
	public record Pair(long id, long maleProfileId, long femaleProfileId, PairStage stage, OffsetDateTime createdAt,
			OffsetDateTime decideBy, OffsetDateTime introducedAt, String closedReason, SideState male, SideState female) {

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

		/**
		 * Срок решения вышел, а телефоны не открыты. Закроет такую пару задача по расписанию — в течение
		 * минуты, после простоя сервера позже. До тех пор пара для всех уже закрыта: правило одно, и
		 * спрашивают его все, кто решает, что в паре ещё можно.
		 */
		public boolean expired(OffsetDateTime now) {
			return stage.deciding() && !decideBy.isAfter(now);
		}

	}

	/**
	 * За сколько менеджер должен позвонить человеку, который попросил помочь. Срок стоит здесь, рядом
	 * с запросом показателей: «просрочено» в списке дел и в показателях обязано считаться одинаково.
	 */
	public static final java.time.Duration HELP_PERIOD = java.time.Duration.ofHours(24);

	private final JdbcClient jdbc;

	PairRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	long insert(long maleProfileId, long femaleProfileId, OffsetDateTime now, OffsetDateTime decideBy) {
		return jdbc.sql("""
				insert into pairs (male_profile_id, female_profile_id, stage, created_at, decide_by)
				values (:male, :female, 'MUTUAL', :now, :due) returning id""")
			.param("male", maleProfileId)
			.param("female", femaleProfileId)
			.param("now", now)
			.param("due", decideBy)
			.query(Long.class)
			.single();
	}

	public Optional<Pair> find(long id) {
		return jdbc.sql("select * from pairs where id = :id").param("id", id).query(PairRepository::pair).optional();
	}

	/** С блокировкой строки: два согласия в одну секунду записываются по очереди, и второе видит первое. */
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
	 * Пары, где менеджеру есть что делать: человек попросил помочь или сообщил о давлении. Дело о
	 * давлении остаётся и в закрытой паре — пока главный менеджер не поговорил с человеком.
	 * Условие повторяет частичный индекс pairs_tasks_idx (миграция V22) — менять их нужно вместе.
	 */
	List<Pair> findActive() {
		return jdbc.sql("""
				select * from pairs
				where male_help_at is not null or female_help_at is not null
				   or male_pressure_at is not null or female_pressure_at is not null
				order by id""").query(PairRepository::pair).list();
	}

	/**
	 * Пары, где срок вышел, а двух согласий нет: им пора закрыться. Срок не зависит ни от просьбы о
	 * помощи, ни от сообщения о давлении: иначе по тому, что пара пережила свой срок, второй человек
	 * понял бы, что первый обратился к менеджеру. Условие повторяет индекс pairs_decide_idx (V22).
	 */
	List<Pair> findUndecided(OffsetDateTime now) {
		return jdbc.sql("select * from pairs where stage in ('MUTUAL', 'ESCALATED') and decide_by <= :now order by id")
			.param("now", now)
			.query(PairRepository::pair)
			.list();
	}

	/**
	 * Числа для показателей. «Ждут помощи дольше срока» считается так же, как в списке дел менеджера:
	 * со времени просьбы прошло больше {@link #HELP_PERIOD}. Считаются люди, а не пары: если звонка
	 * ждут оба, это два дела.
	 */
	public java.util.Map<String, Integer> stats(OffsetDateTime now) {
		var stats = new java.util.LinkedHashMap<String, Integer>();
		jdbc.sql("""
				select count(*), count(*) filter (where introduced_at is not null),
				       count(*) filter (where male_met = 'YES' or female_met = 'YES'),
				       count(*) filter (where stage = 'ENGAGED'),
				       count(*) filter (where male_help_at < :before or male_pressure_at < :before)
				           + count(*) filter (where female_help_at < :before or female_pressure_at < :before)
				from pairs""")
			.param("before", now.minus(HELP_PERIOD))
			.query((rs, n) -> {
				stats.put("pairs", rs.getInt(1));
				stats.put("introduced", rs.getInt(2));
				stats.put("met", rs.getInt(3));
				stats.put("engaged", rs.getInt(4));
				stats.put("helpOverdue", rs.getInt(5));
				return 0;
			})
			.single();
		return stats;
	}

	/**
	 * Закрывает пару, если она ещё не закрыта, и говорит, закрыл ли её именно этот вызов.
	 * <p>
	 * Условие стоит в самом запросе, а не в проверке перед ним: закрыть пару могут двое сразу (она
	 * нажала «остановить», а он в ту же секунду её заблокировал). База выполняет два UPDATE одной
	 * строки по очереди, и второй уже видит стадию CLOSED — он ничего не меняет и возвращает false.
	 * <p>
	 * Телефоны сопровождающих и просьбы о помощи стираются: в закрытой паре советовать не о чем.
	 * Сообщение о давлении остаётся: человеку обещан звонок главного менеджера, и то, что пару закрыл
	 * второй человек или срок, этого обещания не отменяет.
	 */
	boolean close(long id, String reason, OffsetDateTime now) {
		return jdbc.sql("""
				update pairs set stage = 'CLOSED', closed_at = :now, closed_reason = :reason,
				    male_companion_sealed = null, female_companion_sealed = null, male_help_at = null, female_help_at = null
				where id = :id and stage <> 'CLOSED'""")
			.param("id", id)
			.param("now", now)
			.param("reason", reason)
			.update() == 1;
	}

	/** Сватовство или никах: телефоны сопровождающих и просьбы о помощи больше не нужны и стираются. */
	void engage(long id) {
		jdbc.sql("""
				update pairs set stage = 'ENGAGED', male_companion_sealed = null, female_companion_sealed = null,
				    male_help_at = null, female_help_at = null
				where id = :id""").param("id", id).update();
	}

	/**
	 * Человек сообщил, что на него давят, — или это услышал менеджер. Дело уходит главному менеджеру.
	 * Согласие этого человека снимается: пока главный не разобрался, телефоны не откроются, даже
	 * если согласие он успел дать. Обычная просьба о помощи, если была, заменяется этим сообщением.
	 */
	void escalate(long id, Sex side, OffsetDateTime now) {
		var p = prefix(side);
		jdbc.sql("update pairs set stage = 'ESCALATED', " + p + "_pressure_at = :now, " + p + "_consent = null, " + p
				+ "_companion_sealed = null, " + p + "_help_at = null, " + p + "_attempts = 0 where id = :id")
			.param("id", id)
			.param("now", now)
			.update();
	}

	/**
	 * Главный менеджер разобрал сообщение о давлении одного человека: его отметка снимается. Пара
	 * возвращается двоим, только если она ещё открыта и второй человек о давлении не сообщал. Срок
	 * решения остаётся прежним: перенос срока выдал бы второму человеку, что что-то произошло.
	 */
	void clearPressure(long id, Sex side) {
		var p = prefix(side);
		var other = prefix(side.opposite());
		jdbc.sql("update pairs set " + p + "_pressure_at = null, stage = case when stage = 'ESCALATED' and " + other
				+ "_pressure_at is null then 'MUTUAL' else stage end where id = :id")
			.param("id", id)
			.update();
	}

	/** Анкета удалена: звонить этому человеку больше некому, его сообщения о давлении снимаются во всех парах. */
	void erasePressureOf(long profileId) {
		jdbc.sql("update pairs set male_pressure_at = null where male_profile_id = :id and male_pressure_at is not null")
			.param("id", profileId)
			.update();
		jdbc.sql("update pairs set female_pressure_at = null where female_profile_id = :id and female_pressure_at is not null")
			.param("id", profileId)
			.update();
	}

	void introduce(long id, OffsetDateTime now) {
		jdbc.sql("update pairs set stage = 'INTRODUCED', introduced_at = :now where id = :id").param("id", id).param("now", now).update();
	}

	/** Согласие обменяться телефонами (или его отмена) и телефон сопровождающего, если человек его дал. */
	void setConsent(long id, Sex side, boolean agreed, String companionSealed) {
		var p = prefix(side);
		jdbc.sql("update pairs set " + p + "_consent = :consent, " + p + "_companion_sealed = :companion where id = :id")
			.param("id", id)
			.param("consent", agreed ? "YES" : null)
			.param("companion", companionSealed)
			.update();
	}

	/** Просьба о помощи менеджера: at — когда попросили; пусто — просьба снята. Счёт недозвонов начинается заново. */
	void setHelp(long id, Sex side, OffsetDateTime at) {
		var p = prefix(side);
		jdbc.sql("update pairs set " + p + "_help_at = :at, " + p + "_attempts = 0 where id = :id")
			.param("id", id)
			.param("at", at)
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

	/** Отметка «мы договорились о сватовстве или никахе»: at — когда отметили; пусто — отметка снята. */
	void setEngaged(long id, Sex side, OffsetDateTime at) {
		jdbc.sql("update pairs set " + prefix(side) + "_engaged_at = :at where id = :id").param("id", id).param("at", at).update();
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

	/** Когда в паре последний раз было такое событие. */
	Optional<OffsetDateTime> lastEvent(long pairId, String type) {
		return jdbc.sql("select max(created_at) from pair_events where pair_id = :pair and type = :type")
			.param("pair", pairId)
			.param("type", type)
			.query((rs, row) -> Optional.ofNullable(rs.getObject(1, OffsetDateTime.class)))
			.single();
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
				rs.getObject("decide_by", OffsetDateTime.class), rs.getObject("introduced_at", OffsetDateTime.class),
				rs.getString("closed_reason"), side(rs, "male"), side(rs, "female"));
	}

	private static SideState side(ResultSet rs, String p) throws SQLException {
		return new SideState(rs.getString(p + "_consent"), rs.getInt(p + "_attempts"), rs.getString(p + "_companion_sealed"),
				rs.getString(p + "_met"), rs.getObject(p + "_help_at", OffsetDateTime.class),
				rs.getObject(p + "_pressure_at", OffsetDateTime.class), rs.getObject(p + "_engaged_at", OffsetDateTime.class));
	}

}
