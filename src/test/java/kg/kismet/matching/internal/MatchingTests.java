package kg.kismet.matching.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.matching.Matching;
import kg.kismet.profile.MatchingEdits;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.Sex;
import kg.kismet.shared.TransactionLock;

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

	@Autowired
	ScoreStore scores;

	@Autowired
	Profiles profiles;

	@Autowired
	TransactionLock locks;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	JdbcClient jdbc;

	/**
	 * У каждой анкеты хранятся лучшие кандидаты и только они: не больше предела, и никто из оставшихся
	 * за списком не подходит лучше худшего в списке. Сверяется с карточками, посчитанными заново, а не
	 * с тем, как список записывали, — поэтому тест годится для любого способа записи.
	 */
	@Test
	void storedCandidatesAreExactlyTheBestOnes() {
		// Двое парней и девять девушек с разными ответами: процент у пар разный, а мест в списке шесть
		var people = world.group(2, new int[] { 2, 3, 1, 2, 3, 4, 5, 2, 3, 4, 1 });

		// Ночной пересчёт
		matching.recomputeAll();
		for (var person : people) {
			assertStoredAreTheBest(world.profileOf(person));
		}
		// Чтобы проверка не была пустой: у парня список полон, у девушки с такими же ответами — оба парня
		assertThat(scores.listFor(world.profileOf(people[0]))).hasSize(scores.kept());
		assertThat(scores.listFor(world.profileOf(people[3]))).hasSize(2);

		// Точечный пересчёт (как после одобрения анкеты или смены ответов): и своя анкета, и чужие списки
		matching.recompute(world.profileOf(people[4]));
		matching.recompute(world.profileOf(people[1]));
		for (var person : people) {
			assertStoredAreTheBest(world.profileOf(person));
		}
		assertThat(scores.listFor(world.profileOf(people[1]))).hasSize(scores.kept());
		assertThat(scores.listFor(world.profileOf(people[4]))).hasSize(2);
	}

	/**
	 * Пересчёты идут по одному: пока идёт один, второй ждёт. Одновременные писали бы одни и те же строки
	 * в разном порядке и могли бы заблокировать друг друга, а точечный во время ночного — в таблицу,
	 * которую ночной вот-вот заменит.
	 */
	@Test
	void recomputesRunOneAtATime() throws Exception {
		long manId = world.profileOf(world.couple()[0]);
		var worker = Executors.newSingleThreadExecutor();
		try {
			var second = transactions.execute(tx -> {
				// Как будто уже идёт другой пересчёт: его блокировка занята до конца этой транзакции
				locks.acquire("matching:recompute");
				var started = worker.submit(() -> matching.recompute(manId));
				assertThatThrownBy(() -> started.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return started;
			});
			second.get(15, TimeUnit.SECONDS);
		}
		finally {
			worker.shutdown();
		}
		assertThat(scores.listFor(manId)).isNotEmpty();
	}

	private void assertStoredAreTheBest(long owner) {
		var stored = scores.listFor(owner);
		assertThat(stored).hasSizeLessThanOrEqualTo(scores.kept());
		var byId = new java.util.HashMap<Long, Integer>();
		stored.forEach(candidate -> byId.put(candidate.profileId(), candidate.percent()));
		int worst = stored.stream().mapToInt(Matching.Candidate::percent).min().orElse(0);
		var sex = profiles.summary(owner).orElseThrow().sex();
		for (long other : profiles.approvedVisible(sex.opposite())) {
			var card = matching.card(owner, other);
			if (byId.containsKey(other)) {
				assertThat(card).isPresent();
				assertThat(card.get().percent()).isEqualTo(byId.get(other));
			}
			else if (card.isPresent()) {
				// Подходящий человек остался за списком — значит, список полон и он не лучше худшего в нём
				assertThat(stored).hasSize(scores.kept());
				assertThat(card.get().percent()).isLessThanOrEqualTo(worst);
			}
		}
	}

	/**
	 * Пока одобренных анкет каждого пола меньше порога, кандидатов не видит никто. Человеку показывают,
	 * сколько анкет уже есть, а ответить кому-то «вслепую», по номеру анкеты, нельзя.
	 */
	@Test
	void nobodySeesCandidatesUntilEnoughProfilesOfEachSex() {
		var couple = world.couple();
		Person man = couple[0];
		long womanId = world.profileOf(couple[1]);
		// Порог задаётся настройкой при запуске (в тестах он мал). Поднимаем его только на время этого теста
		var usual = ReflectionTestUtils.getField(matching, "minProfilesPerSex");
		ReflectionTestUtils.setField(matching, "minProfilesPerSex", 1_000_000);
		try {
			var waiting = man.browser().get("/api/v1/candidates");
			assertThat(waiting).hasStatusOk().bodyJson().extractingPath("$.state").isEqualTo("WAITING");
			assertThat(waiting).bodyJson().extractingPath("$.candidates.length()").isEqualTo(0);
			assertThat(waiting).bodyJson().extractingPath("$.gate.open").isEqualTo(false);
			assertThat(waiting).bodyJson().extractingPath("$.gate.needed").isEqualTo(1_000_000);
			assertThat(TestWorld.number(waiting, "men")).isPositive();
			assertThat(TestWorld.number(waiting, "women")).isPositive();
			assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatus(HttpStatus.NOT_FOUND)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("candidate.not_found");
		}
		finally {
			ReflectionTestUtils.setField(matching, "minProfilesPerSex", usual);
		}

		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).contains("\"number\":" + womanId + ",");
	}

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
		var same = man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":2}");
		assertThat(same).hasStatusOk().bodyJson().extractingPath("$.edits.left").isEqualTo(MatchingEdits.MAX_PER_PERIOD);
		assertThat(same).bodyJson().extractingPath("$.edits.pending").isEqualTo(false);
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
		// Поле анкеты, которое на подбор не влияет, — тоже
		var fields = fieldsOf(man, manId);
		assertThat(man.browser().put("/api/v1/profiles/" + manId, fields.replace("люблю горы", "люблю озёра"))).hasStatusOk();
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");

		// Другой ответ: кандидаты скрыты до ночи, попытка потрачена одна — сколько бы он ни менял сегодня.
		// Страница узнаёт об этом из ответа на само сохранение
		var changed = man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":4}");
		assertThat(changed).hasStatusOk().bodyJson().extractingPath("$.edits.pending").isEqualTo(true);
		assertThat(changed).bodyJson().extractingPath("$.edits.left").isEqualTo(MatchingEdits.MAX_PER_PERIOD - 1);
		assertThat(changed).bodyJson().extractingPath("$.listChanged").isEqualTo(false);
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/23", "{\"value\":4}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.edits.left")
			.isEqualTo(MatchingEdits.MAX_PER_PERIOD - 1);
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
				.hasStatusOk();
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
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":5}")).hasStatusOk();

		// Ночной пересчёт пропущен (сервер не работал): через сутки ожидания его запускает ежечасная проверка
		listener.catchUp();
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("UPDATING");
		clock.advance(Duration.ofHours(24).plusMinutes(1));
		listener.catchUp();
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
	}

	/** Учтённый день изменений старше периода стирается: на лимит он уже не влияет. */
	@Test
	void oldEditDaysAreForgotten() {
		var couple = world.couple();
		Person man = couple[0];
		long manId = world.profileOf(man);
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":4}")).hasStatusOk();
		matching.recomputeAll();
		assertThat(editDays(manId)).isEqualTo(1);

		// Ещё внутри периода: день считается в лимите и остаётся
		clock.advance(MatchingEdits.PERIOD.minusDays(1));
		matching.recomputeAll();
		assertThat(editDays(manId)).isEqualTo(1);

		clock.advance(Duration.ofDays(1).plusMinutes(1));
		matching.recomputeAll();
		assertThat(editDays(manId)).isZero();
		assertThat(man.browser().get("/api/v1/profiles/" + manId)).bodyJson().extractingPath("$.edits.left").isEqualTo(MatchingEdits.MAX_PER_PERIOD);
	}

	private long editDays(long profileId) {
		return jdbc.sql("select count(*) from matching_changes where profile_id = :profile")
			.param("profile", profileId)
			.query(Long.class)
			.single();
	}

	/**
	 * Ежечасная проверка сработала, пока идёт ночной пересчёт: она не встаёт за ним в очередь, чтобы
	 * сразу после него пересчитать всё второй раз, а просто пропускает этот раз.
	 */
	@Test
	void hourlyCheckDoesNotQueueBehindRunningFullRecompute() throws Exception {
		var couple = world.couple();
		Person man = couple[0];
		long manId = world.profileOf(man);
		// Изменение ждёт пересчёта дольше суток — ежечасная проверка захочет запустить пересчёт
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/answers/22", "{\"value\":4}")).hasStatusOk();
		clock.advance(Duration.ofHours(25));

		var pool = Executors.newFixedThreadPool(2);
		try {
			var nightly = new AtomicReference<Future<?>>();
			transactions.executeWithoutResult(tx -> {
				// Держим блокировку пересчётов: ночной пересчёт начался и ждёт её, то есть «идёт»
				locks.acquire("matching:recompute");
				nightly.set(pool.submit(listener::nightly));
				assertThatThrownBy(() -> nightly.get().get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

				var hourly = pool.submit(listener::catchUp);

				// Проверка вернулась сразу, хотя блокировка всё ещё занята: в очередь она не встала
				assertThatCode(() -> hourly.get(5, TimeUnit.SECONDS)).doesNotThrowAnyException();
			});
			nightly.get().get(30, TimeUnit.SECONDS);
		}
		finally {
			pool.shutdownNow();
		}
		// Ночной пересчёт дошёл до конца: изменение учтено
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
		// Язык общения кандидату виден: по нему человек решает, подходит ли ему собеседник
		assertThat(body).contains("\"preferredLanguage\":\"KYRGYZ\"");
		// Кандидату не уходит ни имя, ни вес, ни район, ни профессия, ни рассказ о себе
		assertThat(body).doesNotContain("Азамат")
			.doesNotContain("name")
			.doesNotContain("weightKg")
			.doesNotContain("Свердловский")
			.doesNotContain("Инженер")
			.doesNotContain("люблю горы");
		assertThat(seen).bodyJson().extractingPath("$.candidates.length()").asNumber().isNotNull();
	}

	/**
	 * Человек только что зарегистрировался и открыл «Кандидатов» из меню. Раньше сервер отвечал
	 * «анкета не найдена», и страница показывала красную ошибку.
	 */
	@Test
	void personWithoutProfileIsToldThereIsNoProfileYet() {
		var newcomer = world.participant();

		var seen = newcomer.browser().get("/api/v1/candidates");

		assertThat(seen).hasStatusOk().bodyJson().extractingPath("$.state").isEqualTo("NO_PROFILE");
		assertThat(seen).bodyJson().extractingPath("$.candidates.length()").isEqualTo(0);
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
		// гость
		assertThat(world.browser().get("/api/v1/candidates")).hasStatus(HttpStatus.UNAUTHORIZED);
	}

}
