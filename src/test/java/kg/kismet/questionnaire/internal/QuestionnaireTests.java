package kg.kismet.questionnaire.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

@IntegrationTest
class QuestionnaireTests {

	@Autowired
	TestWorld world;

	@Autowired
	JdbcClient jdbc;

	/** Каждый видит свои вопросы: 29 без согласия на религию, 33 с ним, 36 — если полностью соблюдает. */
	@Test
	void eachPersonSeesOnlyTheirQuestions() {
		var person = world.participant();
		long id = world.newProfile(person);
		var browser = person.browser();
		var url = "/api/v1/profiles/" + id + "/questions";

		var withoutConsent = assertThat(browser.get(url)).hasStatusOk().bodyJson();
		withoutConsent.extractingPath("$.total").isEqualTo(29);
		withoutConsent.extractingPath("$.religionConsentNeeded").isEqualTo(true);
		assertThat(browser.put("/api/v1/profiles/" + id + "/answers/1", "{\"value\":3,\"importance\":1}"))
			.hasStatus(HttpStatus.NOT_FOUND);

		browser.put("/api/v1/consents/RELIGION", null);
		assertThat(browser.get(url)).bodyJson().extractingPath("$.total").isEqualTo(33);

		assertThat(browser.put("/api/v1/profiles/" + id + "/answers/1", "{\"value\":4,\"importance\":3}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(browser.get(url)).bodyJson().extractingPath("$.total").isEqualTo(36);
		assertThat(browser.put("/api/v1/profiles/" + id + "/answers/6", "{\"value\":1}")).hasStatus(HttpStatus.NO_CONTENT);

		// Передумал: вопросы 5–7 исчезают вместе с ответами
		assertThat(browser.put("/api/v1/profiles/" + id + "/answers/1", "{\"value\":3,\"importance\":3}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		var after = assertThat(browser.get(url)).bodyJson();
		after.extractingPath("$.total").isEqualTo(33);
		after.extractingPath("$.answered").isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from answers where profile_id = :id and question_id = 6").param("id", id).query(Long.class).single())
			.isZero();
	}

	@Test
	void answerMustFitQuestion() {
		var person = world.participant();
		long id = world.newProfile(person);
		var answers = "/api/v1/profiles/" + id + "/answers/";

		// 9 — три варианта; 20 — шкала из пяти; 10 спрашивает важность, 20 — нет
		assertThat(person.browser().put(answers + "9", "{\"value\":4}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(person.browser().put(answers + "20", "{\"value\":0}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(person.browser().put(answers + "10", "{\"value\":2}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(person.browser().put(answers + "10", "{\"value\":2,\"importance\":2}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(person.browser().put(answers + "20", "{\"value\":2,\"importance\":1}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(person.browser().put(answers + "999", "{\"value\":1}")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(person.browser().put(answers + "10", "{\"value\":2,\"importance\":3}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().put(answers + "20", "{\"value\":5}")).hasStatus(HttpStatus.NO_CONTENT);
	}

	@Test
	void religionAnswersAreEncryptedAndErasedOnWithdrawal() {
		var person = world.withFilledProfile(Sex.MALE, 2);
		long id = TestWorld.number(person.browser().get("/api/v1/profiles"), "id");

		// У ответов о религии числа в базе нет — только шифротекст; у остальных наоборот
		assertThat(jdbc.sql("""
				select count(*) from answers a join questions q on q.id = a.question_id
				where a.profile_id = :id and ((q.section = 'RELIGION') <> (a.value is null))""")
			.param("id", id)
			.query(Long.class)
			.single()).isZero();
		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();

		assertThat(person.browser().delete("/api/v1/consents/RELIGION")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(jdbc.sql("select count(*) from answers a join questions q on q.id = a.question_id where a.profile_id = :id and q.section = 'RELIGION'")
			.param("id", id)
			.query(Long.class)
			.single()).isZero();
		// Анкета вернулась в черновик: без этих ответов в подборе ей делать нечего
		var profile = assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson();
		profile.extractingPath("$.status").isEqualTo("DRAFT");
		profile.extractingPath("$.fields.partnerReligionLevels").isNull();
	}

	@Test
	void onlyChiefChangesQuestionsAndNothingIsDeleted() {
		var chief = world.manager(null);
		var manager = world.manager(Sex.FEMALE);
		var question = """
				{"section":"DAILY","kind":"CHOICE","textRu":"Как вы относитесь к домашним животным?","textKy":"Үй жаныбарларына кандай карайсыз?",
				 "asksImportance":false,"ordinal":true,"options":[{"textRu":"Люблю","textKy":"Жакшы көрөм"},{"textRu":"Не люблю","textKy":"Жакшы көрбөйм"}]}""";

		assertThat(manager.browser().post("/api/admin/v1/questions", question)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(manager.browser().get("/api/admin/v1/questions")).hasStatusOk();
		var created = chief.browser().post("/api/admin/v1/questions", question);
		assertThat(created).hasStatus(HttpStatus.CREATED);
		long id = TestWorld.number(created, "id");

		var person = world.participant();
		long profile = world.newProfile(person);
		assertThat(person.browser().put("/api/v1/profiles/" + profile + "/answers/" + id, "{\"value\":2}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(manager.browser().post("/api/admin/v1/questions/" + id + "/retire", null)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(chief.browser().post("/api/admin/v1/questions/" + id + "/retire", null)).hasStatus(HttpStatus.NO_CONTENT);

		// Вопрос снят с показа, но остался вместе с ответом
		assertThat(person.browser().put("/api/v1/profiles/" + profile + "/answers/" + id, "{\"value\":1}"))
			.hasStatus(HttpStatus.NOT_FOUND);
		assertThat(chief.browser().get("/api/admin/v1/questions")).bodyJson()
			.extractingPath("$[?(@.question.id==" + id + ")].answers")
			.asArray()
			.containsExactly(1);
	}

}
