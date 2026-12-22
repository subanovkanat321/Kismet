package kg.kismet.moderation;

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

	public Map<String, Integer> stats() {
		return jdbc.sql("select count(*), count(*) filter (where status = 'OPEN'), count(*) filter (where status = 'OPEN' and due_at < now()) from reports")
			.query((rs, n) -> Map.of("reports", rs.getInt(1), "reportsOpen", rs.getInt(2), "reportsOverdue", rs.getInt(3)))
			.single();
	}

}
