package kg.kismet.notify;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import kg.kismet.shared.CurrentUser;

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
		var now = OffsetDateTime.now(clock);
		// Сообщение о том, что человек только что сделал сам (нажал «Интересно», и интерес стал
		// взаимным): результат у него на экране, звать его на сайт письмом незачем. Отметка «видел» —
		// только у этого сообщения: о другом, которое пришло минутой раньше и которого он не видел, напишут
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		boolean own = authentication != null && authentication.getPrincipal() instanceof CurrentUser actor
				&& actor.id() == userId;
		jdbc.sql("""
				insert into notifications (user_id, code, subject, created_at, seen_at)
				values (:user, :code, :subject, :now, :seen)""")
			.param("user", userId)
			.param("code", code)
			.param("subject", subject)
			.param("now", now)
			.param("seen", own ? now : null)
			.update();
	}

}
