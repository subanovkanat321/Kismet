package kg.kismet.identity.internal;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class InviteRepository {

	record Invite(String code, OffsetDateTime createdAt, OffsetDateTime expiresAt, boolean used) {
	}

	private final JdbcClient jdbc;

	InviteRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	String create(long createdBy, OffsetDateTime now, OffsetDateTime expiresAt) {
		var code = Codes.random(8);
		jdbc.sql("insert into invites (code, created_by, created_at, expires_at) values (:code, :by, :now, :expires)")
			.param("code", code)
			.param("by", createdBy)
			.param("now", now)
			.param("expires", expiresAt)
			.update();
		return code;
	}

	/** Сколько раз по одному коду можно попытаться зарегистрировать уже занятую почту или номер. */
	static final int MAX_FAILED = 5;

	/** Сколько писем с кодом подтверждения можно отправить по одному приглашению. */
	static final int MAX_CODES = 10;

	/** Действует ли код прямо сейчас. Ничего не блокирует: окончательная проверка — {@link #lockUsable}. */
	boolean usable(String code, OffsetDateTime now) {
		return jdbc.sql("""
				select exists(select 1 from invites
				    where code = :code and used_at is null and expires_at > :now and failed_attempts < :max)""")
			.param("code", code)
			.param("now", now)
			.param("max", MAX_FAILED)
			.query(Boolean.class)
			.single();
	}

	/**
	 * Действует ли код: есть, не использован, не просрочен, не исчерпал попытки. Строка блокируется
	 * до конца транзакции — вторая регистрация по тому же коду подождёт и увидит его уже занятым.
	 */
	boolean lockUsable(String code, OffsetDateTime now) {
		return !jdbc.sql("""
				select code from invites
				where code = :code and used_at is null and expires_at > :now and failed_attempts < :max for update""")
			.param("code", code)
			.param("now", now)
			.param("max", MAX_FAILED)
			.query(String.class)
			.list()
			.isEmpty();
	}

	void claim(String code, long userId, OffsetDateTime now) {
		jdbc.sql("update invites set used_by = :user, used_at = :now where code = :code")
			.param("code", code)
			.param("user", userId)
			.param("now", now)
			.update();
	}

	/** По коду пытались зарегистрировать уже занятую почту или номер. */
	void countFailure(String code) {
		jdbc.sql("update invites set failed_attempts = failed_attempts + 1 where code = :code and used_at is null")
			.param("code", code)
			.update();
	}

	/**
	 * По приглашению уходит ещё одно письмо с кодом. Счёт и проверка — одной командой: десять запросов
	 * сразу не отправят двадцать писем.
	 *
	 * @return {@code false} — письма по этому приглашению кончились
	 */
	boolean countCode(String code) {
		return jdbc.sql("update invites set codes_sent = codes_sent + 1 where code = :code and used_at is null and codes_sent < :max")
			.param("code", code)
			.param("max", MAX_CODES)
			.update() == 1;
	}

	/** Письмо не ушло: в счёт оно не идёт. */
	void uncountCode(String code) {
		jdbc.sql("update invites set codes_sent = codes_sent - 1 where code = :code and codes_sent > 0")
			.param("code", code)
			.update();
	}

	List<Invite> createdBy(long userId) {
		// Код, исчерпавший попытки или письма, для менеджера — тоже «использован»: человеку нужно выдать новый
		return jdbc.sql("""
				select code, created_at, expires_at,
				       used_at is not null or failed_attempts >= :max or codes_sent >= :maxCodes
				from invites where created_by = :by order by created_at desc limit 200""")
			.param("by", userId)
			.param("max", MAX_FAILED)
			.param("maxCodes", MAX_CODES)
			.query((rs, n) -> new Invite(rs.getString(1), rs.getObject(2, OffsetDateTime.class),
					rs.getObject(3, OffsetDateTime.class), rs.getBoolean(4)))
			.list();
	}

}
