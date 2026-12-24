package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;
import kg.kismet.profile.ProfileChanged;
import kg.kismet.shared.Sex;

@IntegrationTest
@RecordApplicationEvents
class ProfileTests {

	/** События приложения, опубликованные за время одного теста. */
	@Autowired
	ApplicationEvents published;

	/**
	 * Одобренная анкета: правка «о себе» подбор не трогает, смена региона — пересчитывает. Форма
	 * сохраняется сама, пока человек печатает; без этого различия каждая буква запускала бы пересчёт
	 * анкеты со всеми анкетами другого пола.
	 */
	@Test
	void onlyChangesThatAffectMatchingAskForRecompute() {
		var person = world.approved(Sex.MALE, 2);
		long id = world.profileOf(person);
		var json = TestWorld.fullProfileJson(Sex.MALE);

		assertThat(person.browser().put("/api/v1/profiles/" + id, json.replace("люблю горы", "люблю горы и книги"))).hasStatusOk();
		assertThat(recomputesAskedFor(id)).isZero();

		assertThat(person.browser().put("/api/v1/profiles/" + id, json.replace("\"region\":\"BISHKEK\"", "\"region\":\"OSH_CITY\"")))
			.hasStatusOk();
		assertThat(recomputesAskedFor(id)).isEqualTo(1);
	}

	private long recomputesAskedFor(long profileId) {
		return published.stream(ProfileChanged.class).filter(event -> event.profileId() == profileId).count();
	}

	@Autowired
	TestWorld world;

	@Autowired
	ClaimService claims;

	@Autowired
	TestMailbox mailbox;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Test
	void draftIsSavedAsYouGoAndValidated() {
		var person = world.participant();
		long id = world.newProfile(person);
		var browser = person.browser();

		// Вторая своя анкета не создаётся
		assertThat(browser.post("/api/v1/profiles", null)).hasStatus(HttpStatus.CONFLICT);

		// Половина полей — уже сохраняется
		assertThat(browser.put("/api/v1/profiles/" + id, "{\"name\":\"Азамат\",\"heightCm\":172}")).hasStatusOk();
		var saved = assertThat(browser.get("/api/v1/profiles/" + id)).hasStatusOk().bodyJson();
		saved.extractingPath("$.fields.name").isEqualTo("Азамат");
		saved.extractingPath("$.status").isEqualTo("DRAFT");
		saved.extractingPath("$.access").isEqualTo("OWNER");

		assertThat(browser.put("/api/v1/profiles/" + id, "{\"heightCm\":20,\"birthDate\":\"2015-01-01\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.containsExactlyInAnyOrder("heightCm", "birthDate");
	}

	/**
	 * Язык общения — один из двух. Третий язык в это поле не записать (человек может говорить и
	 * по-турецки, но кандидату нужно знать, на русском или на кыргызском с ним разговаривать),
	 * а без него анкету не отправить на проверку.
	 */
	@Test
	void preferredLanguageIsOneOfTwoAndIsNeededToSubmit() {
		var person = world.participant();
		long id = world.newProfile(person);
		var browser = person.browser();

		assertThat(browser.put("/api/v1/profiles/" + id, "{\"preferredLanguage\":\"RUSSIAN\"}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.fields.preferredLanguage")
			.isEqualTo("RUSSIAN");
		assertThat(browser.put("/api/v1/profiles/" + id, "{\"preferredLanguage\":\"TURKISH\"}"))
			.hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(browser.get("/api/v1/profiles/" + id)).hasStatusOk()
			.bodyJson()
			.extractingPath("$.fields.preferredLanguage")
			.isEqualTo("RUSSIAN");

		browser.put("/api/v1/consents/RELIGION", null);
		var withoutLanguage = TestWorld.fullProfileJson(Sex.MALE).replace("\"preferredLanguage\":\"KYRGYZ\"", "\"preferredLanguage\":null");
		assertThat(browser.put("/api/v1/profiles/" + id, withoutLanguage)).hasStatusOk();
		assertThat(browser.get("/api/v1/profiles/" + id + "/missing")).hasStatusOk()
			.bodyJson()
			.extractingPath("$[?(@.code == 'required')].field")
			.asArray()
			.containsExactly("preferredLanguage");
	}

	@Test
	void contactsInFreeTextAreHidden() {
		var person = world.participant();
		long id = world.newProfile(person);

		assertThat(person.browser().put("/api/v1/profiles/" + id, "{\"about\":\"Звоните 0700 123 456 или @azamat_kg\"}"))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$.fields.about")
			.isEqualTo("Звоните *** или ***");
	}

	@Test
	void healthAndReligionNeedTheirOwnConsentAndAreStoredEncrypted() {
		var person = world.participant();
		long id = world.newProfile(person);
		var browser = person.browser();
		var sensitive = "{\"healthNote\":\"Ношу очки\",\"partnerReligionLevels\":[\"FULLY_PRACTISING\"]}";

		assertThat(browser.put("/api/v1/profiles/" + id, sensitive)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("consent.religion_required");
		browser.put("/api/v1/consents/RELIGION", null);
		assertThat(browser.put("/api/v1/profiles/" + id, sensitive)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("consent.health_required");
		browser.put("/api/v1/consents/HEALTH", null);
		assertThat(browser.put("/api/v1/profiles/" + id, sensitive)).hasStatusOk()
			.bodyJson()
			.extractingPath("$.fields.healthNote")
			.isEqualTo("Ношу очки");

		var stored = jdbc.sql("select health_sealed || partner_religion_sealed from profiles where id = :id")
			.param("id", id)
			.query(String.class)
			.single();
		assertThat(stored).doesNotContain("очки").doesNotContain("FULLY");

		// Отзыв согласия стирает данные сразу
		browser.delete("/api/v1/consents/HEALTH");
		assertThat(browser.get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.fields.healthNote").isNull();
	}

	@Test
	void submitNeedsFullProfileAndFinishedTest() {
		var person = world.participant();
		long id = world.newProfile(person);
		var browser = person.browser();

		assertThat(browser.post("/api/v1/profiles/" + id + "/submit", null)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.incomplete");

		browser.put("/api/v1/consents/RELIGION", null);
		assertThat(browser.put("/api/v1/profiles/" + id, TestWorld.fullProfileJson(Sex.MALE))).hasStatusOk();
		// Анкета полная, тест не пройден
		assertThat(browser.post("/api/v1/profiles/" + id + "/submit", null)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.errors[*].code")
			.asArray()
			.containsExactlyInAnyOrder("test.incomplete", "photo.required", "selfie.required");
		// То же самое кабинет узнаёт заранее, не отправляя анкету
		assertThat(browser.get("/api/v1/profiles/" + id + "/missing")).hasStatusOk()
			.bodyJson()
			.extractingPath("$[*].code")
			.asArray()
			.containsExactlyInAnyOrder("test.incomplete", "photo.required", "selfie.required");

		world.answerAll(person, id, 2);
		browser.put("/api/v1/consents/PHOTO", null);
		browser.upload("/api/v1/profiles/" + id + "/photos", TestWorld.picture(300, 200));
		browser.upload("/api/v1/profiles/" + id + "/photos?selfie=true", TestWorld.picture(200, 300));
		assertThat(browser.get("/api/v1/profiles/" + id + "/missing")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
		assertThat(browser.post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk()
			.bodyJson()
			.extractingPath("$.status")
			.isEqualTo("SUBMITTED");
		// Пока менеджер проверяет, менять нельзя; повторная отправка не проходит
		assertThat(browser.put("/api/v1/profiles/" + id, TestWorld.fullProfileJson(Sex.MALE))).hasStatus(HttpStatus.CONFLICT);
		assertThat(browser.post("/api/v1/profiles/" + id + "/submit", null)).hasStatus(HttpStatus.CONFLICT);
	}

	@Test
	void foreignProfileLooksLikeMissing() {
		var owner = world.participant();
		long id = world.newProfile(owner);
		var stranger = world.participant();

		assertThat(stranger.browser().get("/api/v1/profiles/" + id)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().put("/api/v1/profiles/" + id, "{\"name\":\"X\"}")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().get("/api/v1/profiles/" + id + "/questions")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().get("/api/v1/profiles/" + id + "/missing")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().delete("/api/v1/profiles/" + id)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(world.browser().get("/api/v1/profiles/" + id)).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	/** Родственник начинает анкету → менеджер отправляет ссылку → человек принимает → анкета его. */
	@Test
	void relativeStartsProfileAndPersonClaimsIt() {
		var relative = world.representative();
		var personPhone = TestClient.newPhone();
		var created = relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + personPhone + "\"}");
		assertThat(created).hasStatus(HttpStatus.CREATED).bodyJson().extractingPath("$.access").isEqualTo("REPRESENTATIVE_EDIT");
		long id = TestWorld.number(created, "id");

		// Общие поля — можно; здоровье и религия — нет; вопросы о характере не показаны
		assertThat(relative.browser().put("/api/v1/profiles/" + id, "{\"name\":\"Нурайым\",\"sex\":\"FEMALE\"}")).hasStatusOk();
		assertThat(relative.browser().put("/api/v1/profiles/" + id, "{\"healthNote\":\"x\"}")).hasStatus(HttpStatus.FORBIDDEN);
		var test = assertThat(relative.browser().get("/api/v1/profiles/" + id + "/questions")).hasStatusOk().bodyJson();
		test.extractingPath("$.ownerOnlyHidden").isEqualTo(true);
		test.extractingPath("$.items[*].question.section").asArray().containsOnly("FAMILY", "LIVING", "DAILY");
		assertThat(relative.browser().put("/api/v1/profiles/" + id + "/answers/10", "{\"value\":2,\"importance\":1}"))
			.hasStatusOk();
		assertThat(relative.browser().put("/api/v1/profiles/" + id + "/answers/20", "{\"value\":2}"))
			.hasStatus(HttpStatus.NOT_FOUND);
		// Опубликовать анкету родственник не может
		assertThat(relative.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatus(HttpStatus.FORBIDDEN);

		// Ссылку берёт менеджер девушек. Менеджеру парней ответ тот же, что и «такой анкеты нет»:
		// ему незачем знать, что она существует
		assertThat(world.manager(Sex.MALE).browser().post("/api/admin/v1/profiles/" + id + "/claim-link", null))
			.hasStatus(HttpStatus.NOT_FOUND);
		var link = world.manager(Sex.FEMALE).browser().post("/api/admin/v1/profiles/" + id + "/claim-link", null);
		assertThat(link).hasStatusOk().bodyJson().extractingPath("$.phone").isEqualTo(personPhone);
		var token = TestWorld.text(link, "path").substring("/claim/".length());

		var person = world.browser();
		assertThat(person.get("/api/v1/claims/" + token)).hasStatusOk().bodyJson().extractingPath("$.profileNumber").isEqualTo((int) id);
		assertThat(person.get("/api/v1/claims/wrong-token")).hasStatus(HttpStatus.NOT_FOUND);
		// Человек называет почту, которой будет входить, и получает на неё письмо с кодом. Без кода анкету не принять
		var personEmail = TestClient.newEmail();
		refused(person.post("/api/v1/claims/" + token + "/accept",
				TestWorld.claimJson(personEmail, "000000", "my-own-password", "[\"PROFILE\"]")), HttpStatus.UNPROCESSABLE_CONTENT,
				"email.code_invalid");
		refused(person.post("/api/v1/claims/wrong-token/code", "{\"email\":\"" + personEmail + "\"}"), HttpStatus.NOT_FOUND,
				"claim.invalid");
		refused(person.post("/api/v1/claims/" + token + "/code", "{\"email\":\"" + relative.email() + "\"}"), HttpStatus.CONFLICT,
				"email.taken");
		assertThat(world.acceptClaim(person, token, personEmail, "my-own-password", "[\"PROFILE\"]"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Человек вошёл и видит анкету как свою, с ответом родственника
		assertThat(person.get("/api/v1/profiles")).hasStatusOk().bodyJson().extractingPath("$[0].access").isEqualTo("OWNER");
		assertThat(person.get("/api/v1/profiles/" + id + "/questions")).bodyJson()
			.extractingPath("$.items[?(@.question.id==10)].answer.value")
			.asArray()
			.containsExactly(2);
		// Ссылка одноразовая; родственник теперь только смотрит
		assertThat(world.browser().get("/api/v1/claims/" + token)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(relative.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.access").isEqualTo("REPRESENTATIVE_VIEW");
		assertThat(relative.browser().put("/api/v1/profiles/" + id, "{\"name\":\"Другая\"}")).hasStatus(HttpStatus.FORBIDDEN);
		// Телефон из анкеты убран: он теперь только в аккаунте
		assertThat(jdbc.sql("select owner_phone_sealed is null and claim_token_hash is null from profiles where id = :id")
			.param("id", id)
			.query(Boolean.class)
			.single()).isTrue();
		assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(personEmail, "my-own-password")))
			.hasStatusOk();
	}

	/**
	 * Чего родственнику нельзя никогда: завести «свою» анкету, загрузить фото, скрыть анкету.
	 * А когда человек анкету принял — ещё и отвечать на тест и удалять её.
	 */
	@Test
	void relativeNeverActsAsOwner() {
		var relative = world.representative();
		// «Своей» анкеты у родственника нет: нужен телефон человека. А участник не заводит анкету «за другого»
		refused(relative.browser().post("/api/v1/profiles", null), HttpStatus.UNPROCESSABLE_CONTENT, "profile.owner_phone_required");
		refused(world.participant().browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"),
				HttpStatus.FORBIDDEN, "access.denied");
		long id = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");

		// Фото — это лицо и согласие самого человека; скрывать анкету тоже решает он
		relative.browser().put("/api/v1/consents/PHOTO", null);
		refused(relative.browser().upload("/api/v1/profiles/" + id + "/photos", TestWorld.picture(300, 200)), HttpStatus.FORBIDDEN,
				"access.denied");
		refused(relative.browser().put("/api/v1/profiles/" + id + "/hidden", "{\"hidden\":true}"), HttpStatus.FORBIDDEN, "access.denied");
		assertThat(jdbc.sql("select count(*) from photos where profile_id = :id").param("id", id).query(Long.class).single()).isZero();

		// Человек принимает анкету. Без согласия на обработку данных аккаунт не создаётся, ссылка остаётся рабочей
		var token = TestWorld.text(world.chief().browser().post("/api/admin/v1/profiles/" + id + "/claim-link", null), "path")
			.substring("/claim/".length());
		var person = world.browser();
		var personEmail = TestClient.newEmail();
		assertThat(person.post("/api/v1/claims/" + token + "/code", "{\"email\":\"" + personEmail + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		var emailCode = mailbox.code(personEmail);
		refused(person.post("/api/v1/claims/" + token + "/accept", TestWorld.claimJson(personEmail, emailCode, "my-own-password", "[]")),
				HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		// Отказ не погасил ни ссылку, ни код из письма
		assertThat(person.post("/api/v1/claims/" + token + "/accept",
				TestWorld.claimJson(personEmail, emailCode, "my-own-password", "[\"PROFILE\"]")))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Теперь родственник только смотрит
		refused(relative.browser().put("/api/v1/profiles/" + id + "/answers/10", "{\"value\":2,\"importance\":1}"), HttpStatus.FORBIDDEN,
				"access.denied");
		refused(relative.browser().delete("/api/v1/profiles/" + id), HttpStatus.FORBIDDEN, "access.denied");
		assertThat(person.get("/api/v1/profiles/" + id)).hasStatusOk().bodyJson().extractingPath("$.access").isEqualTo("OWNER");
		assertThat(person.get("/api/v1/profiles/" + id + "/questions")).bodyJson().extractingPath("$.answered").isEqualTo(0);
	}

	private static void refused(org.springframework.test.web.servlet.assertj.MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	/**
	 * Очередь менеджера «ждут согласия человека»: анкеты, начатые родственниками. Менеджер видит анкеты
	 * своего пола и те, где пол ещё не указан; принятая человеком анкета из очереди уходит.
	 */
	@Test
	void managerSeesProfilesAwaitingConsentOnlyOfOwnSide() {
		var relative = world.representative();
		long woman = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");
		assertThat(relative.browser().put("/api/v1/profiles/" + woman, "{\"name\":\"Нурайым\",\"sex\":\"FEMALE\"}")).hasStatusOk();
		long unknown = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");
		var womenManager = world.manager(Sex.FEMALE);

		assertThat(womenManager.browser().get("/api/admin/v1/claims")).hasStatusOk().bodyJson()
			.extractingPath("$[*].id")
			.asArray()
			.contains((int) woman, (int) unknown);
		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/claims")).bodyJson()
			.extractingPath("$[*].id")
			.asArray()
			.contains((int) unknown)
			.doesNotContain((int) woman);
		// В очереди только номер, пол и срок: ни имени, ни телефона
		var row = womenManager.browser().get("/api/admin/v1/claims");
		assertThat(row).bodyJson().extractingPath("$[?(@.id==" + woman + ")].sex").asArray().containsExactly("FEMALE");
		assertThat(TestWorld.body(row)).doesNotContain("Нурайым", "phone");
		assertThat(relative.browser().get("/api/admin/v1/claims")).hasStatus(HttpStatus.FORBIDDEN);

		var token = TestWorld.text(womenManager.browser().post("/api/admin/v1/profiles/" + woman + "/claim-link", null), "path")
			.substring("/claim/".length());
		assertThat(world.acceptClaim(world.browser(), token, TestClient.newEmail(), "my-own-password", "[\"PROFILE\"]"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(womenManager.browser().get("/api/admin/v1/claims")).bodyJson()
			.extractingPath("$[*].id")
			.asArray()
			.contains((int) unknown)
			.doesNotContain((int) woman);
	}

	@Test
	void declinedOrExpiredClaimDeletesProfileWithAnswers() {
		var relative = world.representative();
		long declined = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");
		long expired = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");
		relative.browser().put("/api/v1/profiles/" + expired + "/answers/11", "{\"value\":1,\"importance\":3}");
		var chief = world.manager(null);
		var token = TestWorld.text(chief.browser().post("/api/admin/v1/profiles/" + declined + "/claim-link", null), "path")
			.substring("/claim/".length());

		assertThat(world.browser().post("/api/v1/claims/" + token + "/decline", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(relative.browser().get("/api/v1/profiles/" + declined)).hasStatus(HttpStatus.NOT_FOUND);

		clock.advance(Duration.ofDays(13));
		claims.deleteExpired();
		assertThat(relative.browser().get("/api/v1/profiles/" + expired)).hasStatusOk();

		clock.advance(Duration.ofDays(1).plusMinutes(1));
		claims.deleteExpired();
		assertThat(relative.browser().get("/api/v1/profiles/" + expired)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(jdbc.sql("select count(*) from answers where profile_id = :id").param("id", expired).query(Long.class).single())
			.isZero();
	}

	/**
	 * Родственнику сайт не говорит, что номер уже зарегистрирован: иначе по одному номеру за раз
	 * можно было бы узнать, кто есть на сайте. Это видит менеджер, когда готовит ссылку.
	 */
	@Test
	void relativeIsNotToldThatPhoneIsRegisteredButManagerIs() {
		var relative = world.representative();
		var existing = world.participant();

		long known = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + existing.phone() + "\"}"), "id");
		long fresh = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");

		var chief = world.chief();
		var knownLink = chief.browser().post("/api/admin/v1/profiles/" + known + "/claim-link", null);
		assertThat(knownLink).hasStatusOk().bodyJson().extractingPath("$.phoneKnown").isEqualTo(true);
		assertThat(chief.browser().post("/api/admin/v1/profiles/" + fresh + "/claim-link", null)).bodyJson()
			.extractingPath("$.phoneKnown")
			.isEqualTo(false);
		// Принять такую анкету нельзя: аккаунт с этим номером уже есть
		var token = TestWorld.text(knownLink, "path").substring("/claim/".length());
		assertThat(world.acceptClaim(world.browser(), token, TestClient.newEmail(), "correct-horse-1", "[\"PROFILE\"]"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.taken");
	}

	/**
	 * По одной ссылке нельзя разослать письма кому угодно: не больше десяти. Письмо, которое не ушло,
	 * в счёт не идёт. Новая ссылка от менеджера начинает счёт заново.
	 */
	@Test
	void claimLinkSendsAtMostTenLetters() {
		var relative = world.representative();
		long id = TestWorld.number(
				relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");
		var chief = world.chief();
		var token = TestWorld.text(chief.browser().post("/api/admin/v1/profiles/" + id + "/claim-link", null), "path")
			.substring("/claim/".length());

		mailbox.broken(true);
		try {
			refused(askClaimCode(token, TestClient.newEmail()), HttpStatus.SERVICE_UNAVAILABLE, "mail.unavailable");
		}
		finally {
			mailbox.broken(false);
		}
		for (int letter = 1; letter <= ProfileRepository.MAX_CLAIM_CODES; letter++) {
			assertThat(askClaimCode(token, TestClient.newEmail())).as("письмо № %d", letter).hasStatus(HttpStatus.NO_CONTENT);
		}
		var eleventh = TestClient.newEmail();
		refused(askClaimCode(token, eleventh), HttpStatus.TOO_MANY_REQUESTS, "email.too_many");
		assertThat(mailbox.count(eleventh)).isZero();

		var fresh = TestWorld.text(chief.browser().post("/api/admin/v1/profiles/" + id + "/claim-link", null), "path")
			.substring("/claim/".length());
		refused(askClaimCode(token, eleventh), HttpStatus.NOT_FOUND, "claim.invalid");
		assertThat(world.acceptClaim(world.browser(), fresh, eleventh, "my-own-password", "[\"PROFILE\"]"))
			.hasStatus(HttpStatus.NO_CONTENT);
	}

	private org.springframework.test.web.servlet.assertj.MvcTestResult askClaimCode(String token, String email) {
		return world.browser().post("/api/v1/claims/" + token + "/code", "{\"email\":\"" + email + "\"}");
	}

	/** Согласие на анкету можно отозвать (анкета стирается). Новую без него не создать. */
	@Test
	void newProfileNeedsProfileConsent() {
		var person = world.participant();
		var relative = world.representative();
		assertThat(person.browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(relative.browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(person.browser().post("/api/v1/profiles", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("consent.profile_required");
		assertThat(relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("consent.profile_required");

		assertThat(person.browser().put("/api/v1/consents/PROFILE", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().post("/api/v1/profiles", null)).hasStatus(HttpStatus.CREATED);
	}

	@Test
	void relativeCannotOpenTooManyProfiles() {
		var relative = world.representative();

		for (int i = 0; i < ProfileService.MAX_RELATIVES; i++) {
			assertThat(relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"))
				.hasStatus(HttpStatus.CREATED);
		}
		assertThat(relative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.too_many");
	}

	@Test
	void withdrawingProfileConsentDeletesProfileAtOnce() {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = TestWorld.number(person.browser().get("/api/v1/profiles"), "id");

		assertThat(person.browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(person.browser().get("/api/v1/profiles")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
		assertThat(jdbc.sql("select (select count(*) from profiles where id = :id) + (select count(*) from answers where profile_id = :id)")
			.param("id", id)
			.query(Long.class)
			.single()).isZero();
	}

}
