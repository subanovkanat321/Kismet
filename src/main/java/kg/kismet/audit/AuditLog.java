package kg.kismet.audit;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

/**
 * Журнал действий. Запись идёт в той же транзакции, что и само действие: если действие
 * откатилось, записи нет; если записать в журнал не удалось, не будет и действия.
 * <p>
 * В журнал пишутся только номера и коды. Имя, телефон, ответы сюда не попадают: журнал
 * нельзя ни изменить, ни удалить, значит и стереть из него личные данные было бы нечем.
 */
@Service
public class AuditLog {

	private final JdbcClient jdbc;

	private final Clock clock;

	private final JsonMapper json;

	AuditLog(JdbcClient jdbc, Clock clock, JsonMapper json) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.json = json;
	}

	public void record(Long actorId, String action, String subjectType, Long subjectId) {
		record(actorId, action, subjectType, subjectId, Map.of());
	}

	/** @param details только коды и номера (например, {@code reason=FAKE}); личные данные — нельзя */
	public void record(Long actorId, String action, String subjectType, Long subjectId, Map<String, String> details) {
		jdbc.sql("""
				insert into audit_log (at, actor_id, action, subject_type, subject_id, details)
				values (:at, :actor, :action, :type, :subject, cast(:details as jsonb))""")
			.param("at", OffsetDateTime.now(clock))
			.param("actor", actorId)
			.param("action", action)
			.param("type", subjectType)
			.param("subject", subjectId)
			.param("details", details.isEmpty() ? null : json.writeValueAsString(details))
			.update();
	}

}
