package kg.kismet.notify.internal;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.identity.Accounts;
import kg.kismet.notify.Notifications;
import kg.kismet.shared.Sex;

/**
 * Письмо «В кабинете есть новости». Расписание в тестах не срабатывает (config/application.yaml):
 * тест сам переводит часы и сам зовёт {@link NewsMail#deliver()}.
 */
@IntegrationTest
class NewsMailTests {

	/** Чуть больше получаса: столько сообщение лежит непрочитанным, прежде чем о нём напишут. */
	private static final Duration RIPE = Duration.ofMinutes(31);

	@Autowired
	TestWorld world;

	@Autowired
	MutableClock clock;

	@Autowired
	TestMailbox mailbox;

	@Autowired
	NewsMail newsMail;

	@Autowired
	Notifications notifications;

	@Autowired
	Accounts accounts;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	@Value("${kismet.brand}")
	String brand;

	/**
	 * Часы и база у тестов общие, и в базе полно людей из других тестов с непрочитанными сообщениями.
	 * К началу каждого теста им всем письма уже ушли — дальше речь только о людях этого теста.
	 */
	@BeforeEach
	void settle() {
		clock.advance(RIPE);
		deliverAll();
	}

	@AfterEach
	void repairMail() {
		mailbox.repair();
	}

	@Test
	void letterComesAfterHalfAnHourAndTellsNoDetails() {
		// Сообщение «анкета одобрена» — от менеджера: сам человек в это время не на сайте
		var person = world.approved(Sex.FEMALE, 3);

		clock.advance(Duration.ofMinutes(29));
		newsMail.deliver();
		assertThat(news(person)).isZero();

		// Ровно полчаса
		clock.advance(Duration.ofMinutes(1));
		newsMail.deliver();
		assertThat(news(person)).isEqualTo(1);
		var letter = mailbox.next(person.email());
		assertThat(letter.subject()).isEqualTo(brand + ": в кабинете есть новости");
		// Адрес сайта задан с косой чертой на конце — в ссылке она одна
		assertThat(letter.text()).contains("на сайте " + brand + " есть новое сообщение")
			.contains("\nhttps://kismet.test/inbox\n")
			.contains("«Настройки» → «Письма»");
		// Ни слова о том, что случилось: в письме нет ни одного числа (номера анкеты, пары, телефона)
		// и нет кода сообщения
		assertThat(letter.text()).doesNotContainPattern("\\d").doesNotContain("approved");

		// Сообщение так и лежит непрочитанным, но второй раз о нём не пишут — ни через час, ни через два дня
		clock.advance(Duration.ofHours(1));
		newsMail.deliver();
		clock.advance(Duration.ofDays(2));
		newsMail.deliver();
		assertThat(news(person)).isEqualTo(1);
	}

	@Test
	void noLetterAboutNewsThePersonHasSeenOnTheSite() {
		var sawBadge = world.approved(Sex.FEMALE, 3);
		var openedList = world.approved(Sex.FEMALE, 3);
		var readAll = world.approved(Sex.FEMALE, 3);
		var away = world.approved(Sex.FEMALE, 3);

		// Первый увидел число у слова «Сообщения», второй открыл список, третий отметил всё прочитанным
		assertThat(sawBadge.browser().get("/api/v1/notifications/unread")).hasStatusOk();
		assertThat(openedList.browser().get("/api/v1/notifications")).hasStatusOk();
		assertThat(readAll.browser().post("/api/v1/notifications/read", null)).hasStatus(HttpStatus.NO_CONTENT);

		clock.advance(RIPE);
		newsMail.deliver();

		assertThat(news(sawBadge)).isZero();
		assertThat(news(openedList)).isZero();
		assertThat(news(readAll)).isZero();
		assertThat(news(away)).isEqualTo(1);
	}

	/**
	 * Значок спрашивают раз в минуту с каждой открытой вкладки. Отметку «видел» получают только
	 * сообщения, которые в эту минуту лежали в кабинете: то, что пришло после вопроса, человек
	 * не видел, и о нём напишут. Пока непрочитанного нет, вопрос в базу ничего не пишет.
	 */
	@Test
	void askingBeforeTheMessageDoesNotCountAsSeeingIt() {
		var person = world.submitted(Sex.FEMALE, 3);

		assertThat(person.browser().get("/api/v1/notifications/unread")).bodyJson().extractingPath("$.unread").isEqualTo(0);
		assertThat(person.browser().get("/api/v1/notifications")).bodyJson().extractingPath("$.unread").isEqualTo(0);
		assertThat(jdbc.sql("select count(*) from news_mail where user_id = :user")
			.param("user", person.userId())
			.query(Integer.class)
			.single()).isZero();

		// Через минуту анкету одобрили: это сообщение пришло уже после вопроса
		clock.advance(Duration.ofMinutes(1));
		world.approveByPhone(world.chief().browser(), world.profileOf(person));
		clock.advance(RIPE);
		newsMail.deliver();

		assertThat(news(person)).isEqualTo(1);
	}

	/**
	 * Взаимный интерес: сообщение получают оба, но второй сам только что нажал «Интересно» и видит
	 * результат на экране. Письмо нужно только первому.
	 */
	@Test
	void ownActionNeedsNoLetter() {
		var couple = world.couple();
		var man = couple[0];
		var woman = couple[1];
		// Об одобрении анкеты оба уже знают: дальше считаем только письма о паре
		seeBadge(man);
		seeBadge(woman);

		clock.advance(Duration.ofMinutes(1));
		world.pair(man, woman);
		clock.advance(RIPE);
		newsMail.deliver();

		assertThat(news(man)).isEqualTo(1);
		assertThat(news(woman)).isZero();
	}

	/**
	 * Своё действие закрывает только своё сообщение. Девушке пришло сообщение, которого она ещё
	 * не видела (значок сайт спрашивает раз в минуту), и тут же она сама нажала «Интересно». О паре
	 * она знает, о первом сообщении — нет: если она сейчас закроет сайт, письмо ей нужно.
	 */
	@Test
	void ownActionDoesNotHideOtherNews() {
		var couple = world.couple();
		var man = couple[0];
		var woman = couple[1];
		seeBadge(man);
		seeBadge(woman);

		clock.advance(Duration.ofMinutes(1));
		notifications.send(woman.userId(), "pair.introduced", 1L);
		clock.advance(Duration.ofSeconds(20));
		world.pair(man, woman);
		clock.advance(RIPE);
		newsMail.deliver();

		assertThat(news(woman)).isEqualTo(1);
	}

	/**
	 * Проход идёт не мгновенно: пока уходит письмо одному человеку, другой успевает открыть сайт
	 * и увидеть своё сообщение. Письмо ему уже не нужно — каждого берём из базы заново, прямо перед
	 * его письмом, а не по списку, составленному в начале прохода.
	 */
	@Test
	void whoSawTheMessageDuringThePassGetsNoLetter() {
		var first = world.approved(Sex.FEMALE, 3);
		clock.advance(Duration.ofMinutes(1));
		var second = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		// Сообщение первой старше — ей пишут раньше. Пока её письмо «уходит», вторая открывает сайт
		mailbox.whileSendingTo(first.email(), () -> seeBadge(second));

		newsMail.deliver();

		assertThat(news(first)).isEqualTo(1);
		assertThat(news(second)).isZero();
	}

	@Test
	void oneLetterForSeveralMessages() {
		var couple = world.couple();
		var man = couple[0];
		// У парня два непрочитанных сообщения: анкета одобрена и взаимный интерес
		world.pair(man, couple[1]);
		assertThat(unread(man)).isEqualTo(2);

		clock.advance(RIPE);
		newsMail.deliver();
		newsMail.deliver();

		assertThat(news(man)).isEqualTo(1);
	}

	/**
	 * Пока человек не зашёл на сайт, писем не больше одного в сутки. Зашёл — следующее событие снова
	 * даст письмо через полчаса: о том, что случилось после его визита, он ещё не знает.
	 */
	@Test
	void nextLetterWaitsADayUnlessThePersonVisited() {
		var couple = world.couple();
		var man = couple[0];
		var woman = couple[1];
		clock.advance(RIPE);
		newsMail.deliver();
		assertThat(news(man)).isEqualTo(1);

		// Новое событие через несколько минут после письма; на сайт он не заходил
		clock.advance(Duration.ofMinutes(5));
		long pairId = world.pair(man, woman);
		clock.advance(Duration.ofHours(23));
		newsMail.deliver();
		assertThat(news(man)).isEqualTo(1);

		// Сутки после первого письма прошли
		clock.advance(Duration.ofHours(1));
		newsMail.deliver();
		assertThat(news(man)).isEqualTo(2);

		// Через десять минут он зашёл на сайт и согласился обменяться телефонами; ещё через пять согласилась и она
		clock.advance(Duration.ofMinutes(10));
		seeBadge(man);
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		clock.advance(Duration.ofMinutes(5));
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		clock.advance(Duration.ofMinutes(29));
		newsMail.deliver();
		assertThat(news(man)).isEqualTo(2);

		// Сообщению «телефоны открыты» полчаса — письмо уходит, хотя после второго не прошло и часа
		clock.advance(Duration.ofMinutes(2));
		newsMail.deliver();
		assertThat(news(man)).isEqualTo(3);
	}

	/**
	 * «Был на сайте» — это и «прочитал сообщения», даже если число у слова «Сообщения» он перед этим
	 * не спрашивал: после письма человек всё прочитал, и о следующем событии ему пишут через
	 * полчаса, а не через сутки.
	 */
	@Test
	void readingMessagesCountsAsVisit() {
		var person = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		newsMail.deliver();
		assertThat(news(person)).isEqualTo(1);

		clock.advance(Duration.ofMinutes(10));
		assertThat(person.browser().post("/api/v1/notifications/read", null)).hasStatus(HttpStatus.NO_CONTENT);
		clock.advance(Duration.ofMinutes(5));
		notifications.send(person.userId(), "pair.created", 1L);
		clock.advance(RIPE);
		newsMail.deliver();

		assertThat(news(person)).isEqualTo(2);
	}

	@Test
	void lettersCanBeTurnedOffInSettings() {
		var person = world.approved(Sex.MALE, 3);
		var other = world.approved(Sex.MALE, 3);
		assertThat(person.browser().get("/api/v1/notifications/mail")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.enabled")
			.isEqualTo(true);

		// Пустой запрос ничего не выключает
		assertThat(person.browser().put("/api/v1/notifications/mail", "{}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(person.browser().get("/api/v1/notifications/mail")).bodyJson().extractingPath("$.enabled").isEqualTo(true);

		assertThat(person.browser().put("/api/v1/notifications/mail", "{\"enabled\":false}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.enabled")
			.isEqualTo(false);
		assertThat(person.browser().get("/api/v1/notifications/mail")).bodyJson().extractingPath("$.enabled").isEqualTo(false);
		clock.advance(RIPE);
		newsMail.deliver();
		// Выключил один — второму письма идут по-прежнему
		assertThat(news(person)).isZero();
		assertThat(news(other)).isEqualTo(1);
		// Сообщение в кабинете при этом никуда не делось
		assertThat(unread(person)).isEqualTo(1);

		// Включил снова — письма идут: о сообщении, которое он так и не видел, напишут в ближайший проход
		assertThat(person.browser().put("/api/v1/notifications/mail", "{\"enabled\":true}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.enabled")
			.isEqualTo(true);
		newsMail.deliver();
		assertThat(news(person)).isEqualTo(1);

		// Настройка — только для вошедшего участника
		assertThat(world.browser().get("/api/v1/notifications/mail")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.chief().browser().put("/api/v1/notifications/mail", "{\"enabled\":false}"))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	/**
	 * Почтовый сервер не принял письмо. Попытка не считается отправкой: через час письмо уходит.
	 * Раньше чем через час этому человеку не пишут — иначе неотвечающий сервер дёргали бы каждые пять минут.
	 */
	@Test
	void failedLetterIsRetriedInAnHourAndNotLost() {
		var person = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		onlyThesePeopleWait(person);

		mailbox.broken(true);
		assertThat(newsMail.deliver()).isZero();
		mailbox.broken(false);
		assertThat(news(person)).isZero();

		clock.advance(Duration.ofMinutes(59));
		newsMail.deliver();
		assertThat(news(person)).isZero();

		clock.advance(Duration.ofMinutes(1));
		newsMail.deliver();
		assertThat(news(person)).isEqualTo(1);
	}

	/**
	 * Один ящик перестал принимать письма (удалён, переполнен), а почтовый сервер работает. Проход
	 * обрывается на первой неудаче, поэтому хозяин такого ящика идёт в очереди последним: иначе он,
	 * со своим самым старым сообщением, раз в час задерживал бы письма всем, кто стоит за ним.
	 */
	@Test
	void deadMailboxDoesNotHoldUpOthers() {
		var dead = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		onlyThesePeopleWait(dead);
		mailbox.refuses(dead.email(), true);
		assertThat(newsMail.deliver()).isZero();

		// Через час ему пора пробовать снова, а тем временем сообщение получил другой человек.
		// Сообщение первого старше, но письмо второму уходит в том же проходе
		clock.advance(Duration.ofMinutes(20));
		var alive = world.approved(Sex.FEMALE, 3);
		clock.advance(Duration.ofMinutes(40));
		newsMail.deliver();
		assertThat(news(alive)).isEqualTo(1);
		assertThat(news(dead)).isZero();

		// Ящик снова принимает письма — через час письмо уходит и ему: оно не потерялось
		mailbox.refuses(dead.email(), false);
		clock.advance(Duration.ofHours(1));
		newsMail.deliver();
		assertThat(news(dead)).isEqualTo(1);
	}

	/**
	 * Двоим не удалось отправить письмо. У того, чьё сообщение старше, попытка была недавно — ему
	 * ещё рано; у второго час уже прошёл. Первый не должен заслонять второго: тех, кому рано, задача
	 * не берёт вовсе, а не «берёт первого по очереди и на нём кончает проход».
	 */
	@Test
	void recentFailureDoesNotHoldUpThoseWhoseHourHasPassed() {
		var early = world.approved(Sex.FEMALE, 3);
		clock.advance(Duration.ofMinutes(1));
		var late = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		onlyThesePeopleWait(early, late);
		mailbox.refuses(early.email(), true);
		mailbox.refuses(late.email(), true);

		// Сначала не удалось письмо второму: первый в это время письма выключил
		assertThat(early.browser().put("/api/v1/notifications/mail", "{\"enabled\":false}")).hasStatusOk();
		assertThat(newsMail.deliver()).isZero();
		assertThat(tried(late)).isEqualTo(1);
		// Через полчаса первый включил письма — не удалось и ему
		clock.advance(Duration.ofMinutes(30));
		assertThat(early.browser().put("/api/v1/notifications/mail", "{\"enabled\":true}")).hasStatusOk();
		assertThat(newsMail.deliver()).isZero();
		assertThat(tried(early)).isEqualTo(1);

		// Ещё через полчаса второму пора пробовать снова, первому — рано. Ящики уже принимают письма
		mailbox.refusesNobody();
		clock.advance(Duration.ofMinutes(31));
		newsMail.deliver();
		assertThat(news(late)).isEqualTo(1);
		assertThat(news(early)).isZero();

		// А ещё через полчаса письмо уходит и первому
		clock.advance(Duration.ofMinutes(30));
		newsMail.deliver();
		assertThat(news(early)).isEqualTo(1);
	}

	/**
	 * Почтовый сервер не отвечает: проход кончается на первом же письме. Отметка о попытке остаётся
	 * только у одного человека — остальным напишут в следующий проход, а не через час.
	 */
	@Test
	void passEndsAtTheFirstFailure() {
		var one = world.approved(Sex.FEMALE, 3);
		var two = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		onlyThesePeopleWait(one, two);

		mailbox.broken(true);
		assertThat(newsMail.deliver()).isZero();
		mailbox.broken(false);
		assertThat(tried(one) + tried(two)).isEqualTo(1);

		// Почта заработала: одному письмо уходит в следующий же проход, другому — через час после попытки
		newsMail.deliver();
		assertThat(news(one) + news(two)).isEqualTo(1);
		clock.advance(Duration.ofHours(1));
		newsMail.deliver();
		assertThat(news(one)).isEqualTo(1);
		assertThat(news(two)).isEqualTo(1);
	}

	/**
	 * Приложение запущено в двух экземплярах, и оба в одну секунду видят, что человеку пора написать.
	 * Первый уже занял его под письмо (или уже написал, или человек сам только что выключил письма) —
	 * второй, дождавшись строки, видит её изменённой и отступает. Письмо не уходит дважды.
	 */
	@Test
	void secondCopyOfTheAppDoesNotWriteAgain() throws Exception {
		var claimed = world.approved(Sex.FEMALE, 3);
		var written = world.approved(Sex.FEMALE, 3);
		var turnedOff = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);
		onlyThesePeopleWait(claimed, written, turnedOff);

		// По одному человеку за проход: проход, которому человека не досталось, на этом кончается
		changedMeanwhile(claimed, "tried_at = :now");
		changedMeanwhile(written, "sent_at = :now");
		changedMeanwhile(turnedOff, "enabled = false");

		assertThat(news(claimed)).isZero();
		assertThat(news(written)).isZero();
		assertThat(news(turnedOff)).isZero();
	}

	/**
	 * Строку человека в {@code news_mail} меняет «другой экземпляр», и изменение ещё не записано
	 * окончательно. Проход рассылки в эту секунду видит прежнюю строку, считает, что человеку пора
	 * написать, и ждёт. Изменение записано — проход видит новую строку.
	 */
	private void changedMeanwhile(Person person, String change) throws Exception {
		try (var worker = Executors.newSingleThreadExecutor()) {
			Future<Integer> pass = transactions.execute(tx -> {
				jdbc.sql("update news_mail set " + change + " where user_id = :user")
					.param("user", person.userId())
					.param("now", OffsetDateTime.now(clock))
					.update();
				Future<Integer> second = worker.submit(() -> newsMail.deliver());
				assertThatThrownBy(() -> second.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return second;
			});
			pass.get(15, TimeUnit.SECONDS);
		}
	}

	/** Почта не настроена (ноутбук): задача ничего не пробует, и попыток, которые отложили бы письмо на час, нет. */
	@Test
	void withoutMailNothingIsTried() {
		var person = world.approved(Sex.FEMALE, 3);
		clock.advance(RIPE);

		mailbox.ready(false);
		assertThat(newsMail.deliver()).isZero();
		assertThat(news(person)).isZero();

		mailbox.ready(true);
		newsMail.deliver();
		assertThat(news(person)).isEqualTo(1);
	}

	/**
	 * Писать некому: аккаунт закрыт менеджером, это сотрудник (кабинета, куда зовёт письмо, у него нет)
	 * или аккаунт удалён. К таким сообщениям задача больше не возвращается. Письмом это не считается:
	 * аккаунт открыли снова — о новом сообщении человеку напишут через полчаса, а не через сутки.
	 */
	@Test
	void closedAccountsAndStaffGetNoLetter() {
		var blocked = world.approved(Sex.MALE, 3);
		var brief = world.approved(Sex.MALE, 3);
		var deleted = world.approved(Sex.MALE, 3);
		var manager = world.manager(Sex.MALE);
		accounts.block(manager.userId(), blocked.userId());
		accounts.block(manager.userId(), brief.userId());
		notifications.send(manager.userId(), "report.resolved", 1L);
		// Удалённый выключал письма: от него не остаётся и этой строки
		assertThat(deleted.browser().put("/api/v1/notifications/mail", "{\"enabled\":false}")).hasStatusOk();
		assertThat(deleted.browser().post("/api/v1/auth/account/delete", "{\"password\":\"" + TestWorld.PASSWORD + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(jdbc.sql("select count(*) from news_mail where user_id = :user")
			.param("user", deleted.userId())
			.query(Integer.class)
			.single()).isZero();
		// Сообщение удалённому аккаунту: например, разобрана жалоба, которую человек успел подать
		notifications.send(deleted.userId(), "report.resolved", 1L);

		clock.advance(RIPE);
		deliverAll();

		assertThat(news(blocked)).isZero();
		assertThat(news(brief)).isZero();
		assertThat(news(deleted)).isZero();
		assertThat(mailbox.count(manager.email())).isZero();
		// Оба аккаунта открыли снова. Одному сразу пришло новое сообщение — письмо о нём уходит через
		// полчаса: письма ему не было и неудачи тоже, так что ни суток, ни часа ждать не нужно
		accounts.unblock(manager.userId(), blocked.userId());
		accounts.unblock(manager.userId(), brief.userId());
		notifications.send(brief.userId(), "appeal.cancelled", null);
		clock.advance(RIPE);
		deliverAll();
		assertThat(news(brief)).isEqualTo(1);
		// О старом сообщении письма уже не будет: оно «обработано»
		assertThat(news(blocked)).isZero();
		clock.advance(Duration.ofHours(2));
		deliverAll();
		assertThat(news(blocked)).isZero();

		// А о новом сообщении — например, что блокировку отменили — письмо уходит через полчаса
		notifications.send(blocked.userId(), "appeal.cancelled", null);
		clock.advance(RIPE);
		deliverAll();
		assertThat(news(blocked)).isEqualTo(1);
	}

	@Test
	void letterIsInTheLanguageOfTheSite() {
		var person = world.approved(Sex.FEMALE, 3);
		assertThat(person.browser().put("/api/v1/auth/language", "{\"language\":\"ky\"}")).hasStatus(HttpStatus.NO_CONTENT);

		clock.advance(RIPE);
		newsMail.deliver();

		var letter = mailbox.next(person.email());
		assertThat(letter.subject()).isEqualTo(brand + ": кабинетте жаңылык бар");
		assertThat(letter.text()).contains("Саламатсызбы!").contains("https://kismet.test/inbox").doesNotContainPattern("\\d");
	}

	/** Сколько писем о новостях пришло человеку: всё, кроме письма с кодом при регистрации. */
	private int news(Person person) {
		return mailbox.count(person.email()) - 1;
	}

	/** Сколько у человека непрочитанных сообщений — прямо из базы: вопрос через сайт значил бы «человек их видел». */
	private int unread(Person person) {
		return jdbc.sql("select count(*) from notifications where user_id = :user and read_at is null")
			.param("user", person.userId())
			.query(Integer.class)
			.single();
	}

	/** Человек на сайте и видит число у слова «Сообщения». */
	private void seeBadge(Person person) {
		assertThat(person.browser().get("/api/v1/notifications/unread")).hasStatusOk();
	}

	/** Проходы один за другим, пока есть кому писать: за один проход — не больше NewsMail.BATCH человек. */
	private void deliverAll() {
		for (int pass = 0; pass < 200; pass++) {
			if (newsMail.deliver() == 0) {
				return;
			}
		}
		throw new AssertionError("рассылка не кончается: кому-то пишут снова и снова");
	}

	/** У скольких из этих людей стоит отметка о попытке отправить письмо: 0 или 1. */
	private int tried(Person person) {
		return jdbc.sql("select count(*) from news_mail where user_id = :user and tried_at is not null")
			.param("user", person.userId())
			.query(Integer.class)
			.single();
	}

	/**
	 * Письма всем остальным, кому пора, уходят сейчас: дальше письма ждут только эти люди.
	 * Нужно там, где важно, кого задача возьмёт первым: фоновые задачи приложения могли только что
	 * оставить сообщение кому-то из людей другого теста.
	 */
	private void onlyThesePeopleWait(Person... people) {
		for (var person : people) {
			assertThat(person.browser().put("/api/v1/notifications/mail", "{\"enabled\":false}")).hasStatusOk();
		}
		deliverAll();
		for (var person : people) {
			assertThat(person.browser().put("/api/v1/notifications/mail", "{\"enabled\":true}")).hasStatusOk();
		}
	}

}
