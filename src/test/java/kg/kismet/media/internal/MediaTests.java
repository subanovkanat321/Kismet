package kg.kismet.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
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
class MediaTests {

	@Autowired
	TestWorld world;

	@Autowired
	MediaService media;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Test
	void uploadNeedsConsentAndRealPicture() {
		var person = world.participant();
		long id = world.newProfile(person);
		var url = "/api/v1/profiles/" + id + "/photos";

		assertThat(person.browser().upload(url, TestWorld.picture(300, 200))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("consent.photo_required");
		person.browser().put("/api/v1/consents/PHOTO", null);
		assertThat(person.browser().upload(url, "not a picture".getBytes(StandardCharsets.UTF_8)))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("photo.invalid");

		for (int i = 0; i < MediaService.MAX_PHOTOS; i++) {
			assertThat(person.browser().upload(url, TestWorld.picture(300, 200))).hasStatus(HttpStatus.CREATED);
		}
		assertThat(person.browser().upload(url, TestWorld.picture(300, 200))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("photo.too_many");
		// Селфи одно: новое заменяет старое
		person.browser().upload(url + "?selfie=true", TestWorld.picture(200, 300));
		person.browser().upload(url + "?selfie=true", TestWorld.picture(200, 300));
		assertThat(person.browser().get(url)).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(4);
	}

	@Test
	void ownerSeesOwnPhotosStrangerSeesNothing() {
		var owner = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(owner);
		long photo = TestWorld.number(owner.browser().get("/api/v1/profiles/" + id + "/photos"), "id");
		var stranger = world.withFilledProfile(Sex.MALE, 2);

		var mine = owner.browser().get("/api/v1/photos/" + photo);
		assertThat(mine).hasStatusOk().hasContentType("image/jpeg");
		assertThat(mine.getResponse().getHeader("Cache-Control")).contains("no-store");

		assertThat(stranger.browser().get("/api/v1/photos/" + photo)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().get("/api/v1/profiles/" + id + "/photos")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().delete("/api/v1/photos/" + photo)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(world.browser().get("/api/v1/photos/" + photo)).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void managerSeesPhotosOfOwnSexWithMarkAndTrace() {
		var owner = world.submitted(Sex.FEMALE, 2);
		long id = world.profileOf(owner);
		long photo = TestWorld.number(owner.browser().get("/api/v1/profiles/" + id + "/photos"), "id");
		var original = owner.browser().get("/api/v1/photos/" + photo).getResponse().getContentAsByteArray();
		var womenManager = world.manager(Sex.FEMALE);

		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/photos/" + photo)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(womenManager.browser().get("/api/admin/v1/profiles/" + id + "/photos")).hasStatusOk()
			.bodyJson()
			.extractingPath("$[*].selfie")
			.asArray()
			.containsExactly(false, true);
		var seen = womenManager.browser().get("/api/admin/v1/photos/" + photo);
		assertThat(seen).hasStatusOk();
		// у менеджера поверх фото его отметка
		assertThat(seen.getResponse().getContentAsByteArray()).isNotEqualTo(original);

		assertThat(jdbc.sql("select count(*) from photo_views where photo_id = :photo and viewer_user_id = :viewer")
			.param("photo", photo)
			.param("viewer", womenManager.userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'photo.viewed' and subject_id = :id and actor_id = :actor")
			.param("id", id)
			.param("actor", womenManager.userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		// Сам человек видит, что фото смотрел менеджер (без имени менеджера)
		var views = owner.browser().get("/api/v1/profiles/" + id + "/photo-views");
		assertThat(views).hasStatusOk().bodyJson().extractingPath("$[0].kind").isEqualTo("MANAGER");
		assertThat(views).bodyJson().extractingPath("$[0].viewerNumber").isNull();
		// Участник в панель менеджера не попадает
		assertThat(owner.browser().get("/api/admin/v1/photos/" + photo)).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void photosAreLockedWhileUnderReviewAndAfterApproval() {
		var person = world.submitted(Sex.MALE, 2);
		long id = world.profileOf(person);
		long photo = TestWorld.number(person.browser().get("/api/v1/profiles/" + id + "/photos"), "id");

		assertThat(person.browser().delete("/api/v1/photos/" + photo)).hasStatus(HttpStatus.CONFLICT);
		world.chief().browser().post("/api/admin/v1/reviews/" + id + "/approve", null);
		assertThat(person.browser().upload("/api/v1/profiles/" + id + "/photos", TestWorld.picture(300, 200)))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("photo.locked");
	}

	@Test
	void selfieIsErased30DaysAfterApproval() {
		var person = world.approved(Sex.FEMALE, 2);
		long id = world.profileOf(person);

		clock.advance(Duration.ofDays(29));
		media.eraseOldSelfies();
		assertThat(stored(id, "SELFIE")).isEqualTo(1);

		clock.advance(Duration.ofDays(1).plusMinutes(1));
		media.eraseOldSelfies();
		assertThat(stored(id, "SELFIE")).isZero();
		assertThat(stored(id, "PHOTO")).isEqualTo(1);
	}

	/**
	 * Одобренная анкета вернулась в черновик, а селфи к этому времени уже стёрто. В черновике фото
	 * можно заменить — значит, для новой проверки нужно новое селфи: сверять менеджеру иначе не с чем.
	 */
	@Test
	void erasedSelfieMustBeRetakenBeforeNewReview() {
		var person = world.approved(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		clock.advance(Duration.ofDays(30).plusMinutes(1));
		media.eraseOldSelfies();
		backToDraftAndRefill(person, id);

		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.errors[*].code")
			.asArray()
			.containsExactly("selfie.required");

		assertThat(person.browser().upload("/api/v1/profiles/" + id + "/photos?selfie=true", TestWorld.picture(480, 640)))
			.hasStatus(HttpStatus.CREATED);
		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();
	}

	/** Пока анкета снова на проверке, селфи не стирается по старому сроку; отсчёт начнётся с нового одобрения. */
	@Test
	void selfieIsKeptWhileProfileIsUnderReviewAgain() {
		var person = world.approved(Sex.MALE, 2);
		long id = world.profileOf(person);
		clock.advance(Duration.ofDays(20));
		backToDraftAndRefill(person, id);
		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();

		// Прошло больше 30 дней с первого одобрения, анкета всё ещё ждёт проверки
		clock.advance(Duration.ofDays(15));
		media.eraseOldSelfies();
		assertThat(stored(id, "SELFIE")).isEqualTo(1);

		assertThat(world.chief().browser().post("/api/admin/v1/reviews/" + id + "/approve", null)).hasStatus(HttpStatus.NO_CONTENT);
		clock.advance(Duration.ofDays(30).plusMinutes(1));
		media.eraseOldSelfies();
		assertThat(stored(id, "SELFIE")).isZero();
	}

	/** Отзыв согласия на вопросы о религии возвращает одобренную анкету в черновик; человек даёт его снова. */
	private void backToDraftAndRefill(TestWorld.Person person, long id) {
		var fields = TestWorld.body(person.browser().get("/api/v1/profiles/" + id));
		fields = fields.substring(fields.indexOf("\"fields\":") + "\"fields\":".length(), fields.length() - 1);
		assertThat(person.browser().delete("/api/v1/consents/RELIGION")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
		assertThat(person.browser().put("/api/v1/consents/RELIGION", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().put("/api/v1/profiles/" + id, fields)).hasStatusOk();
		world.answerAll(person, id, 2);
	}

	@Test
	void withdrawingPhotoConsentErasesPhotosAndTakesProfileOutOfMatching() {
		var person = world.approved(Sex.MALE, 2);
		long id = world.profileOf(person);

		assertThat(person.browser().delete("/api/v1/consents/PHOTO")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(jdbc.sql("select count(*) from photos where profile_id = :id").param("id", id).query(Long.class).single()).isZero();
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
	}

	private long stored(long profileId, String kind) {
		return jdbc.sql("select count(*) from photos where profile_id = :id and kind = :kind and content is not null")
			.param("id", profileId)
			.param("kind", kind)
			.query(Long.class)
			.single();
	}

}
