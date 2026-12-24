package kg.kismet.questionnaire.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.questionnaire.Questionnaire;
import kg.kismet.shared.Sex;

@IntegrationTest
class QuestionnaireTests {

	@Autowired
	TestWorld world;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	Questionnaire questionnaire;

	@Autowired
	MutableClock clock;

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
			.hasStatus(HttpStatus.NOT_FOUND)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("question.not_found");

		browser.put("/api/v1/consents/RELIGION", null);
		assertThat(browser.get(url)).bodyJson().extractingPath("$.total").isEqualTo(33);

		// Ответ «полностью соблюдаю» открывает вопросы 5–7: сервер сам говорит, что список изменился
		var opened = browser.put("/api/v1/profiles/" + id + "/answers/1", "{\"value\":4,\"importance\":3}");
		assertThat(TestWorld.body(opened)).isEqualTo("{\"total\":36,\"answered\":1,\"listChanged\":true,\"edits\":null}");
		assertThat(browser.get(url)).bodyJson().extractingPath("$.total").isEqualTo(36);
		// Обычный ответ списка не меняет: странице хватает новых счётчиков
		assertThat(TestWorld.body(browser.put("/api/v1/profiles/" + id + "/answers/6", "{\"value\":1}")))
			.isEqualTo("{\"total\":36,\"answered\":2,\"listChanged\":false,\"edits\":null}");

		// Передумал: вопросы 5–7 исчезают вместе с ответами
		assertThat(TestWorld.body(browser.put("/api/v1/profiles/" + id + "/answers/1", "{\"value\":3,\"importance\":3}")))
			.isEqualTo("{\"total\":33,\"answered\":1,\"listChanged\":true,\"edits\":null}");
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
		refused(person, answers + "9", "{\"value\":4}", HttpStatus.UNPROCESSABLE_CONTENT, "answer.invalid");
		refused(person, answers + "20", "{\"value\":0}", HttpStatus.UNPROCESSABLE_CONTENT, "answer.invalid");
		refused(person, answers + "10", "{\"value\":2}", HttpStatus.UNPROCESSABLE_CONTENT, "answer.importance_invalid");
		refused(person, answers + "10", "{\"value\":2,\"importance\":2}", HttpStatus.UNPROCESSABLE_CONTENT, "answer.importance_invalid");
		refused(person, answers + "20", "{\"value\":2,\"importance\":1}", HttpStatus.UNPROCESSABLE_CONTENT, "answer.importance_invalid");
		refused(person, answers + "999", "{\"value\":1}", HttpStatus.NOT_FOUND, "question.not_found");
		assertThat(person.browser().put(answers + "10", "{\"value\":2,\"importance\":3}")).hasStatusOk();
		assertThat(person.browser().put(answers + "20", "{\"value\":5}")).hasStatusOk();
		// Отказы ничего не записали
		assertThat(person.browser().get("/api/v1/profiles/" + id + "/questions")).bodyJson().extractingPath("$.answered").isEqualTo(2);
	}

	private static void refused(TestWorld.Person person, String url, String json, HttpStatus status, String code) {
		assertThat(person.browser().put(url, json)).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	/**
	 * Отвечающему уходит текст вопроса и варианты. Как ответ считается в подборе — нейтральный
	 * вариант, «умение», зависимости, порядок — в ответе нет: это служебные сведения.
	 */
	@Test
	void participantGetsQuestionTextWithoutScoringDetails() {
		var person = world.participant();
		long id = world.newProfile(person);
		person.browser().put("/api/v1/consents/RELIGION", null);

		var test = person.browser().get("/api/v1/profiles/" + id + "/questions");

		assertThat(test).bodyJson().extractingPath("$.items[0].question").asMap()
			.containsOnlyKeys("id", "section", "kind", "textRu", "textKy", "asksImportance", "options");
		assertThat(TestWorld.body(test)).doesNotContain("\"neutralValue\"", "\"skill\"", "\"core\"", "\"dependsOn\"",
				"\"dependsOnValues\"", "\"position\"", "\"ordinal\"", "\"active\"");
		// Главному менеджеру в панели вопросы приходят целиком
		assertThat(TestWorld.body(world.chief().browser().get("/api/admin/v1/questions"))).contains("\"neutralValue\"", "\"core\"");
	}

	/** Пока анкета на проверке, ответы не меняются: менеджер решает по тому, что ему отправили. */
	@Test
	void answerIsRefusedWhileProfileIsUnderReview() {
		var person = world.submitted(Sex.FEMALE, 3);
		long id = world.profileOf(person);

		refused(person, "/api/v1/profiles/" + id + "/answers/22", "{\"value\":5}", HttpStatus.CONFLICT, "profile.under_review");

		assertThat(jdbc.sql("select value from answers where profile_id = :id and question_id = 22").param("id", id).query(Integer.class).single())
			.isEqualTo(3);
	}

	/**
	 * Подсказка менеджеру при проверке: тест пройден слишком быстро или на все вопросы со шкалой дан
	 * один ответ. Самих ответов в подсказке нет; менеджеру другого пола анкеты «нет».
	 */
	@Test
	void managerGetsHintAboutCarelessTestOnlyForOwnSide() {
		var careless = world.submitted(Sex.FEMALE, 3);
		var careful = world.withFilledProfile(Sex.FEMALE, 3);
		long carefulId = world.profileOf(careful);
		clock.advance(Duration.ofMinutes(5));
		assertThat(careful.browser().put("/api/v1/profiles/" + carefulId + "/answers/22", "{\"value\":5}")).hasStatusOk();
		assertThat(careful.browser().post("/api/v1/profiles/" + carefulId + "/submit", null)).hasStatusOk();
		var womenManager = world.manager(Sex.FEMALE);

		assertThat(TestWorld.body(womenManager.browser().get("/api/admin/v1/profiles/" + world.profileOf(careless) + "/test-check")))
			.isEqualTo("{\"tooFast\":true,\"sameAnswers\":true,\"seconds\":0}");
		assertThat(TestWorld.body(womenManager.browser().get("/api/admin/v1/profiles/" + carefulId + "/test-check")))
			.isEqualTo("{\"tooFast\":false,\"sameAnswers\":false,\"seconds\":300}");

		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/profiles/" + carefulId + "/test-check"))
			.hasStatus(HttpStatus.NOT_FOUND)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.not_found");
		assertThat(careful.browser().get("/api/admin/v1/profiles/" + carefulId + "/test-check")).hasStatus(HttpStatus.FORBIDDEN);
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
		// Возврат в черновик записан в журнал: потом видно, почему анкета ушла из очереди проверки
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'profile.unpublished_on_withdrawal' and subject_id = :id")
			.param("id", id)
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	/**
	 * Вопрос основного теста снять нельзя: на первом вопросе (отношение к религии) держится жёсткий
	 * фильтр, и без него новые люди остались бы без кандидатов.
	 */
	@Test
	void questionOfTheMainTestCannotBeRetired() {
		var chief = world.manager(null);

		assertThat(chief.browser().post("/api/admin/v1/questions/1/retire", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("question.core");

		assertThat(chief.browser().get("/api/admin/v1/questions")).bodyJson()
			.extractingPath("$[?(@.question.id==1)].question.active")
			.asArray()
			.containsExactly(true);
		assertThat(chief.browser().post("/api/admin/v1/questions/999999/retire", null)).hasStatus(HttpStatus.NOT_FOUND);
	}

	/** Вопрос с выбором без вариантов (или с одним) не создаётся, и в базе от него ничего не остаётся. */
	@Test
	void choiceQuestionNeedsAtLeastTwoOptions() {
		var chief = world.manager(null);
		long before = jdbc.sql("select count(*) from questions").query(Long.class).single();
		var question = """
				{"section":"DAILY","kind":"CHOICE","textRu":"Вопрос с одним вариантом","textKy":"Бир варианты бар суроо",
				 "asksImportance":false,"ordinal":false,"options":[{"textRu":"Да","textKy":"Ооба"}]}""";

		assertThat(chief.browser().post("/api/admin/v1/questions", question)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("question.options_invalid");

		assertThat(jdbc.sql("select count(*) from questions").query(Long.class).single()).isEqualTo(before);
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
			.hasStatusOk();

		// Подбор спрашивает число ответов только по добавленным вопросам, а не по всей таблице
		assertThat(questionnaire.answerCounts(List.of(id))).containsExactly(Map.entry(id, 1));
		assertThat(questionnaire.answerCounts(List.of())).isEmpty();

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
