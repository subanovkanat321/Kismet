package kg.kismet.identity.internal;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class InviteRepository {

	record Invite(String code, OffsetDateTime createdAt, OffsetDateTime expiresAt, boolean used) {
	}

	/** Без похожих знаков (0/O, 1/I/L): код диктуют по телефону. */
	private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

	private static final SecureRandom RANDOM = new SecureRandom();

	private final JdbcClient jdbc;

	InviteRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	String create(long createdBy, OffsetDateTime now, OffsetDateTime expiresAt) {
		var code = new StringBuilder();
		for (int i = 0; i < 8; i++) {
			code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
		}
		jdbc.sql("insert into invites (code, created_by, created_at, expires_at) values (:code, :by, :now, :expires)")
			.param("code", code.toString())
			.param("by", createdBy)
			.param("now", now)
			.param("expires", expiresAt)
			.update();
		return code.toString();
	}

	/** Сколько раз по одному коду можно попытаться зарегистрировать уже занятый номер. */
	static final int MAX_FAILED = 5;

	/**
	 * Действует ли код: есть, не использован, не просрочен, не исчерпал попытки. Строка блокируется
	 * до конца транзакции — вторая регистрация по тому же коду подождёт и увидит его уже занятым.
	 */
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

	/** По коду пытались зарегистрировать уже занятый номер. */
	void countFailure(String code) {
		jdbc.sql("update invites set failed_attempts = failed_attempts + 1 where code = :code and used_at is null")
			.param("code", code)
			.update();
	}

	List<Invite> createdBy(long userId) {
		// Код, исчерпавший попытки, для менеджера — тоже «использован»: человеку нужно выдать новый
		return jdbc.sql("""
				select code, created_at, expires_at, used_at is not null or failed_attempts >= :max from invites
				where created_by = :by order by created_at desc limit 200""")
			.param("by", userId)
			.param("max", MAX_FAILED)
			.query((rs, n) -> new Invite(rs.getString(1), rs.getObject(2, OffsetDateTime.class),
					rs.getObject(3, OffsetDateTime.class), rs.getBoolean(4)))
			.list();
	}

}
