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
	PairRepository pairs;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	/**
	 * Главный путь: интерес → взаимный интерес (имя и фото) → два согласия самих людей → телефон.
	 * Менеджер в нём не участвует. На каждом шаге проверяется, что лишнее через API не отдаётся.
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
		assertThat(hisView).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(hisView).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(hisView).bodyJson().extractingPath("$[0].agreed").isEqualTo(false);
		// На решение — 14 дней с минуты, когда интерес стал взаимным
		assertThat(java.time.OffsetDateTime.parse(TestWorld.text(hisView, "decideBy")).toInstant())
			.isEqualTo(clock.instant().plus(Duration.ofDays(14)));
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

		// Менеджеру в этой паре делать нечего: его никто не звал, и телефон он открыть не может
		var womenManager = world.manager(Sex.FEMALE);
		assertThat(TestWorld.body(world.chief().browser().get("/api/admin/v1/pairs"))).doesNotContain("\"pairId\":" + pairId + ",");
		assertThat(womenManager.browser().get("/api/admin/v1/pairs/" + pairId)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("pair.nothing_to_do");

		// Она согласилась обменяться телефонами. Одного согласия мало, и он о нём не узнаёт
		var phones = "/api/v1/pairs/" + pairId + "/phones";
		assertThat(woman.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].agreed").isEqualTo(true);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		var stillWaiting = man.browser().get("/api/v1/pairs");
		assertThat(stillWaiting).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(stillWaiting).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(stillWaiting).bodyJson().extractingPath("$[0].agreed").isEqualTo(false);
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).doesNotContain("pair.introduced");
		// Повторное нажатие ничего не меняет: согласие в истории пары одно
		assertThat(woman.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(events(pairId, "AGREED_FEMALE")).isEqualTo(1);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");

		// Он согласился и оставил телефон родственника, который участвует в знакомстве
		assertThat(man.browser().post(phones, "{\"companionPhone\":\"0555 111 222\"}")).hasStatus(HttpStatus.NO_CONTENT);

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
		// Телефоны открыли сами люди: менеджер ни одного номера не видел
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'phone.viewed_by_manager' and subject_id in (:man, :woman)")
			.param("man", manId)
			.param("woman", womanId)
			.query(Long.class)
			.single()).isZero();
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.phone_agreed' and subject_id = :pair")
			.param("pair", pairId)
			.query(Long.class)
			.single()).isEqualTo(2);
		// После обмена согласие уже не отозвать: телефон у второго человека есть
		assertThat(woman.browser().delete(phones)).hasStatus(HttpStatus.CONFLICT).bodyJson().extractingPath("$.code").isEqualTo("pair.not_deciding");
	}

	private long events(long pairId, String type) {
		return jdbc.sql("select count(*) from pair_events where pair_id = :id and type = :type")
			.param("id", pairId)
			.param("type", type)
			.query(Long.class)
			.single();
	}

	/**
	 * Согласие можно отозвать, пока телефоны не открыты: вместе с ним стирается телефон родственника.
	 * Неверный номер родственника согласием не считается. Чужой человек в пару войти не может.
	 */
	@Test
	void agreementCanBeWithdrawnUntilPhonesOpen() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var phones = "/api/v1/pairs/" + pairId + "/phones";

		assertThat(woman.browser().post(phones, "{\"companionPhone\":\"12\"}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.invalid");
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].agreed").isEqualTo(false);

		assertThat(woman.browser().post(phones, "{\"companionPhone\":\"0555 333 444\"}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().delete(phones)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].agreed").isEqualTo(false);
		assertThat(jdbc.sql("select female_consent is null and female_companion_sealed is null from pairs where id = :id")
			.param("id", pairId)
			.query(Boolean.class)
			.single()).isTrue();
		// второй раз отзывать нечего — и в историю это не попадает
		assertThat(woman.browser().delete(phones)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(events(pairId, "AGREEMENT_WITHDRAWN_FEMALE")).isEqualTo(1);

		// Он согласился уже после её отзыва: согласие одно, телефоны закрыты
		assertThat(man.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();

		// Чужому человеку пара не видна ни для одного действия
		var stranger = world.approved(Sex.MALE, 2).browser();
		assertThat(stranger.post(phones, null)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.delete(phones)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.post("/api/v1/pairs/" + pairId + "/help", null)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.post("/api/v1/pairs/" + pairId + "/engaged", null)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();

		assertThat(woman.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isEqualTo(man.phone());
		// телефона родственника, который она отозвала вместе с согласием, у него нет
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].companionPhone").isNull();
	}

	/**
	 * За 14 дней согласились не оба — пара закрывается сама: имя и фото снова закрыты, причина людям не
	 * называется. Пара, где телефоны уже открыты, по сроку не закрывается.
	 */
	@Test
	void undecidedPairClosesAfter14Days() {
		var people = world.group(1, 2);
		Person man = people[0];
		Person woman = people[1];
		long womanPhoto = TestWorld.number(woman.browser().get("/api/v1/profiles/" + world.profileOf(woman) + "/photos"), "id");
		long undecided = world.pair(man, woman);
		long introduced = world.introduced(man, people[2]);
		assertThat(woman.browser().post("/api/v1/pairs/" + undecided + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);

		clock.advance(Duration.ofDays(14).minusMinutes(1));
		lifecycle.sweep();
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(man.browser().get("/api/v1/photos/" + womanPhoto)).hasStatusOk();

		clock.advance(Duration.ofMinutes(2));
		lifecycle.sweep();

		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(hers)).doesNotContain("EXPIRED").doesNotContain("Азамат");
		assertThat(man.browser().get("/api/v1/photos/" + womanPhoto)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", undecided).query(String.class).single())
			.isEqualTo("EXPIRED");
		for (var person : new Person[] { man, woman }) {
			assertThat(jdbc.sql("select count(*) from notifications where user_id = :user and code = 'pair.closed' and subject = :pair")
				.param("user", person.userId())
				.param("pair", undecided)
				.query(Long.class)
				.single()).isEqualTo(1);
		}
		// Согласие в закрытой паре уже не дать
		assertThat(man.browser().post("/api/v1/pairs/" + undecided + "/phones", null)).hasStatus(HttpStatus.CONFLICT);
		// Знакомство, где телефоны открыты, срок не трогает
		assertThat(jdbc.sql("select stage from pairs where id = :id").param("id", introduced).query(String.class).single())
			.isEqualTo("INTRODUCED");
		assertThat(people[2].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isEqualTo(man.phone());
	}

	/**
	 * «На меня давят» видит только тот, кто нажал. Для второго человека пара выглядит по-прежнему: он
	 * может согласиться, но телефоны не откроются, пока главный менеджер не вернёт пару. Согласие
	 * того, кто сообщил о давлении, снимается — после возврата его нужно дать заново.
	 */
	@Test
	void pressureReportIsInvisibleToOtherSideAndKeepsPhonesClosed() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var phones = "/api/v1/pairs/" + pairId + "/phones";
		assertThat(woman.browser().post(phones, "{\"companionPhone\":\"0555 333 444\"}")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}")).hasStatus(HttpStatus.NO_CONTENT);

		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		assertThat(hers).bodyJson().extractingPath("$[0].agreed").isEqualTo(false);
		assertThat(hers).bodyJson().extractingPath("$[0].other.name").isEqualTo("Азамат");
		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(TestWorld.body(his)).doesNotContain("ESCALATED").doesNotContain("pressure");
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).doesNotContain("pair.closed").doesNotContain("pressure");
		// Ей решать о телефонах сейчас нельзя; повторное сообщение ничего не меняет
		assertThat(woman.browser().post(phones, null)).hasStatus(HttpStatus.CONFLICT).bodyJson().extractingPath("$.code").isEqualTo("pair.not_deciding");
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(events(pairId, "PRESSURE_FEMALE")).isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.pressure_reported' and actor_id = :actor and subject_id = :pair")
			.param("actor", woman.userId())
			.param("pair", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
		// Он соглашается, как в обычной паре, — отказ выдал бы её. Телефоны не открываются
		assertThat(man.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(jdbc.sql("select stage from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("ESCALATED");

		// Дело видит только главный менеджер; менеджеру девушек оно не показывается
		assertThat(TestWorld.body(world.manager(Sex.FEMALE).browser().get("/api/admin/v1/pairs"))).doesNotContain("\"pairId\":" + pairId + ",");
		var chiefTasks = world.chief().browser().get("/api/admin/v1/pairs");
		assertThat(chiefTasks).bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")].task").asArray().containsExactly("ESCALATED");
		assertThat(chiefTasks).bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")].side").asArray().containsExactly("FEMALE");

		assertThat(world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Пара вернулась: его согласие осталось, её — снято вместе с телефоном родственника
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(jdbc.sql("select female_companion_sealed is null from pairs where id = :id").param("id", pairId).query(Boolean.class).single())
			.isTrue();
		assertThat(woman.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isEqualTo(woman.phone());
		// Когда телефоны открыты, сообщать о давлении поздно: есть «Остановить», блокировка и жалоба
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}")).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("pair.not_deciding");
	}

	/**
	 * Сватовство отмечают сами люди — оба. Отметка одного ничего не меняет: второго об этом спрашивают,
	 * и убрать из подбора чужую анкету в одиночку нельзя.
	 */
	@Test
	void engagementNeedsBothMarks() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var engaged = "/api/v1/pairs/" + pairId + "/engaged";

		// Пока телефоны не открыты, отмечать нечего
		assertThat(man.browser().post(engaged, null)).hasStatus(HttpStatus.CONFLICT).bodyJson().extractingPath("$.code").isEqualTo("pair.not_introduced");
		man.browser().post("/api/v1/pairs/" + pairId + "/phones", null);
		woman.browser().post("/api/v1/pairs/" + pairId + "/phones", null);

		assertThat(man.browser().post(engaged, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().post(engaged, null)).hasStatus(HttpStatus.NO_CONTENT);

		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].stage").isEqualTo("INTRODUCED");
		assertThat(his).bodyJson().extractingPath("$[0].engagedByMe").isEqualTo(true);
		assertThat(his).bodyJson().extractingPath("$[0].engagedByOther").isEqualTo(false);
		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].engagedByMe").isEqualTo(false);
		assertThat(hers).bodyJson().extractingPath("$[0].engagedByOther").isEqualTo(true);
		// Спросили только её, и один раз
		assertThat(notices(woman, "pair.engaged_asked", pairId)).isEqualTo(1);
		assertThat(notices(man, "pair.engaged_asked", pairId)).isZero();
		// Её анкета по-прежнему в подборе
		assertThat(woman.browser().get("/api/v1/profiles/" + world.profileOf(woman))).bodyJson().extractingPath("$.hidden").isEqualTo(false);

		// Он передумал — отметка снята
		assertThat(man.browser().delete(engaged)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].engagedByOther").isEqualTo(false);
		assertThat(man.browser().delete(engaged)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(events(pairId, "ENGAGED_UNMARK_MALE")).isEqualTo(1);

		assertThat(woman.browser().post(engaged, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("INTRODUCED");
		assertThat(man.browser().post(engaged, null)).hasStatus(HttpStatus.NO_CONTENT);

		for (var person : couple) {
			assertThat(person.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ENGAGED");
			assertThat(person.browser().get("/api/v1/profiles/" + world.profileOf(person))).bodyJson().extractingPath("$.hidden").isEqualTo(true);
			assertThat(person.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("HIDDEN");
			assertThat(notices(person, "pair.engaged", pairId)).isEqualTo(1);
		}
		// Отметку в состоявшемся сватовстве уже не снять: пару закрывает «Мы расстались»
		assertThat(man.browser().delete(engaged)).hasStatus(HttpStatus.CONFLICT);
	}

	private long notices(Person person, String code, long pairId) {
		return jdbc.sql("select count(*) from notifications where user_id = :user and code = :code and subject = :pair")
			.param("user", person.userId())
			.param("code", code)
			.param("pair", pairId)
			.query(Long.class)
			.single();
	}

	/** Сватовство: у обоих закрываются остальные пары и снимаются ждущие интересы — никто не ждёт зря. */
	@Test
	void engagementClosesOtherPairsAndWithdrawsWaitingInterests() {
		var people = world.group(1, 3);
		Person man = people[0];
		long engaged = world.introduced(man, people[1]);
		world.pair(man, people[2]);
		assertThat(people[3].browser().post("/api/v1/candidates/" + world.profileOf(man) + "/interest", null)).hasStatusOk();

		man.browser().post("/api/v1/pairs/" + engaged + "/engaged", null);
		assertThat(people[1].browser().post("/api/v1/pairs/" + engaged + "/engaged", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(people[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ENGAGED");
		var other = people[2].browser().get("/api/v1/pairs");
		assertThat(other).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(other)).doesNotContain("ENGAGED").doesNotContain("Азамат");
		assertThat(people[3].browser().get("/api/v1/interests")).bodyJson().extractingPath("$.pending.length()").isEqualTo(0);
	}

	/**
	 * После сватовства анкету скрывает сервис, и вернуть её в подбор одной кнопкой нельзя. Если
	 * сватовство не состоялось, человек сначала сам закрывает пару («мы расстались»).
	 */
	@Test
	void engagedProfileReturnsToMatchingOnlyAfterPairIsEnded() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		long pairId = world.pair(man, woman);
		woman.browser().post("/api/v1/pairs/" + pairId + "/phones", "{\"companionPhone\":\"0555 333 444\"}");
		man.browser().post("/api/v1/pairs/" + pairId + "/phones", "{\"companionPhone\":\"0555 111 222\"}");
		assertThat(companions(pairId)).isEqualTo(2);

		woman.browser().post("/api/v1/pairs/" + pairId + "/engaged", null);
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/engaged", null)).hasStatus(HttpStatus.NO_CONTENT);

		// Телефоны сопровождающих после сватовства не нужны и стёрты
		assertThat(companions(pairId)).isZero();
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/hidden", "{\"hidden\":false}")).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.engaged");
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("HIDDEN");

		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("ENGAGEMENT_ENDED");
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/hidden", "{\"hidden\":false}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.hidden")
			.isEqualTo(false);
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
	}

	/** Пара закрыта — телефоны сопровождающих стираются у обоих: закрытой паре они не нужны. */
	@Test
	void closedPairKeepsNoCompanionPhones() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		couple[0].browser().post("/api/v1/pairs/" + pairId + "/phones", "{\"companionPhone\":\"0555 111 222\"}");
		couple[1].browser().post("/api/v1/pairs/" + pairId + "/phones", "{\"companionPhone\":\"0555 333 444\"}");
		assertThat(companions(pairId)).isEqualTo(2);

		assertThat(couple[1].browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(companions(pairId)).isZero();
	}

	private int companions(long pairId) {
		return jdbc.sql("""
				select (male_companion_sealed is not null)::int + (female_companion_sealed is not null)::int
				from pairs where id = :id""").param("id", pairId).query(Integer.class).single();
	}

	/** На третий день после обмена телефонами сайт спрашивает каждого, встретились ли они; ответ второму не виден. */
	@Test
	void afterIntroductionSiteAsksAboutMeeting() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.introduced(man, woman);

		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].askMet").isEqualTo(false);

		clock.advance(Duration.ofDays(3).plusMinutes(1));
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].askMet").isEqualTo(true);
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/met", "{\"answer\":\"YES\"}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].askMet").isEqualTo(false);
		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].askMet").isEqualTo(true);
		assertThat(hers).bodyJson().extractingPath("$[0].myMetAnswer").isNull();

		// Менеджер сам паре не звонит ни на 7-й, ни на 30-й день: дел по ней у него нет
		clock.advance(Duration.ofDays(30));
		lifecycle.sweep();
		assertThat(TestWorld.body(world.chief().browser().get("/api/admin/v1/pairs"))).doesNotContain("\"pairId\":" + pairId + ",");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("INTRODUCED");
	}

	/**
	 * Пару закрывают двое сразу: она нажала «остановить», а он в ту же секунду её заблокировал. Оба
	 * успели прочитать пару открытой, но закрывает её только первый: одна причина, одна запись в
	 * истории и по одному сообщению каждому.
	 */
	@Test
	void pairClosedByTwoAtOnceIsClosedOnce() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		// так пару видит каждый из двоих: она ещё открыта
		var seenOpen = pairs.find(pairId).orElseThrow();

		lifecycle.close(seenOpen, couple[1].userId(), "STOPPED");
		lifecycle.close(seenOpen, couple[0].userId(), "BLOCKED");

		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("STOPPED");
		assertThat(events(pairId, "CLOSED")).isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.closed' and subject_id = :id")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
		for (var person : couple) {
			assertThat(notices(person, "pair.closed", pairId)).isEqualTo(1);
		}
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
		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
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
