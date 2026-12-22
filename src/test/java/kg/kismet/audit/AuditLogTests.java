package kg.kismet.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AuditLogTests {

	@Autowired
	AuditLog audit;

	@Autowired
	JdbcClient jdbc;

	/** Журнал нельзя ни исправить, ни почистить — это запрещает сама база, а не только код. */
	@Test
	void recordsCannotBeChangedOrDeleted() {
		audit.record(1L, "test.opened", "profile", 777_001L, Map.of("reason", "CHECK"));

		assertThat(jdbc.sql("select details ->> 'reason' from audit_log where subject_id = 777001").query(String.class).single())
			.isEqualTo("CHECK");
		assertThatThrownBy(() -> jdbc.sql("update audit_log set action = 'x' where subject_id = 777001").update())
			.hasMessageContaining("нельзя");
		assertThatThrownBy(() -> jdbc.sql("delete from audit_log where subject_id = 777001").update())
			.hasMessageContaining("нельзя");
		assertThatThrownBy(() -> jdbc.sql("truncate audit_log").update()).hasMessageContaining("нельзя");
	}

}
