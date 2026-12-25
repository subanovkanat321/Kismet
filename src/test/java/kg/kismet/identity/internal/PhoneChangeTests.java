package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.TestClient;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.identity.Accounts;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Sex;

/** Свой телефон в настройках: виден человеку и исправляется, пока менеджер не подтвердил его звонком. */
@IntegrationTest
class PhoneChangeTests {

	private static final String PHONE = "/api/v1/auth/phone";

	@Autowired
	TestWorld world;

	@Autowired
	Accounts accounts;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	/**
	 * Человек сохраняет новый номер в ту же секунду, когда менеджер отмечает «номер подтверждён».
	 * Отметка успела первой — номер уже не меняется: иначе подтверждённым оказался бы номер, по
	 * которому никто не звонил. Проверка стоит в самой замене номера, а не только перед ней.
	 */
	@Test
	void numberConfirmedThisVerySecondIsNotReplaced() throws Exception {
		var person = world.submitted(Sex.MALE, 2);
		long profileId = world.profileOf(person);
		var manager = world.manager(Sex.MALE);
		String fresh = TestClient.newPhone();

		try (var worker = Executors.newSingleThreadExecutor()) {
			var change = transactions.execute(tx -> {
				// Отметка менеджера поставлена, но ещё не записана окончательно: её транзакция — эта
				world.confirmPhone(manager.browser(), profileId);
				var started = worker.submit(() -> person.browser().put(PHONE, change(fresh, TestWorld.PASSWORD)));
				// Замена прочла номер как неподтверждённый и ждёт строку, которую держит отметка
				assertThatThrownBy(() -> started.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return started;
			});
			assertThat(change.get(15, TimeUnit.SECONDS)).hasStatus(HttpStatus.CONFLICT)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("phone.confirmed");
		}

		var view = assertThat(person.browser().get(PHONE)).hasStatusOk().bodyJson();
		view.extractingPath("$.phone").isEqualTo(person.phone());
		view.extractingPath("$.confirmed").isEqualTo(true);
		assertThat(changesInJournal(person)).isZero();
	}

	@Test
	void personFixesOwnPhoneUntilManagerConfirmsIt() {
		var person = world.submitted(Sex.FEMALE, 2);
		long profileId = world.profileOf(person);
		var manager = world.manager(Sex.FEMALE);
		String fresh = TestClient.newPhone();
		var view = assertThat(person.browser().get(PHONE)).hasStatusOk().bodyJson();
		view.extractingPath("$.phone").isEqualTo(person.phone());
		view.extractingPath("$.confirmed").isEqualTo(false);
		view.extractingPath("$.changesLeft").isEqualTo(PhoneChange.MAX_CHANGES);

		// Пароль спрашиваем ещё раз; номер должен быть номером
		assertThat(person.browser().put(PHONE, change(fresh, "not-my-password"))).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("password.wrong");
		assertThat(person.browser().put(PHONE, change("12345", TestWorld.PASSWORD))).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.invalid");
		assertThat(person.browser().get(PHONE)).bodyJson().extractingPath("$.phone").isEqualTo(person.phone());
		assertThat(changesInJournal(person)).isZero();

		// Номер можно вписать так, как его пишут от руки: 0700 12-34-56
		var handwritten = "0" + fresh.substring(4, 7) + " " + fresh.substring(7, 9) + "-" + fresh.substring(9);
		var changed = assertThat(person.browser().put(PHONE, change(handwritten, TestWorld.PASSWORD))).hasStatusOk().bodyJson();
		changed.extractingPath("$.phone").isEqualTo(fresh);
		changed.extractingPath("$.confirmed").isEqualTo(false);
		changed.extractingPath("$.changesLeft").isEqualTo(PhoneChange.MAX_CHANGES - 1);
		assertThat(person.browser().get(PHONE)).bodyJson().extractingPath("$.phone").isEqualTo(fresh);
		assertThat(changesInJournal(person)).isEqualTo(1);
		// Прежний номер снова свободен, а менеджер звонит уже по новому
		assertThat(accounts.phoneRegistered(new PhoneNumber(person.phone()))).isFalse();
		assertThat(accounts.phoneRegistered(new PhoneNumber(fresh))).isTrue();
		assertThat(manager.browser().get("/api/admin/v1/reviews/" + profileId + "/phone")).bodyJson()
			.extractingPath("$.phone")
			.isEqualTo(fresh);

		// Менеджер дозвонился — номер подтверждён и больше здесь не меняется
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + profileId + "/phone/confirm", TestWorld.called(fresh)))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().put(PHONE, change(TestClient.newPhone(), TestWorld.PASSWORD))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.confirmed");
		var confirmed = assertThat(person.browser().get(PHONE)).bodyJson();
		confirmed.extractingPath("$.phone").isEqualTo(fresh);
		confirmed.extractingPath("$.confirmed").isEqualTo(true);
		// У подтверждённого номера попыток нет, сколько бы их ни оставалось
		confirmed.extractingPath("$.changesLeft").isEqualTo(0);
		assertThat(changesInJournal(person)).isEqualTo(1);
	}

	/**
	 * Ответ «номер занят» выдаёт, что такой номер на сайте есть. Поэтому попыток исправить номер
	 * пять на аккаунт, а когда они кончились, ответ один — что бы человек ни вписал.
	 */
	@Test
	void takenNumberIsRefusedAndAttemptsAreFew() {
		var person = world.participant();
		var other = world.participant();

		assertThat(person.browser().put(PHONE, change(other.phone(), TestWorld.PASSWORD))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.taken");
		assertThat(person.browser().get(PHONE)).bodyJson().extractingPath("$.phone").isEqualTo(person.phone());
		assertThat(other.browser().get(PHONE)).bodyJson().extractingPath("$.phone").isEqualTo(other.phone());
		// Попытка с занятым номером потрачена — человек видит, сколько осталось
		assertThat(person.browser().get(PHONE)).bodyJson().extractingPath("$.changesLeft").isEqualTo(PhoneChange.MAX_CHANGES - 1);

		// Свой же номер — не попытка: ничего не меняется, в журнал и в счёт не идёт
		for (int i = 0; i < PhoneChange.MAX_CHANGES + 1; i++) {
			assertThat(person.browser().put(PHONE, change(person.phone(), TestWorld.PASSWORD))).hasStatusOk()
				.bodyJson()
				.extractingPath("$.changesLeft")
				.isEqualTo(PhoneChange.MAX_CHANGES - 1);
		}
		assertThat(changesInJournal(person)).isZero();
		// Неверный пароль — тоже не попытка: до номера дело не дошло
		assertThat(person.browser().put(PHONE, change(TestClient.newPhone(), "not-my-password")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

		// Одна попытка ушла на занятый номер, остальные четыре — успешные замены
		String last = null;
		for (int i = 0; i < PhoneChange.MAX_CHANGES - 1; i++) {
			last = TestClient.newPhone();
			assertThat(person.browser().put(PHONE, change(last, TestWorld.PASSWORD))).hasStatusOk();
		}
		assertThat(person.browser().put(PHONE, change(TestClient.newPhone(), TestWorld.PASSWORD))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.changes_spent");
		// Про занятый номер ответ теперь тот же: по нему уже не узнать, есть ли номер на сайте
		assertThat(person.browser().put(PHONE, change(other.phone(), TestWorld.PASSWORD))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.changes_spent");
		assertThat(person.browser().get(PHONE)).bodyJson().extractingPath("$.phone").isEqualTo(last);
		assertThat(person.browser().get(PHONE)).bodyJson().extractingPath("$.changesLeft").isEqualTo(0);
		assertThat(changesInJournal(person)).isEqualTo(PhoneChange.MAX_CHANGES - 1);
	}

	/** Раздел — для вошедшего участника или родственника. У менеджера телефона в аккаунте нет вовсе. */
	@Test
	void phoneBelongsToSignedInParticipant() {
		assertThat(world.browser().get(PHONE)).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.chief().browser().get(PHONE)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(world.chief().browser().put(PHONE, change(TestClient.newPhone(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.FORBIDDEN);

		var relative = world.representative();
		String fresh = TestClient.newPhone();
		assertThat(relative.browser().get(PHONE)).bodyJson().extractingPath("$.phone").isEqualTo(relative.phone());
		assertThat(relative.browser().put(PHONE, change(fresh, TestWorld.PASSWORD))).hasStatusOk()
			.bodyJson()
			.extractingPath("$.phone")
			.isEqualTo(fresh);
	}

	private static String change(String phone, String password) {
		return "{\"phone\":\"%s\",\"password\":\"%s\"}".formatted(phone, password);
	}

	/** Сколько раз в журнале записано, что человек сменил свой номер. Самого номера в журнале нет. */
	private int changesInJournal(Person person) {
		return jdbc.sql("""
				select count(*) from audit_log
				where action = 'user.phone_changed' and subject_type = 'user' and subject_id = :user and actor_id = :user
				  and coalesce(details::text, '') not like '%996%'""").param("user", person.userId()).query(Integer.class).single();
	}

}
