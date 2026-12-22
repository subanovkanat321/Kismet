package kg.kismet.notify;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Сообщения в кабинете. В сообщении только код и номер (анкеты или пары): текст на нужном
 * языке показывает фронт, личных данных здесь нет.
 */
@Service
public class Notifications {

	private final JdbcClient jdbc;

	private final Clock clock;

	Notifications(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public void send(long userId, String code, Long subject) {
		jdbc.sql("insert into notifications (user_id, code, subject, created_at) values (:user, :code, :subject, :now)")
			.param("user", userId)
			.param("code", code)
			.param("subject", subject)
			.param("now", OffsetDateTime.now(clock))
			.update();
	}

}
