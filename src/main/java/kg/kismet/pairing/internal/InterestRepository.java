package kg.kismet.pairing.internal;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class InterestRepository {

	record Pending(long toProfileId, OffsetDateTime expiresAt) {
	}

	private final JdbcClient jdbc;

	InterestRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Блокировка до конца транзакции. Под ней ответы одного человека и встречные ответы двоих
	 * выполняются по очереди: иначе два «интересно» в одну секунду не увидели бы друг друга
	 * (пары бы не было), а два нажатия подряд обошли бы ограничение в три интереса.
	 */
	void lock(String key) {
		jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", key).query((rs, n) -> 0).list();
	}

	/**
	 * Записывает ответ. Сгоревший интерес (14 дней без ответа) можно заменить новым ответом.
	 *
	 * @return false — этому кандидату человек уже ответил, и ответ ещё действует
	 */
	boolean insert(long from, long to, boolean interested, OffsetDateTime now, OffsetDateTime expiresAt) {
		return jdbc.sql("""
				insert into interests (from_profile_id, to_profile_id, interested, status, created_at, expires_at)
				values (:from, :to, :interested, :status, :now, :expires)
				on conflict (from_profile_id, to_profile_id) do update
				set interested = excluded.interested, status = excluded.status, created_at = excluded.created_at,
				    expires_at = excluded.expires_at
				where interests.status = 'EXPIRED'""")
			.param("from", from)
			.param("to", to)
			.param("interested", interested)
			.param("status", interested ? "PENDING" : "DECLINED")
			.param("now", now)
			.param("expires", interested ? expiresAt : null)
			.update() == 1;
	}

	int countPending(long from) {
		return jdbc.sql("select count(*) from interests where from_profile_id = :from and status = 'PENDING'")
			.param("from", from)
			.query(Integer.class)
			.single();
	}

	List<Pending> findPending(long from) {
		return jdbc.sql("select to_profile_id, expires_at from interests where from_profile_id = :from and status = 'PENDING' order by expires_at")
			.param("from", from)
			.query((rs, n) -> new Pending(rs.getLong(1), rs.getObject(2, OffsetDateTime.class)))
			.list();
	}

	/** Встречный интерес, который ещё ждёт ответа. Строка блокируется: два встречных ответа не создадут две пары. */
	boolean hasPendingFrom(long from, long to) {
		return !jdbc.sql("select id from interests where from_profile_id = :from and to_profile_id = :to and status = 'PENDING' for update")
			.param("from", from)
			.param("to", to)
			.query(Long.class)
			.list()
			.isEmpty();
	}

	void markMutual(long a, long b) {
		jdbc.sql("""
				update interests set status = 'MUTUAL', expires_at = null
				where (from_profile_id = :a and to_profile_id = :b) or (from_profile_id = :b and to_profile_id = :a)""")
			.param("a", a)
			.param("b", b)
			.update();
	}

	int expire(OffsetDateTime now) {
		return jdbc.sql("update interests set status = 'EXPIRED' where status = 'PENDING' and expires_at <= :now")
			.param("now", now)
			.update();
	}

	/** Снять все ждущие интересы анкеты, свои и к ней: она вышла из знакомств, отвечать некому. */
	void expirePendingOf(long profileId) {
		jdbc.sql("update interests set status = 'EXPIRED' where status = 'PENDING' and (from_profile_id = :id or to_profile_id = :id)")
			.param("id", profileId)
			.update();
	}

	/**
	 * Все, кому человек уже ответил, и все, кто ответил ему «не подходит». Сгоревший интерес
	 * не считается: через 14 дней без ответа человека можно предложить снова.
	 */
	Set<Long> decidedAbout(long profileId) {
		var ids = new HashSet<Long>();
		ids.addAll(jdbc.sql("select to_profile_id from interests where from_profile_id = :id and status <> 'EXPIRED'")
			.param("id", profileId)
			.query(Long.class)
			.list());
		ids.addAll(jdbc.sql("select from_profile_id from interests where to_profile_id = :id and status = 'DECLINED'")
			.param("id", profileId)
			.query(Long.class)
			.list());
		return ids;
	}

	/**
	 * Обратное к {@link #decidedAbout}: все, кто уже ответил этой анкете (им её больше не покажут),
	 * и все, кому она ответила «не подходит».
	 */
	Set<Long> decidedBy(long profileId) {
		var ids = new HashSet<Long>();
		ids.addAll(jdbc.sql("select from_profile_id from interests where to_profile_id = :id and status <> 'EXPIRED'")
			.param("id", profileId)
			.query(Long.class)
			.list());
		ids.addAll(jdbc.sql("select to_profile_id from interests where from_profile_id = :id and status = 'DECLINED'")
			.param("id", profileId)
			.query(Long.class)
			.list());
		return ids;
	}

	/** Все, кому анкета ответила «не подходит», и все, кто так ответил ей. */
	Set<Long> declinedEitherWay(long profileId) {
		return new HashSet<>(jdbc.sql("""
				select to_profile_id from interests where from_profile_id = :id and status = 'DECLINED'
				union
				select from_profile_id from interests where to_profile_id = :id and status = 'DECLINED'""")
			.param("id", profileId)
			.query(Long.class)
			.list());
	}

	// ───────────── «Этих двоих друг другу не предлагать» — по аккаунтам ─────────────

	/**
	 * Запомнить двоих по аккаунтам. Пишется, когда одна из анкет удаляется: отказы и пары
	 * привязаны к номеру анкеты и исчезли бы вместе с ним, а человек с новой анкетой снова
	 * попал бы к тому, кто ему уже отказал.
	 */
	void avoid(long userId, long otherUserId, OffsetDateTime now) {
		jdbc.sql("""
				insert into avoidances (user_id, other_user_id, created_at) values (:a, :b, :now)
				on conflict do nothing""")
			.param("a", Math.min(userId, otherUserId))
			.param("b", Math.max(userId, otherUserId))
			.param("now", now)
			.update();
	}

	Set<Long> avoidedBy(long userId) {
		return new HashSet<>(jdbc.sql("""
				select other_user_id from avoidances where user_id = :user
				union
				select user_id from avoidances where other_user_id = :user""").param("user", userId).query(Long.class).list());
	}

	void forgetAvoidancesOf(long userId) {
		jdbc.sql("delete from avoidances where user_id = :user or other_user_id = :user").param("user", userId).update();
	}

	Set<Long> interestedIn(long profileId) {
		return new HashSet<>(jdbc.sql("select from_profile_id from interests where to_profile_id = :id and status = 'PENDING'")
			.param("id", profileId)
			.query(Long.class)
			.list());
	}

	void deleteAllOf(long profileId) {
		jdbc.sql("delete from interests where from_profile_id = :id or to_profile_id = :id").param("id", profileId).update();
	}

}
