package kg.kismet.consent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import kg.kismet.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@RecordApplicationEvents
class ConsentTests {

	@Autowired
	MockMvcTester mvc;

	@Autowired
	Consents consents;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ApplicationEvents events;

	@Test
	void textsAreOpenAndInBothLanguages() {
		var json = assertThat(mvc.get().uri("/api/v1/consents/texts")).hasStatusOk().bodyJson();

		json.extractingPath("$.length()").isEqualTo(4);
		json.extractingPath("$[?(@.purpose=='RELIGION')].textRu").asArray().singleElement().asString().isNotBlank();
		json.extractingPath("$[?(@.purpose=='RELIGION')].textKy").asArray().singleElement().asString().isNotBlank();
	}

	@Test
	void consentIsPerPurposeAndWithdrawalKeepsHistory() {
		long user = 900_001;

		consents.give(user, List.of(Purpose.PROFILE, Purpose.RELIGION));
		consents.give(user, List.of(Purpose.RELIGION));
		assertThat(consents.granted(user)).containsExactlyInAnyOrder(Purpose.PROFILE, Purpose.RELIGION);
		assertThat(consents.has(user, Purpose.HEALTH)).isFalse();

		consents.withdraw(user, Purpose.RELIGION);
		consents.withdraw(user, Purpose.RELIGION);

		assertThat(consents.granted(user)).containsExactly(Purpose.PROFILE);
		// Модули узнают об отзыве один раз
		assertThat(events.stream(ConsentWithdrawn.class)).containsExactly(new ConsentWithdrawn(user, Purpose.RELIGION));
		// Строка осталась с датой отзыва; можно согласиться снова
		assertThat(count("select count(*) from consents where user_id = 900001 and withdrawn_at is not null")).isEqualTo(1);
		consents.give(user, List.of(Purpose.RELIGION));
		assertThat(consents.has(user, Purpose.RELIGION)).isTrue();
		assertThat(count("select count(*) from audit_log where subject_id = 900001 and action like 'consent.%'")).isEqualTo(4);
	}

	private long count(String sql) {
		return jdbc.sql(sql).query(Long.class).single();
	}

}
