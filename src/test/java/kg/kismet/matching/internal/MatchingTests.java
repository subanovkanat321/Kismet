package kg.kismet.matching.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

@IntegrationTest
class MatchingTests {

	@Autowired
	TestWorld world;

	@Test
	void approvedPeopleSeeEachOtherWithoutNameAndPhoto() {
		var man = world.approved(Sex.MALE, 2);
		var woman = world.approved(Sex.FEMALE, 2);
		long manId = world.profileOf(man);
		long womanId = world.profileOf(woman);

		// Подбор считается в фоне после одобрения
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(man.browser().get("/api/v1/candidates")))
			.contains("\"number\":" + womanId));
		var seen = woman.browser().get("/api/v1/candidates");
		assertThat(seen).hasStatusOk().bodyJson().extractingPath("$.state").isEqualTo("READY");
		var body = TestWorld.body(seen);
		assertThat(body).contains("\"number\":" + manId).contains("\"percent\":");
		// Кандидату не уходит ни имя, ни вес, ни район, ни профессия, ни рассказ о себе
		assertThat(body).doesNotContain("Азамат")
			.doesNotContain("name")
			.doesNotContain("weightKg")
			.doesNotContain("Свердловский")
			.doesNotContain("Инженер")
			.doesNotContain("люблю горы");
		assertThat(seen).bodyJson().extractingPath("$.candidates.length()").asNumber().isNotNull();
	}

	@Test
	void notApprovedOrHiddenPersonGetsNoCandidates() {
		var draft = world.withFilledProfile(Sex.MALE, 2);
		assertThat(draft.browser().get("/api/v1/candidates")).hasStatusOk().bodyJson().extractingPath("$.state").isEqualTo("NOT_APPROVED");

		var hidden = world.approved(Sex.FEMALE, 2);
		long hiddenId = world.profileOf(hidden);
		var man = world.approved(Sex.MALE, 2);
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(man.browser().get("/api/v1/candidates")))
			.contains("\"number\":" + hiddenId));

		hidden.browser().put("/api/v1/profiles/" + hiddenId + "/hidden", "{\"hidden\":true}");

		assertThat(hidden.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("HIDDEN");
		// и её саму больше никому не предлагают
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(man.browser().get("/api/v1/candidates")))
			.doesNotContain("\"number\":" + hiddenId + ","));
		// участник без анкеты и гость
		assertThat(world.participant().browser().get("/api/v1/candidates")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(world.browser().get("/api/v1/candidates")).hasStatus(HttpStatus.UNAUTHORIZED);
	}

}
