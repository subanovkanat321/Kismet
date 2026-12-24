package kg.kismet.pairing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

@IntegrationTest
class PairingTests {

	@Autowired
	TestWorld world;

	@Autowired
	PairingService pairing;

	@Autowired
	PairLifecycle lifecycle;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	/**
	 * Главный путь из ТЗ: интерес → взаимный интерес (имя и фото) → два согласия → телефон.
	 * На каждом шаге проверяется, что лишнее через API не отдаётся.
	 */
	@Test
	void fromInterestToPhoneNumbers() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		long womanId = world.profileOf(woman);
		long womanPhoto = TestWorld.number(woman.browser().get("/api/v1/profiles/" + womanId + "/photos"), "id");

		// До взаимного интереса: ни фото, ни списка фото, ни пары
		assertThat(man.browser().get("/api/v1/photos/" + womanPhoto)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(man.browser().get("/api/v1/profiles/" + womanId + "/photos")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(man.browser().get("/api/v1/profiles/" + womanId)).hasStatus(HttpStatus.NOT_FOUND);

		// Он ответил «интересно» — она об этом не узнаёт
		assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatusOk()
			.bodyJson()
			.extractingPath("$.mutual")
			.isEqualTo(false);
		assertThat(man.browser().get("/api/v1/interests")).bodyJson().extractingPath("$.pending[0].profileNumber").isEqualTo((int) womanId);
		assertThat(TestWorld.body(woman.browser().get("/api/v1/pairs"))).isEqualTo("[]");
		assertThat(TestWorld.body(woman.browser().get("/api/v1/notifications"))).doesNotContain("pair.");
		assertThat(man.browser().get("/api/v1/photos/" + womanPhoto)).hasStatus(HttpStatus.NOT_FOUND);
		// Повторно ответить тому же человеку нельзя: его уже нет среди кандидатов
		assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatus(HttpStatus.NOT_FOUND);

		// Она ответила тем же — пара
		var mutual = woman.browser().post("/api/v1/candidates/" + manId + "/interest", null);
		assertThat(mutual).hasStatusOk().bodyJson().extractingPath("$.mutual").isEqualTo(true);
		long pairId = TestWorld.number(mutual, "pairId");

		// Теперь открыты имя, точное место и фото; телефона нет
		var hisView = man.browser().get("/api/v1/pairs");
		assertThat(hisView).hasStatusOk().bodyJson().extractingPath("$[0].other.name").isEqualTo("Айжана");
		assertThat(hisView).bodyJson().extractingPath("$[0].stage").isEqualTo("CALLING");
		assertThat(hisView).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(TestWorld.body(hisView)).doesNotContain(woman.phone().substring(4)).doesNotContain("healthNote");
		var photo = man.browser().get("/api/v1/photos/" + womanPhoto);
		assertThat(photo).hasStatusOk();
		// поверх фото — номер его анкеты, просмотр записан
		assertThat(photo.getResponse().getContentAsByteArray())
			.isNotEqualTo(woman.browser().get("/api/v1/photos/" + womanPhoto).getResponse().getContentAsByteArray());
		assertThat(jdbc.sql("select count(*) from photo_views where photo_id = :photo and viewer_user_id = :viewer")
			.param("photo", womanPhoto)
			.param("viewer", man.userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		// Она видит, кто смотрел её фото: номер его анкеты. Ему её список просмотров закрыт
		var views = woman.browser().get("/api/v1/profiles/" + womanId + "/photo-views");
		assertThat(views).hasStatusOk().bodyJson().extractingPath("$[0].kind").isEqualTo("PARTICIPANT");
		assertThat(views).bodyJson().extractingPath("$[0].viewerNumber").isEqualTo((int) manId);
		assertThat(man.browser().get("/api/v1/profiles/" + womanId + "/photo-views")).hasStatus(HttpStatus.NOT_FOUND);
		// Селфи не отдаётся и в паре
		long selfie = jdbc.sql("select id from photos where profile_id = :id and kind = 'SELFIE'").param("id", womanId).query(Long.class).single();
		assertThat(man.browser().get("/api/v1/photos/" + selfie)).hasStatus(HttpStatus.NOT_FOUND);

		// Менеджер девушек звонит ей; менеджер парней — ему
		var womenManager = world.manager(Sex.FEMALE);
		var menManager = world.manager(Sex.MALE);
		var task = womenManager.browser().get("/api/admin/v1/pairs/" + pairId);
		assertThat(task).hasStatusOk().bodyJson().extractingPath("$.name").isEqualTo("Айжана");
		assertThat(task).bodyJson().extractingPath("$.phone").isEqualTo(woman.phone());
		assertThat(TestWorld.body(task)).doesNotContain(man.phone());

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		// Одного согласия мало
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}"))
			.hasStatus(HttpStatus.CONFLICT);

		assertThat(menManager.browser()
			.post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\",\"companionPhone\":\"0555 111 222\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Два согласия — телефоны открыты обоим
		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].stage").isEqualTo("INTRODUCED");
		assertThat(his).bodyJson().extractingPath("$[0].phone").isEqualTo(woman.phone());
		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].phone").isEqualTo(man.phone());
		assertThat(hers).bodyJson().extractingPath("$[0].companionPhone").isEqualTo("+996555111222");
		assertThat(TestWorld.body(woman.browser().get("/api/v1/notifications"))).contains("pair.created", "pair.introduced");
		// Спутник хранится зашифрованным
		assertThat(jdbc.sql("select male_companion_sealed from pairs where id = :id").param("id", pairId).query(String.class).single())
			.doesNotContain("555111222");
	}

	@Test
	void stopClosesPairAtOnceAndHidesEverythingAgain() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long womanId = world.profileOf(woman);
		long womanPhoto = TestWorld.number(woman.browser().get("/api/v1/profiles/" + womanId + "/photos"), "id");
		long manPhoto = TestWorld.number(man.browser().get("/api/v1/profiles/" + world.profileOf(man) + "/photos"), "id");
		long pairId = world.pair(man, woman);
		assertThat(man.browser().get("/api/v1/photos/" + womanPhoto)).hasStatusOk();

		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.NO_CONTENT);

		// Фото закрыты обоим, имени в ответе нет, причины нет
		assertThat(man.browser().get("/api/v1/photos/" + womanPhoto)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(woman.browser().get("/api/v1/photos/" + manPhoto)).hasStatus(HttpStatus.NOT_FOUND);
		var view = man.browser().get("/api/v1/pairs");
		assertThat(view).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(view)).doesNotContain("Айжана").doesNotContain("STOPPED");
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).contains("pair.closed");
		// Друг другу их больше не предлагают, менеджеру звонить не нужно
		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + womanId + ",");
		assertThat(TestWorld.body(world.chief().browser().get("/api/admin/v1/pairs"))).doesNotContain("\"pairId\":" + pairId + ",");
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.CONFLICT);
		// Чужую пару остановить нельзя
		assertThat(world.approved(Sex.MALE, 2).browser().post("/api/v1/pairs/" + pairId + "/stop", null))
			.hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void declineIsSilentAndFinal() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		long womanId = world.profileOf(woman);

		assertThat(woman.browser().post("/api/v1/candidates/" + manId + "/decline", null)).hasStatus(HttpStatus.NO_CONTENT);

		// Он ничего не узнал, но ему её больше не предлагают; её ему — тоже
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).doesNotContain("pair.");
		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + womanId + ",");
		assertThat(TestWorld.body(woman.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + manId + ",");
		assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void onlyThreeInterestsWaitAtOnceAndTheyExpireIn14Days() {
		for (int i = 0; i < 4; i++) {
			world.approved(Sex.FEMALE, 2);
		}
		var man = world.approved(Sex.MALE, 2);
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(man.browser().get("/api/v1/candidates"))
			.bodyJson()
			.extractingPath("$.candidates.length()")
			.isEqualTo(5));

		for (int i = 0; i < PairingService.MAX_PENDING; i++) {
			assertThat(man.browser().post("/api/v1/candidates/" + firstCandidate(man) + "/interest", null)).hasStatusOk();
		}
		assertThat(man.browser().post("/api/v1/candidates/" + firstCandidate(man) + "/interest", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("interest.limit");
		// «Не подходит» лимитом не ограничено
		assertThat(man.browser().post("/api/v1/candidates/" + firstCandidate(man) + "/decline", null)).hasStatus(HttpStatus.NO_CONTENT);

		clock.advance(Duration.ofDays(14).plusMinutes(1));
		lifecycle.sweep();

		assertThat(man.browser().get("/api/v1/interests")).bodyJson().extractingPath("$.pending.length()").isEqualTo(0);
		assertThat(man.browser().post("/api/v1/candidates/" + firstCandidate(man) + "/interest", null)).hasStatusOk();
	}

	/**
	 * Два «интересно» в одну секунду. Без блокировки каждый не увидел бы ещё не сохранённый ответ
	 * другого, и пара бы не появилась. Здесь его ответ записан, но транзакция не завершена:
	 * её ответ обязан дождаться и только потом увидеть взаимность.
	 */
	@Test
	void twoInterestsAtTheSameMomentStillMakeAPair() throws Exception {
		var couple = world.couple();
		var man = new CurrentUser(couple[0].userId(), Role.PARTICIPANT, null);
		var woman = new CurrentUser(couple[1].userId(), Role.PARTICIPANT, null);
		long manId = world.profileOf(couple[0]);
		long womanId = world.profileOf(couple[1]);
		var second = Executors.newSingleThreadExecutor();
		try {
			Future<PairingService.Answer> hers = transactions.execute(status -> {
				assertThat(pairing.answer(man, womanId, true).mutual()).isFalse();
				var answer = second.submit(() -> pairing.answer(woman, manId, true));
				assertThatThrownBy(() -> answer.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return answer;
			});
			assertThat(hers.get(15, TimeUnit.SECONDS).mutual()).isTrue();
		}
		finally {
			second.shutdownNow();
		}
		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CALLING");
	}

	/** Интерес сгорел за 14 дней — людей можно предложить друг другу снова, и пара всё ещё возможна. */
	@Test
	void expiredInterestGivesSecondChance() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		long womanId = world.profileOf(woman);
		assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatusOk();

		clock.advance(Duration.ofDays(14).plusMinutes(1));
		lifecycle.sweep();

		// Он снова видит её; её ответ теперь ждёт его, потому что его интерес сгорел
		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).contains("\"number\":" + womanId + ",");
		assertThat(woman.browser().post("/api/v1/candidates/" + manId + "/interest", null)).hasStatusOk()
			.bodyJson()
			.extractingPath("$.mutual")
			.isEqualTo(false);
		assertThat(man.browser().post("/api/v1/candidates/" + womanId + "/interest", null)).hasStatusOk()
			.bodyJson()
			.extractingPath("$.mutual")
			.isEqualTo(true);
	}

	@Test
	void personWithoutApprovedProfileCannotAnswer() {
		var draft = world.withFilledProfile(Sex.MALE, 2);
		var woman = world.approved(Sex.FEMALE, 2);

		assertThat(draft.browser().post("/api/v1/candidates/" + world.profileOf(woman) + "/interest", null))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.not_active");
		assertThat(world.representative().browser().get("/api/v1/pairs")).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void deletedProfileClosesItsPairs() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);

		assertThat(couple[1].browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);

		var view = couple[0].browser().get("/api/v1/pairs");
		assertThat(view).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(view)).doesNotContain("Айжана");
		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("PROFILE_DELETED");
	}

	/**
	 * Отказ помнится за человеком, а не за номером анкеты. Раньше тот, кому отказали, удалял анкету,
	 * заводил новую — и снова попадал к тем же людям.
	 */
	@Test
	void declineSurvivesProfileRecreation() {
		var people = world.group(1, 2);
		Person man = people[0];
		Person refused = people[1];
		Person other = people[2];
		long oldId = world.profileOf(man);
		assertThat(refused.browser().post("/api/v1/candidates/" + oldId + "/decline", null)).hasStatus(HttpStatus.NO_CONTENT);

		long freshId = world.recreateProfile(man);
		matching.recomputeAll();

		assertThat(freshId).isNotEqualTo(oldId);
		var his = TestWorld.body(man.browser().get("/api/v1/candidates"));
		assertThat(his).contains("\"number\":" + world.profileOf(other) + ",")
			.doesNotContain("\"number\":" + world.profileOf(refused) + ",");
		assertThat(TestWorld.body(refused.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + freshId + ",");
		assertThat(TestWorld.body(other.browser().get("/api/v1/candidates"))).contains("\"number\":" + freshId + ",");
		// От удалённой анкеты не осталось ни ответов, ни заметок — только «этих двоих не сводить»
		assertThat(jdbc.sql("select count(*) from interests where from_profile_id = :id or to_profile_id = :id")
			.param("id", oldId)
			.query(Integer.class)
			.single()).isZero();
	}

	/** Тот, кто меняет ответы, до ночного пересчёта не видит и карточку совпадения в своей паре. */
	@Test
	void matchCardInPairIsHiddenWhileAnswersAreBeingChanged() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		world.pair(man, woman);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].match.percent").asNumber().isNotNull();

		assertThat(man.browser().put("/api/v1/profiles/" + world.profileOf(man) + "/answers/22", "{\"value\":5}"))
			.hasStatusOk();

		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].match").isNull();
		assertThat(his).bodyJson().extractingPath("$[0].other.name").isEqualTo("Айжана");
		matching.recomputeAll();
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].match.percent").asNumber().isNotNull();
	}

	@Autowired
	kg.kismet.matching.Matching matching;

	private static long firstCandidate(Person person) {
		return TestWorld.number(person.browser().get("/api/v1/candidates"), "number");
	}

}
