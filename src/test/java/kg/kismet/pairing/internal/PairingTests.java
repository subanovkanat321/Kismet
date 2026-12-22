package kg.kismet.pairing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.shared.Sex;

@IntegrationTest
class PairingTests {

	@Autowired
	TestWorld world;

	@Autowired
	PairingService pairing;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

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
		pairing.sweep();

		assertThat(man.browser().get("/api/v1/interests")).bodyJson().extractingPath("$.pending.length()").isEqualTo(0);
		assertThat(man.browser().post("/api/v1/candidates/" + firstCandidate(man) + "/interest", null)).hasStatusOk();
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

	private static long firstCandidate(Person person) {
		return TestWorld.number(person.browser().get("/api/v1/candidates"), "number");
	}

}
