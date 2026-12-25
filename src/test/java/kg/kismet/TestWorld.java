package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.UnsupportedEncodingException;
import java.util.regex.Pattern;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import kg.kismet.identity.internal.StaffFixture;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Для тестов: быстро создаёт людей — менеджера, участника, участника с полной анкетой. */
@TestComponent
public class TestWorld {

	public static final String PASSWORD = "correct-horse-1";

	/** Человек в тесте: его «браузер», номер аккаунта, телефон и почта (она же логин). У менеджера телефона нет. */
	public record Person(TestClient browser, long userId, String phone, String email) {
	}

	private final MockMvcTester mvc;

	private final StaffFixture staff;

	private final TestMailbox mailbox;

	private static final java.util.concurrent.atomic.AtomicInteger COUPLES = new java.util.concurrent.atomic.AtomicInteger();

	/**
	 * Возрасты групп. Обычные анкеты тестов ищут супруга 20–35 лет, поэтому с группами они не
	 * пересекаются; а группы между собой — потому что каждая ищет ровно свой возраст.
	 */
	private static final int FIRST_GROUP_AGE = 37;

	private static final int LAST_GROUP_AGE = 80;

	/** Анкеты группы, которая заняла возраст в прошлый раз: возрастов 44, а групп в тестах больше. */
	private final java.util.Map<Integer, java.util.List<Long>> groupsByAge = new java.util.HashMap<>();

	private StaffFixture.Staff inviter;

	private Person chief;

	private final java.time.Clock clock;

	private final kg.kismet.profile.Profiles profiles;

	private final kg.kismet.matching.Matching matching;

	TestWorld(MockMvcTester mvc, StaffFixture staff, TestMailbox mailbox, java.time.Clock clock,
			kg.kismet.profile.Profiles profiles, kg.kismet.matching.Matching matching) {
		this.mailbox = mailbox;
		this.clock = clock;
		this.mvc = mvc;
		this.staff = staff;
		this.profiles = profiles;
		this.matching = matching;
	}

	public TestClient browser() {
		return new TestClient(mvc);
	}

	/** Менеджер, уже вошедший в панель. {@code sex == null} — главный менеджер. */
	public Person manager(Sex sex) {
		var email = TestClient.newEmail();
		var created = staff.create(sex == null ? Role.CHIEF_MANAGER : Role.MANAGER, sex, email, PASSWORD);
		var browser = browser();
		assertThat(browser.post("/api/admin/v1/auth/login", loginJson(email, PASSWORD))).hasStatusOk();
		return new Person(browser, created.id(), null, email);
	}

	public Person participant() {
		return register(false, TestClient.newPhone(), TestClient.newEmail());
	}

	/** Участник с заданными телефоном и почтой — проверить, что они свободны. */
	public Person participant(String phone, String email) {
		return register(false, phone, email);
	}

	public Person representative() {
		return register(true, TestClient.newPhone(), TestClient.newEmail());
	}

	/** Новый действующий код приглашения. */
	public String invite() {
		if (inviter == null) {
			inviter = staff.create(Role.MANAGER, Sex.FEMALE, TestClient.newEmail(), PASSWORD);
		}
		return staff.invite(inviter.id());
	}

	/** Регистрация в два шага, как на сайте: форма → письмо с кодом → та же форма с кодом. */
	private Person register(boolean forRelative, String phone, String email) {
		var browser = browser();
		var invite = invite();
		assertThat(browser.post("/api/v1/auth/register/code", registerJson(invite, email, phone, PASSWORD, forRelative, null)))
			.hasStatus(HttpStatus.NO_CONTENT);
		var result = browser.post("/api/v1/auth/register",
				registerJson(invite, email, phone, PASSWORD, forRelative, mailbox.code(email)));
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return new Person(browser, number(result, "id"), phone, email);
	}

	/** Форма регистрации. {@code emailCode == null} — первый шаг, кода из письма ещё нет. */
	public static String registerJson(String invite, String email, String phone, String password, boolean forRelative,
			String emailCode) {
		return """
				{"inviteCode":"%s","email":"%s","phone":"%s","password":"%s","forRelative":%s,"adult":true,"notMarried":true,"consents":["PROFILE"]%s}"""
			.formatted(invite, email, phone, password, forRelative,
					emailCode == null ? "" : ",\"emailCode\":\"" + emailCode + "\"");
	}

	public static String loginJson(String email, String password) {
		return "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password);
	}

	/**
	 * Человек по ссылке родственника называет почту, получает письмо с кодом и принимает анкету.
	 * Возвращает ответ на само принятие: тест решает, чего от него ждать.
	 */
	public MvcTestResult acceptClaim(TestClient browser, String token, String email, String password, String consents) {
		assertThat(browser.post("/api/v1/claims/" + token + "/code", "{\"email\":\"" + email + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		return browser.post("/api/v1/claims/" + token + "/accept", claimJson(email, mailbox.code(email), password, consents));
	}

	public static String claimJson(String email, String emailCode, String password, String consents) {
		return """
				{"email":"%s","emailCode":"%s","password":"%s","adult":true,"notMarried":true,"consents":%s}"""
			.formatted(email, emailCode, password, consents);
	}

	/** Создаёт человеку пустую анкету и возвращает её номер. */
	public long newProfile(Person person) {
		var result = person.browser().post("/api/v1/profiles", null);
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return number(result, "id");
	}

	/**
	 * Участник с заполненной анкетой и пройденным тестом (на все вопросы ответ {@code answer}),
	 * ещё не отправленной на проверку.
	 */
	public Person withFilledProfile(Sex sex, int answer) {
		return withFilledProfile(sex, answer, fullProfileJson(sex));
	}

	public Person withFilledProfile(Sex sex, int answer, String profileJson) {
		var person = participant();
		long profileId = newProfile(person);
		assertThat(person.browser().put("/api/v1/consents/RELIGION", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().put("/api/v1/profiles/" + profileId, profileJson)).hasStatusOk();
		answerAll(person, profileId, answer);
		assertThat(person.browser().put("/api/v1/consents/PHOTO", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().upload("/api/v1/profiles/" + profileId + "/photos", picture(640, 480)))
			.hasStatus(HttpStatus.CREATED);
		assertThat(person.browser().upload("/api/v1/profiles/" + profileId + "/photos?selfie=true", picture(480, 640)))
			.hasStatus(HttpStatus.CREATED);
		return person;
	}

	/** Номер своей анкеты человека. */
	public long profileOf(Person person) {
		return number(person.browser().get("/api/v1/profiles"), "id");
	}

	/** Двое, которые подходят только друг другу (у каждой такой пары свой возраст), и оба уже видят друг друга. */
	public Person[] couple() {
		return group(1, 1);
	}

	/**
	 * Несколько людей одного возраста, которым подходят только они сами: сначала парни, потом девушки.
	 * Возвращается, когда первый парень уже видит всех девушек среди кандидатов.
	 */
	public Person[] group(int men, int women) {
		var answers = new int[men + women];
		java.util.Arrays.fill(answers, 2);
		return group(men, answers);
	}

	/**
	 * То же, но каждый отвечает на все вопросы теста по-своему ({@code answers} — по одному числу на
	 * человека, сначала парни): так у пар получается разный процент. Возвращается, когда первый парень
	 * видит девушек — всех, если их не больше пяти, иначе пятерых.
	 */
	public Person[] group(int men, int[] answers) {
		int age = FIRST_GROUP_AGE + COUPLES.getAndIncrement() % (LAST_GROUP_AGE - FIRST_GROUP_AGE + 1);
		// Возрасты идут по кругу. Группу давно завершённого теста, занимавшую этот возраст, убираем
		// из подбора: иначе новой группе «подошли» бы и её люди
		retire(groupsByAge.remove(age));
		// День рождения считаем от «сегодня» теста: часы в тестах переводят вперёд, а возраст должен совпасть
		var birthDate = java.time.LocalDate.now(clock).minusYears(age).minusDays(40);
		var people = new Person[answers.length];
		for (int i = 0; i < people.length; i++) {
			var sex = i < men ? Sex.MALE : Sex.FEMALE;
			people[i] = approve(withFilledProfile(sex, answers[i], fullProfileJson(sex, age, birthDate)));
		}
		int women = answers.length - men;
		org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(() -> {
			var seen = people[0].browser().get("/api/v1/candidates");
			assertThat(seen).bodyJson().extractingPath("$.candidates.length()").isEqualTo(Math.min(women, 5));
			if (women <= 5) {
				for (int i = men; i < people.length; i++) {
					assertThat(body(seen)).contains("\"number\":" + profileOf(people[i]) + ",");
				}
			}
		});
		groupsByAge.put(age, java.util.Arrays.stream(people).map(this::profileOf).toList());
		return people;
	}

	/** Скрыть анкеты из подбора и стереть их из чужих списков кандидатов. Удалённым анкетам это не вредит. */
	private void retire(java.util.List<Long> profileIds) {
		if (profileIds == null) {
			return;
		}
		for (long profileId : profileIds) {
			profiles.setHidden(profileId, true);
			matching.recompute(profileId);
		}
	}

	/**
	 * Человек удаляет свою анкету и заводит новую с теми же данными (аккаунт остаётся прежним);
	 * новая анкета одобрена. Возвращает её номер.
	 */
	public long recreateProfile(Person person) {
		long old = profileOf(person);
		var view = body(person.browser().get("/api/v1/profiles/" + old));
		var fields = view.substring(view.indexOf("\"fields\":") + "\"fields\":".length(), view.length() - 1);
		assertThat(person.browser().delete("/api/v1/profiles/" + old)).hasStatus(HttpStatus.NO_CONTENT);
		long fresh = newProfile(person);
		assertThat(person.browser().put("/api/v1/profiles/" + fresh, fields)).hasStatusOk();
		answerAll(person, fresh, 2);
		assertThat(person.browser().upload("/api/v1/profiles/" + fresh + "/photos", picture(640, 480)))
			.hasStatus(HttpStatus.CREATED);
		assertThat(person.browser().upload("/api/v1/profiles/" + fresh + "/photos?selfie=true", picture(480, 640)))
			.hasStatus(HttpStatus.CREATED);
		approve(person);
		// Новая анкета занимает место прежней в своей группе. Иначе её не уберут из подбора, когда
		// возраст группы достанется другому тесту, и первый парень той группы увидит лишнюю девушку
		groupsByAge.replaceAll((age, ids) -> ids.stream().map(id -> id == old ? fresh : id).toList());
		return fresh;
	}

	/** Взаимный интерес двоих; возвращает номер пары. */
	public long pair(Person man, Person woman) {
		assertThat(man.browser().post("/api/v1/candidates/" + profileOf(woman) + "/interest", null)).hasStatusOk();
		var answer = woman.browser().post("/api/v1/candidates/" + profileOf(man) + "/interest", null);
		assertThat(answer).hasStatusOk().bodyJson().extractingPath("$.mutual").isEqualTo(true);
		return number(answer, "pairId");
	}

	/** Взаимный интерес и согласие обоих на обмен телефонами: телефоны открыты. Возвращает номер пары. */
	public long introduced(Person man, Person woman) {
		long pairId = pair(man, woman);
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		return pairId;
	}

	private Person approve(Person person) {
		long id = profileOf(person);
		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();
		approveByPhone(chief().browser(), id);
		return person;
	}

	/**
	 * Менеджер открыл номер, «дозвонился» по нему и одобрил анкету — теми же запросами, что и
	 * панель. Без отметки о звонке анкету не одобрить; у человека, чей номер уже подтверждён,
	 * отметка ничего не меняет.
	 */
	public void approveByPhone(TestClient manager, long profileId) {
		confirmPhone(manager, profileId);
		assertThat(manager.post("/api/admin/v1/reviews/" + profileId + "/approve", null)).hasStatus(HttpStatus.NO_CONTENT);
	}

	/** Менеджер открыл номер анкеты на проверке и отметил, что дозвонился по нему. */
	public void confirmPhone(TestClient manager, long profileId) {
		var shown = manager.get("/api/admin/v1/reviews/" + profileId + "/phone");
		assertThat(shown).hasStatusOk();
		String phone = com.jayway.jsonpath.JsonPath.read(body(shown), "$.phone");
		assertThat(manager.post("/api/admin/v1/reviews/" + profileId + "/phone/confirm", called(phone)))
			.hasStatus(HttpStatus.NO_CONTENT);
	}

	/** Тело запроса «номер подтверждён»: номер, по которому менеджер звонил. */
	public static String called(String phone) {
		return "{\"phone\":\"" + phone + "\"}";
	}

	/** Анкета человека заданного возраста, которому подходит только ровесник. */
	public static String fullProfileJson(Sex sex, int age, java.time.LocalDate birthDate) {
		return fullProfileJson(sex).replace("1998-05-20", birthDate.toString())
			.replace("\"partnerAgeFrom\":20,\"partnerAgeTo\":35", "\"partnerAgeFrom\":" + age + ",\"partnerAgeTo\":" + age);
	}

	/** Участник, чья анкета отправлена на проверку. */
	public Person submitted(Sex sex, int answer) {
		var person = withFilledProfile(sex, answer);
		assertThat(person.browser().post("/api/v1/profiles/" + profileOf(person) + "/submit", null)).hasStatusOk();
		return person;
	}

	/** Участник с одобренной анкетой: участвует в подборе. */
	public Person approved(Sex sex, int answer) {
		var person = submitted(sex, answer);
		approveByPhone(chief().browser(), profileOf(person));
		return person;
	}

	/** Главный менеджер, общий для теста. */
	public Person chief() {
		if (chief == null) {
			chief = manager(null);
		}
		return chief;
	}

	/** Настоящая картинка JPEG нужного размера. */
	public static byte[] picture(int width, int height) {
		var image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
		var g = image.createGraphics();
		g.setColor(new java.awt.Color(180, 140, 110));
		g.fillRect(0, 0, width, height);
		g.setColor(java.awt.Color.DARK_GRAY);
		g.fillOval(width / 4, height / 4, width / 2, height / 2);
		g.dispose();
		var out = new java.io.ByteArrayOutputStream();
		try {
			javax.imageio.ImageIO.write(image, "jpg", out);
		}
		catch (java.io.IOException e) {
			throw new IllegalStateException(e);
		}
		return out.toByteArray();
	}

	/** Отвечает на все видимые вопросы; повторяет, пока появляются новые (зависимые) вопросы. */
	public void answerAll(Person person, long profileId, int answer) {
		for (int round = 0; round < 3; round++) {
			var body = body(person.browser().get("/api/v1/profiles/" + profileId + "/questions"));
			var matcher = Pattern.compile("\\{\"question\":\\{\"id\":(\\d+),\"section\":\"\\w+\",\"kind\":\"(\\w+)\".*?\"asksImportance\":(true|false).*?\"answer\":(null|\\{)")
				.matcher(body);
			boolean answeredSomething = false;
			while (matcher.find()) {
				if (!matcher.group(4).equals("null")) {
					continue;
				}
				var json = "{\"value\":%d%s}".formatted(Math.min(answer, matcher.group(2).equals("SCALE5") ? 5 : 3),
						matcher.group(3).equals("true") ? ",\"importance\":1" : "");
				assertThat(person.browser().put("/api/v1/profiles/" + profileId + "/answers/" + matcher.group(1), json))
					.hasStatusOk();
				answeredSomething = true;
			}
			if (!answeredSomething) {
				return;
			}
		}
	}

	public static String fullProfileJson(Sex sex) {
		return """
				{"name":"%s","sex":"%s","birthDate":"1998-05-20","heightCm":172,"weightKg":68,
				 "region":"BISHKEK","district":"Свердловский район","birthRegion":"NARYN","education":"HIGHER",
				 "school":"КНУ","workField":"IT","occupation":"Инженер","languages":["KYRGYZ","RUSSIAN"],
				 "preferredLanguage":"KYRGYZ",
				 "maritalStatus":"NEVER_MARRIED","children":"NONE","readyToMarry":"IN_6_MONTHS","futureLiving":"CITY",
				 "topValues":["FAMILY","RELIGION","EDUCATION"],"ownMeans":"INCOME_NO_HOME","partnerMeans":"NOT_IMPORTANT",
				 "partnerAgeFrom":20,"partnerAgeTo":35,"partnerMarital":["NEVER_MARRIED","DIVORCED"],
				 "partnerWithChildren":false,"partnerReligionLevels":["BELIEVER_NOT_PRACTISING","PARTLY_PRACTISING","FULLY_PRACTISING"],
				 "partnerRegions":[],"about":"Спокойный человек, люблю горы.","healthNote":null}"""
			.formatted(sex == Sex.MALE ? "Азамат" : "Айжана", sex);
	}

	/**
	 * Тело успешного ответа. Статус проверяется здесь же: иначе проверка «в ответе нет такого-то
	 * текста» проходила бы и на ответе 401, 403 или 500 — в теле ошибки этого текста тоже нет.
	 */
	public static String body(MvcTestResult result) {
		assertThat(result.getResponse().getStatus()).as("статус ответа %s", raw(result)).isBetween(200, 299);
		return raw(result);
	}

	private static String raw(MvcTestResult result) {
		try {
			return result.getResponse().getContentAsString();
		}
		catch (UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Число из верхнего уровня JSON-ответа: {@code "id":123}. */
	public static long number(MvcTestResult result, String field) {
		var matcher = Pattern.compile("\"" + field + "\":(\\d+)").matcher(body(result));
		assertThat(matcher.find()).as("поле %s в ответе %s", field, body(result)).isTrue();
		return Long.parseLong(matcher.group(1));
	}

	public static String text(MvcTestResult result, String field) {
		var matcher = Pattern.compile("\"" + field + "\":\"([^\"]*)\"").matcher(body(result));
		assertThat(matcher.find()).as("поле %s в ответе %s", field, body(result)).isTrue();
		return matcher.group(1);
	}

}
