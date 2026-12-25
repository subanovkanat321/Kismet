package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.TestClient;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.shared.Sex;

@IntegrationTest
class AccountDeletionTests {

	@Autowired
	TestWorld world;

	@Autowired
	JdbcClient jdbc;

	private static final String CONFIRM = "{\"password\":\"" + TestWorld.PASSWORD + "\"}";

	@Test
	void deletingAccountErasesEverythingClosesPairAndFreesPhoneNumber() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		world.pair(man, woman);
		long profileId = world.profileOf(woman);
		// У неё есть настройка писем о новостях и подтверждённый звонком телефон: их тоже нужно стереть
		assertThat(woman.browser().put("/api/v1/notifications/mail", "{\"enabled\":false}")).hasStatusOk();
		assertThat(count("select count(*) from news_mail where user_id = :id", woman.userId())).isOne();
		assertThat(count("select count(*) from users where id = :id and phone_confirmed_at is not null", woman.userId()))
			.isOne();

		assertThat(woman.browser().post("/api/v1/auth/account/delete", "{\"password\":\"not-my-password\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("password.wrong");
		assertThat(woman.browser().post("/api/v1/auth/account/delete", CONFIRM)).hasStatus(HttpStatus.NO_CONTENT);

		// Вход закрыт, войти заново нельзя
		assertThat(woman.browser().get("/api/v1/profiles")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.browser()
			.post("/api/v1/auth/login", TestWorld.loginJson(woman.email(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		// Анкета, ответы теста, фото и сообщения стёрты
		assertThat(count("select count(*) from profiles where id = :id", profileId)).isZero();
		assertThat(count("select count(*) from answers where profile_id = :id", profileId)).isZero();
		assertThat(count("select count(*) from photos where profile_id = :id", profileId)).isZero();
		assertThat(count("select count(*) from notifications where user_id = :id", woman.userId())).isZero();
		assertThat(count("select count(*) from news_mail where user_id = :id", woman.userId())).isZero();
		assertThat(count("select count(*) from consents where user_id = :id and withdrawn_at is null", woman.userId())).isZero();
		// В строке аккаунта нет ни почты, ни телефона с отметкой о звонке, ни пароля
		assertThat(jdbc.sql("""
				select coalesce(email_sealed, '') || '|' || coalesce(encode(email_index, 'hex'), '') || '|'
				    || coalesce(phone_sealed, '') || '|' || coalesce(encode(phone_index, 'hex'), '') || '|'
				    || coalesce(phone_confirmed_at::text, '') || '|' || password_hash || '|' || status
				from users where id = :id""").param("id", woman.userId()).query(String.class).single()).isEqualTo("||||||DELETED");
		// У него осталась только закрытая пара, без её имени
		var pairs = man.browser().get("/api/v1/pairs");
		assertThat(pairs).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(pairs)).doesNotContain("Айжана");
		// Почта и номер телефона снова свободны
		assertThat(world.participant(woman.phone(), woman.email()).userId()).isNotEqualTo(woman.userId());
	}

	@Test
	void representativeAccountTakesUnacceptedRelativeProfilesWithIt() {
		var representative = world.representative();
		long relative = TestWorld.number(
				representative.browser().post("/api/v1/profiles", "{\"ownerPhone\":\"" + TestClient.newPhone() + "\"}"), "id");

		assertThat(representative.browser().post("/api/v1/auth/account/delete", CONFIRM)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(count("select count(*) from profiles where id = :id", relative)).isZero();
	}

	@Test
	void managerAccountIsNotDeletedThisWay() {
		var manager = world.manager(Sex.FEMALE);

		assertThat(manager.browser().post("/api/v1/auth/account/delete", CONFIRM)).hasStatus(HttpStatus.FORBIDDEN);

		assertThat(manager.browser().get("/api/admin/v1/reviews")).hasStatusOk();
	}

	private long count(String sql, long id) {
		return jdbc.sql(sql).param("id", id).query(Long.class).single();
	}

}
