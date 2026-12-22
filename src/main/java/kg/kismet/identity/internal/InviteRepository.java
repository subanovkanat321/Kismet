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

	/** Занимает код. Один запрос с условием: из двух одновременных регистраций по одному коду пройдёт одна. */
	boolean claim(String code, long userId, OffsetDateTime now) {
		return jdbc.sql("""
				update invites set used_by = :user, used_at = :now
				where code = :code and used_at is null and expires_at > :now""")
			.param("code", code)
			.param("user", userId)
			.param("now", now)
			.update() == 1;
	}

	List<Invite> createdBy(long userId) {
		return jdbc.sql("select code, created_at, expires_at, used_at is not null from invites where created_by = :by order by created_at desc limit 200")
			.param("by", userId)
			.query((rs, n) -> new Invite(rs.getString(1), rs.getObject(2, OffsetDateTime.class),
					rs.getObject(3, OffsetDateTime.class), rs.getBoolean(4)))
			.list();
	}

}
