package kg.kismet.matching.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.matching.Matching;
import kg.kismet.profile.MatchingEdits;
import kg.kismet.shared.Sex;

@IntegrationTest
class MatchingTests {

	@Autowired
	TestWorld world;

	@Autowired
	Matching matching;

	@Autowired
	MatchingListener listener;

	@Autowired
	MutableClock clock;

	/**
	 * Процент считается из ответов двоих. Меняя свои ответы по одному и глядя на процент, можно было
	 * вычислить чужие. Теперь после изменения кандидаты скрыты до ночного пересчёта, а таких «дней
	 * изменений» — пять за 30 дней.
	 */
	@Test
	void changingAnswersHidesCandidatesUntilNightAndIsLimited() {
		var couple = world.couple();
		Person man = couple[0];
		long manId = world.profileOf(man);
		long womanId = world.profileOf(couple[1]);
		var questions = "/api/v1/profiles/" + manId + "/questions";
		assertThat(man.browser().get(questions)).bodyJson().extractingPath("$.edits.left").isEqualTo(MatchingEdits.MAX_PER_PERIOD);

		// Тот же ответ ещё раз — это не изменение
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":2}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
		// Поле анкеты, которое на подбор не влияет, — тоже
		var fields = fieldsOf(man, manId);
		assertThat(man.browser().put("/api/v1/profiles/" + manId, fields.replace("люблю горы", "люблю озёра"))).hasStatusOk();
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");

		// Другой ответ: кандидаты скрыты до ночи, попытка потрачена одна — сколько бы он ни менял сегодня
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":4}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/23", "{\"value\":4}")).hasStatus(HttpStatus.NO_CONTENT);
		var hiddenList = man.browser().get("/api/v1/candidates");
		assertThat(hiddenList).bodyJson().extractingPath("$.state").isEqualTo("UPDATING");
		assertThat(hiddenList).bodyJson().extractingPath("$.candidates.length()").isEqualTo(0);
		var state = man.browser().get(questions);
		assertThat(state).bodyJson().extractingPath("$.edits.pending").isEqualTo(true);
		assertThat(state).bodyJson().extractingPath("$.edits.left").isEqualTo(MatchingEdits.MAX_PER_PERIOD - 1);
		// Ответить кандидату «вслепую» тоже нельзя
		assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatus(HttpStatus.NOT_FOUND);

		// Ночной пересчёт: список снова открыт
		matching.recomputeAll();
		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).contains("\"number\":" + womanId + ",");

		// Ещё четыре дня изменений — и лимит исчерпан
		for (int day = 2; day <= MatchingEdits.MAX_PER_PERIOD; day++) {
			clock.advance(Duration.ofDays(1));
			assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":" + (day % 2 == 0 ? 3 : 4) + "}"))
				.hasStatus(HttpStatus.NO_CONTENT);
			matching.recomputeAll();
		}
		clock.advance(Duration.ofDays(1));
		var refused = man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":5}");
		assertThat(refused).hasStatus(HttpStatus.CONFLICT).bodyJson().extractingPath("$.code").isEqualTo("changes.limit");
		assertThat(refused).bodyJson().extractingPath("$.availableAt").asString().isNotBlank();
		// Требования к супругу в анкете считаются так же; поле «о себе» менять можно
		assertThat(man.browser().put("/api/v1/profiles/" + manId, fieldsOf(man, manId).replace("\"readyToMarry\":\"IN_6_MONTHS\"", "\"readyToMarry\":\"IN_1_YEAR\"")))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("changes.limit");
		assertThat(man.browser().put("/api/v1/profiles/" + manId, fieldsOf(man, manId).replace("люблю озёра", "люблю реки"))).hasStatusOk();
		assertThat(man.browser().get("/api/v1/profiles/" + manId)).bodyJson().extractingPath("$.edits.left").isEqualTo(0);
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");

		// Через 30 дней после первого дня изменений попытка возвращается
		clock.advance(MatchingEdits.PERIOD.minusDays(MatchingEdits.MAX_PER_PERIOD).plusMinutes(1));
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":5}")).hasStatus(HttpStatus.NO_CONTENT);

		// Ночной пересчёт пропущен (сервер не работал): через сутки ожидания его запускает ежечасная проверка
		listener.catchUp();
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("UPDATING");
		clock.advance(Duration.ofHours(24).plusMinutes(1));
		listener.catchUp();
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
	}

	/** В одобренной анкете нельзя стереть обязательное поле: по нему считается подбор. */
	@Test
	void approvedProfileCannotLoseRequiredField() {
		var man = world.couple()[0];
		long manId = world.profileOf(man);

		assertThat(man.browser().put("/api/v1/profiles/" + manId, fieldsOf(man, manId).replace("\"partnerAgeFrom\":", "\"ignored\":")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
	}

	/**
	 * Того, кто уже ответил «интересно», показывают вне очереди — но место в списке этого не выдаёт:
	 * пятеро стоят по проценту.
	 */
	@Test
	void interestedCandidateIsNotGivenAwayByPlaceInList() {
		// Парень и первая девушка отвечают одинаково; у второй процент ниже
		var people = world.group(1, new int[] { 2, 2, 4 });
		Person man = people[0];
		long closeId = world.profileOf(people[1]);
		long farId = world.profileOf(people[2]);
		long manId = world.profileOf(man);
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(people[2].browser().get("/api/v1/candidates")))
			.contains("\"number\":" + manId + ","));

		assertThat(people[2].browser().post("/api/v1/candidates/" + manId + "/interest", null)).hasStatusOk();

		var seen = man.browser().get("/api/v1/candidates");
		assertThat(seen).bodyJson().extractingPath("$.candidates[0].profile.number").isEqualTo((int) closeId);
		assertThat(seen).bodyJson().extractingPath("$.candidates[1].profile.number").isEqualTo((int) farId);
	}

	/**
	 * У каждой анкеты хранится только часть лучших кандидатов (в тестах — шесть). Раньше, ответив им
	 * всем, человек больше никого не видел, хотя подходящие люди оставались.
	 */
	@Test
	void candidatesDoNotRunOutWhileSuitablePeopleRemain() {
		var people = world.group(1, new int[] { 2, 2, 2, 2, 2, 2, 2, 2, 2 });
		Person man = people[0];
		var declined = new java.util.HashSet<Long>();

		for (int round = 0; round < 5; round++) {
			long shown = TestWorld.number(man.browser().get("/api/v1/candidates"), "number");
			assertThat(man.browser().post("/api/v1/candidates/" + shown + "/decline", null)).hasStatus(HttpStatus.NO_CONTENT);
			declined.add(shown);
		}

		// Подбор для только что одобренных анкет считается в фоне — даём ему закончиться
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(man.browser().get("/api/v1/candidates")).bodyJson()
			.extractingPath("$.candidates.length()")
			.isEqualTo(3));
		var rest = TestWorld.body(man.browser().get("/api/v1/candidates"));
		for (long id : declined) {
			assertThat(rest).doesNotContain("\"number\":" + id + ",");
		}
	}

	private static String fieldsOf(Person person, long profileId) {
		var view = TestWorld.body(person.browser().get("/api/v1/profiles/" + profileId));
		return view.substring(view.indexOf("\"fields\":") + "\"fields\":".length(), view.length() - 1);
	}

	@Test
	void approvedPeopleSeeEachOtherWithoutNameAndPhoto() {
		var man = world.approved(Sex.MALE, 2);
		var woman = world.approved(Sex.FEMALE, 2);
		long manId = world.profileOf(man);
		long womanId = world.profileOf(woman);

		// Подбор считается в фоне после одобрения
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(man.browser().get("/api/v1/candidates")))
			.contains("\"number\":" + womanId));
		var seen = woman.browser().get("/api/v1/candidates");
		assertThat(seen).hasStatusOk().bodyJson().extractingPath("$.state").isEqualTo("READY");
		var body = TestWorld.body(seen);
		assertThat(body).contains("\"number\":" + manId).contains("\"percent\":");
		// Кандидату не уходит ни имя, ни вес, ни район, ни профессия, ни рассказ о себе
		assertThat(body).doesNotContain("Азамат")
			.doesNotContain("name")
			.doesNotContain("weightKg")
			.doesNotContain("Свердловский")
			.doesNotContain("Инженер")
			.doesNotContain("люблю горы");
		assertThat(seen).bodyJson().extractingPath("$.candidates.length()").asNumber().isNotNull();
	}

	@Test
	void notApprovedOrHiddenPersonGetsNoCandidates() {
		var draft = world.withFilledProfile(Sex.MALE, 2);
		assertThat(draft.browser().get("/api/v1/candidates")).hasStatusOk().bodyJson().extractingPath("$.state").isEqualTo("NOT_APPROVED");

		var hidden = world.approved(Sex.FEMALE, 2);
		long hiddenId = world.profileOf(hidden);
		var man = world.approved(Sex.MALE, 2);
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(man.browser().get("/api/v1/candidates")))
			.contains("\"number\":" + hiddenId));

		hidden.browser().put("/api/v1/profiles/" + hiddenId + "/hidden", "{\"hidden\":true}");

		assertThat(hidden.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("HIDDEN");
		// и её саму больше никому не предлагают
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(man.browser().get("/api/v1/candidates")))
			.doesNotContain("\"number\":" + hiddenId + ","));
		// участник без анкеты и гость
		assertThat(world.participant().browser().get("/api/v1/candidates")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(world.browser().get("/api/v1/candidates")).hasStatus(HttpStatus.UNAUTHORIZED);
	}

}
