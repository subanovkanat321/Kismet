package kg.kismet.moderation;

import java.time.OffsetDateTime;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Для других модулей: числа по жалобам. */
@Service
public class Moderation {

	private final JdbcClient jdbc;

	Moderation(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** Время приходит от вызывающего: «сейчас» во всём приложении — одни часы (бин Clock), а не часы базы. */
	public Map<String, Integer> stats(OffsetDateTime now) {
		return jdbc.sql("select count(*), count(*) filter (where status = 'OPEN'), count(*) filter (where status = 'OPEN' and due_at < :now) from reports")
			.param("now", now)
			.query((rs, n) -> Map.of("reports", rs.getInt(1), "reportsOpen", rs.getInt(2), "reportsOverdue", rs.getInt(3)))
			.single();
	}

}
