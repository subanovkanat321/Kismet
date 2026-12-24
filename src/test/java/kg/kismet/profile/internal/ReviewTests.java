package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

@IntegrationTest
class ReviewTests {

	@Autowired
	TestWorld world;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Test
	void managerSeesOnlyOwnSexAndDeadline() {
		var woman = world.submitted(Sex.FEMALE, 2);
		var man = world.submitted(Sex.MALE, 2);
		long womanId = world.profileOf(woman);
		long manId = world.profileOf(man);
		var womenManager = world.manager(Sex.FEMALE);

		var queue = assertThat(womenManager.browser().get("/api/admin/v1/reviews")).hasStatusOk().bodyJson();
		queue.extractingPath("$[*].id").asArray().contains((int) womanId).doesNotContain((int) manId);
		queue.extractingPath("$[?(@.id==" + womanId + ")].overdue").asArray().containsExactly(false);
		assertThat(womenManager.browser().get("/api/admin/v1/reviews/" + manId)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(womenManager.browser().post("/api/admin/v1/reviews/" + manId + "/approve", null))
			.hasStatus(HttpStatus.NOT_FOUND);
		assertThat(world.chief().browser().get("/api/admin/v1/reviews")).bodyJson()
			.extractingPath("$[*].id")
			.asArray()
			.contains((int) womanId, (int) manId);

		clock.advance(Duration.ofHours(25));
		assertThat(womenManager.browser().get("/api/admin/v1/reviews")).bodyJson()
			.extractingPath("$[?(@.id==" + womanId + ")].overdue")
			.asArray()
			.containsExactly(true);
		// участнику панель закрыта
		assertThat(woman.browser().get("/api/admin/v1/reviews")).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void returnedProfileIsFixedAndApproved() {
		var person = world.submitted(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var manager = world.manager(Sex.FEMALE);

		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/return", "{\"reason\":\" \"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/return", "{\"reason\":\"Фото не подходит\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		var returned = assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson();
		returned.extractingPath("$.status").isEqualTo("RETURNED");
		returned.extractingPath("$.returnReason").isEqualTo("Фото не подходит");
		// вернуть или одобрить второй раз нельзя: анкета уже не на проверке
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/approve", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/return", "{\"reason\":\"И ещё кое-что\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.returnReason").isEqualTo("Фото не подходит");

		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/approve", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.status").isEqualTo("APPROVED");

		// После одобрения пол и дату рождения человек сам не меняет
		assertThat(person.browser().put("/api/v1/profiles/" + id, TestWorld.fullProfileJson(Sex.MALE)))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.locked_field");
		assertThat(person.browser().put("/api/v1/profiles/" + id + "/hidden", "{\"hidden\":true}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.hidden")
			.isEqualTo(true);
	}

	@Test
	void healthAnswerOpensOnlyForChiefAndLeavesTrace() {
		var person = world.withFilledProfile(Sex.MALE, 2);
		long id = world.profileOf(person);
		person.browser().put("/api/v1/consents/HEALTH", null);
		var withHealth = TestWorld.fullProfileJson(Sex.MALE).replace("\"healthNote\":null", "\"healthNote\":\"Ношу очки\"");
		assertThat(person.browser().put("/api/v1/profiles/" + id, withHealth)).hasStatusOk();
		person.browser().post("/api/v1/profiles/" + id + "/submit", null);
		var manager = world.manager(Sex.MALE);

		var detail = manager.browser().get("/api/admin/v1/reviews/" + id);
		assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.hasHealthNote").isEqualTo(true);
		assertThat(TestWorld.body(detail)).doesNotContain("очки");
		assertThat(manager.browser().get("/api/admin/v1/reviews/" + id + "/health")).hasStatus(HttpStatus.FORBIDDEN);

		assertThat(world.chief().browser().get("/api/admin/v1/reviews/" + id + "/health")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.healthNote")
			.isEqualTo("Ношу очки");
		assertThat(jdbc.sql("select action from audit_log where subject_type = 'profile' and subject_id = :id and action like 'profile.%viewed'")
			.param("id", id)
			.query(String.class)
			.list()).contains("profile.viewed", "profile.health_viewed");
	}

}
