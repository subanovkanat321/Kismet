package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestWorld;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Защита входа и регистрации: перебор пароля, перебор номеров, длина пароля. */
@IntegrationTest
class LoginProtectionTests {

	@Autowired
	TestWorld world;

	@Autowired
	StaffFixture staff;

	@Autowired
	LoginThrottle throttle;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ApplicationContext context;

	/**
	 * Чужой человек знает телефон и нарочно ошибается в пароле, чтобы хозяина не пускало.
	 * Хозяин входит из своего браузера (сайт его помнит) — задержка его не касается.
	 */
	@Test
	void strangerCannotLockOwnerOutOfOwnBrowser() {
		var owner = world.participant();
		assertThat(owner.browser().post("/api/v1/auth/logout", null)).hasStatus(HttpStatus.NO_CONTENT);
		var stranger = world.browser();
		for (int i = 0; i < LoginThrottle.FREE_FAILURES; i++) {
			assertThat(stranger.post("/api/v1/auth/login", login(owner.phone(), "wrong-password"))).hasStatus(HttpStatus.UNAUTHORIZED);
		}
		assertThat(stranger.post("/api/v1/auth/login", login(owner.phone(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.TOO_MANY_REQUESTS);

		assertThat(owner.browser().post("/api/v1/auth/login", login(owner.phone(), TestWorld.PASSWORD))).hasStatusOk();

		// У знакомого браузера свой счётчик: ошибки в нём тоже ограничены
		assertThat(owner.browser().post("/api/v1/auth/logout", null)).hasStatus(HttpStatus.NO_CONTENT);
		for (int i = 0; i < LoginThrottle.FREE_FAILURES; i++) {
			assertThat(owner.browser().post("/api/v1/auth/login", login(owner.phone(), "wrong-password")))
				.hasStatus(HttpStatus.UNAUTHORIZED);
		}
		assertThat(owner.browser().post("/api/v1/auth/login", login(owner.phone(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.TOO_MANY_REQUESTS);
	}

	/** Метку «знакомый браузер» нельзя перенести на чужой аккаунт: она подписана для своего. */
	@Test
	void deviceCookieOfOneAccountDoesNotHelpWithAnother() {
		var victim = world.participant();
		var attacker = world.participant();
		assertThat(attacker.browser().post("/api/v1/auth/logout", null)).hasStatus(HttpStatus.NO_CONTENT);

		for (int i = 0; i < LoginThrottle.FREE_FAILURES; i++) {
			assertThat(attacker.browser().post("/api/v1/auth/login", login(victim.phone(), "wrong-password")))
				.hasStatus(HttpStatus.UNAUTHORIZED);
		}
		// Счётчик общий для всех незнакомых браузеров: новый браузер тоже ждёт
		assertThat(world.browser().post("/api/v1/auth/login", login(victim.phone(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.TOO_MANY_REQUESTS);
	}

	/** Номер, которого нет, ведёт себя так же, как существующий: по ответам не понять, зарегистрирован ли он. */
	@Test
	void unknownPhoneIsThrottledLikeKnownOne() {
		var phone = TestClient.newPhone();
		var browser = world.browser();
		for (int i = 0; i < LoginThrottle.FREE_FAILURES; i++) {
			assertThat(browser.post("/api/v1/auth/login", login(phone, "wrong-password"))).hasStatus(HttpStatus.UNAUTHORIZED)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("auth.invalid");
		}
		assertThat(browser.post("/api/v1/auth/login", login(phone, "wrong-password"))).hasStatus(HttpStatus.TOO_MANY_REQUESTS)
			.bodyJson()
			.extractingPath("$.retryAfterSeconds")
			.isEqualTo(31);
	}

	/** Раз в час стираются счётчики, по которым сутки не было ошибок, — и только они. */
	@Test
	void hourlyCleanupForgetsOnlyStaleCounters() {
		assertThat(world.browser().post("/api/v1/auth/login", login(TestClient.newPhone(), "wrong-password"))).hasStatus(HttpStatus.UNAUTHORIZED);
		clock.advance(LoginThrottle.FORGET_AFTER.plusMinutes(1));
		assertThat(world.browser().post("/api/v1/auth/login", login(TestClient.newPhone(), "wrong-password"))).hasStatus(HttpStatus.UNAUTHORIZED);
		long fresh = jdbc.sql("select count(*) from login_throttle where updated_at >= :since")
			.param("since", java.time.OffsetDateTime.now(clock).minus(LoginThrottle.FORGET_AFTER))
			.query(Long.class)
			.single();
		assertThat(fresh).isPositive();
		assertThat(counters()).isGreaterThan(fresh);

		throttle.forget();

		assertThat(counters()).isEqualTo(fresh);
	}

	private long counters() {
		return jdbc.sql("select count(*) from login_throttle").query(Long.class).single();
	}

	/** Задержка растёт, но не бесконечно: после тысячи ошибок сервер по-прежнему отвечает «подождите 15 минут». */
	@Test
	void delayGrowsButIsCapped() {
		var key = ("test-key-" + TestClient.newPhone()).getBytes(StandardCharsets.UTF_8);
		var now = OffsetDateTime.now(clock);
		Duration longest = Duration.ZERO;
		for (int i = 0; i < 1100; i++) {
			throttle.failed(key, now);
			var locked = throttle.lockedFor(key, now).orElse(Duration.ZERO);
			assertThat(locked).isLessThanOrEqualTo(LoginThrottle.MAX_DELAY);
			longest = locked;
			now = now.plus(locked).plusSeconds(1);
		}
		assertThat(longest).isEqualTo(LoginThrottle.MAX_DELAY);

		// Сутки без ошибок — счёт начинается заново
		now = now.plus(LoginThrottle.FORGET_AFTER).plusMinutes(1);
		throttle.failed(key, now);
		assertThat(throttle.lockedFor(key, now)).isEmpty();
		throttle.succeeded(key);
	}

	/**
	 * Сначала проверяется код приглашения: без действующего кода сайт не говорит, занят ли номер.
	 * С действующим кодом попыток «угадать занятый номер» — пять, потом код перестаёт работать.
	 */
	@Test
	void takenPhoneIsNotRevealedWithoutValidInviteAndInviteDiesAfterFiveMisses() {
		var existing = world.participant();
		var register = """
				{"inviteCode":"%s","phone":"%s","password":"correct-horse-1","forRelative":false,"adult":true,"notMarried":true,"consents":["PROFILE"]}""";

		assertThat(world.browser().post("/api/v1/auth/register", register.formatted("NOSUCHCD", existing.phone())))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("invite.invalid");

		var invite = staff.invite(staff.create(Role.MANAGER, Sex.MALE, TestClient.newPhone(), TestWorld.PASSWORD).id());
		for (int i = 0; i < InviteRepository.MAX_FAILED; i++) {
			assertThat(world.browser().post("/api/v1/auth/register", register.formatted(invite, existing.phone())))
				.hasStatus(HttpStatus.CONFLICT)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("phone.taken");
		}
		assertThat(world.browser().post("/api/v1/auth/register", register.formatted(invite, existing.phone())))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("invite.invalid");
		assertThat(world.browser().post("/api/v1/auth/register", register.formatted(invite, TestClient.newPhone())))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("invite.invalid");
	}

	/**
	 * Способ хранения пароля учитывает только первые 72 байта. Более длинный пароль не принимается:
	 * иначе «хвост» пароля ничего бы не значил, а человек об этом не знал.
	 */
	@Test
	void passwordLongerThan72BytesIsRefusedAndNeverMatches() {
		var invite = staff.invite(staff.create(Role.MANAGER, Sex.MALE, TestClient.newPhone(), TestWorld.PASSWORD).id());
		var register = """
				{"inviteCode":"%s","phone":"%s","password":"%s","forRelative":false,"adult":true,"notMarried":true,"consents":["PROFILE"]}""";
		var phone = TestClient.newPhone();

		// 73 латинские буквы — слишком длинно по числу знаков
		assertThat(world.browser().post("/api/v1/auth/register", register.formatted(invite, phone, "a".repeat(73))))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		// 40 русских букв — это 80 байт: по числу знаков проходит, по байтам нет
		assertThat(world.browser().post("/api/v1/auth/register", register.formatted(invite, phone, "я".repeat(40))))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("password.too_long");

		// Ровно 72 знака — можно; тот же пароль с лишним знаком в конце не подходит
		var longest = "b".repeat(72);
		assertThat(world.browser().post("/api/v1/auth/register", register.formatted(invite, phone, longest)))
			.hasStatus(HttpStatus.CREATED);
		assertThat(world.browser().post("/api/v1/auth/login", login(phone, longest + "x"))).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.browser().post("/api/v1/auth/login", login(phone, longest))).hasStatusOk();
	}

	/** Готового пользователя «user» с паролем в журнале (подарок Spring Boot) в приложении нет. */
	@Test
	void thereIsNoDefaultSpringUser() {
		assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
	}

	private static String login(String phone, String password) {
		return "{\"phone\":\"%s\",\"password\":\"%s\"}".formatted(phone, password);
	}

}
