package kg.kismet.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariDataSource;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.profile.Profiles;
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

	@Autowired
	DataSource dataSource;

	@Autowired
	Profiles profiles;

	@Autowired
	TransactionTemplate transactions;

	/**
	 * Загрузка ждёт своей очереди на обработку без соединения с базой, а после обработки проверяет анкету
	 * заново. Раньше проверка была одна, до обработки: за секунды ожидания анкету успевали отправить
	 * на проверку, и фото дописывалось уже в отправленную анкету.
	 */
	@Test
	void uploadWaitsWithoutDatabaseConnectionAndChecksProfileAgainAfterwards() throws Exception {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var worker = Executors.newSingleThreadExecutor();
		Future<MvcTestResult> upload;
		// Все места на обработку заняты: загрузка встанет в очередь
		assertThat(ImageProcessor.UPLOADS.tryAcquire(ImageProcessor.UPLOAD_SLOTS, 5, TimeUnit.SECONDS)).isTrue();
		try {
			upload = worker.submit(() -> person.browser().upload("/api/v1/profiles/" + id + "/photos", TestWorld.picture(300, 200)));
			waitFor(ImageProcessor.UPLOADS::hasQueuedThreads);
			assertThat(poolIsFreeAtSomeMoment()).isTrue();
			assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();
		}
		finally {
			ImageProcessor.UPLOADS.release(ImageProcessor.UPLOAD_SLOTS);
			worker.shutdown();
		}

		assertThat(upload.get(15, TimeUnit.SECONDS)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.under_review");
		assertThat(photoCount(id)).isEqualTo(1);
	}

	/** Чужое фото ждёт своей очереди на отметку без соединения с базой; просмотр записывается, когда фото готово. */
	@Test
	void photoWaitsForItsMarkWithoutDatabaseConnection() throws Exception {
		var owner = world.submitted(Sex.FEMALE, 2);
		long photo = TestWorld.number(owner.browser().get("/api/v1/profiles/" + world.profileOf(owner) + "/photos"), "id");
		var manager = world.manager(Sex.FEMALE);
		var worker = Executors.newSingleThreadExecutor();
		Future<MvcTestResult> view;
		assertThat(ImageProcessor.VIEWS.tryAcquire(ImageProcessor.VIEW_SLOTS, 5, TimeUnit.SECONDS)).isTrue();
		try {
			view = worker.submit(() -> manager.browser().get("/api/admin/v1/photos/" + photo));
			waitFor(ImageProcessor.VIEWS::hasQueuedThreads);
			assertThat(poolIsFreeAtSomeMoment()).isTrue();
		}
		finally {
			ImageProcessor.VIEWS.release(ImageProcessor.VIEW_SLOTS);
			worker.shutdown();
		}

		assertThat(view.get(15, TimeUnit.SECONDS)).hasStatusOk();
		assertThat(jdbc.sql("select count(*) from photo_views where photo_id = :photo and viewer_user_id = :viewer")
			.param("photo", photo)
			.param("viewer", manager.userId())
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	/**
	 * Две загрузки в одну секунду не обходят предел: вторая ждёт, пока первая запишется, и видит её фото.
	 * Без очереди обе посчитали бы «ещё есть место» и обе записали бы.
	 */
	@Test
	void uploadWaitsForAnotherUploadOfSameProfileAndSeesItsPhoto() throws Exception {
		var person = world.participant();
		long id = world.newProfile(person);
		person.browser().put("/api/v1/consents/PHOTO", null);
		var url = "/api/v1/profiles/" + id + "/photos";
		for (int i = 0; i < MediaService.MAX_PHOTOS - 1; i++) {
			assertThat(person.browser().upload(url, TestWorld.picture(300, 200))).hasStatus(HttpStatus.CREATED);
		}
		var worker = Executors.newSingleThreadExecutor();
		Future<MvcTestResult> second;
		try {
			second = transactions.execute(tx -> {
				// Первая загрузка в самом разгаре: анкета под блокировкой, фото записано, транзакция ещё не закончена
				profiles.lockedStatus(id);
				jdbc.sql("""
						insert into photos (profile_id, kind, content, width, height, created_at)
						select profile_id, kind, content, width, height, created_at from photos where profile_id = :id limit 1""")
					.param("id", id)
					.update();
				var request = worker.submit(() -> person.browser().upload(url, TestWorld.picture(300, 200)));
				assertThatThrownBy(() -> request.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return request;
			});
		}
		finally {
			worker.shutdown();
		}

		assertThat(second.get(15, TimeUnit.SECONDS)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("photo.too_many");
		assertThat(photoCount(id)).isEqualTo(MediaService.MAX_PHOTOS);
	}

	/**
	 * Анкета не уходит на проверку, пока её фото удаляется: отправка ждёт конца удаления и видит, что
	 * фото больше нет. Без общей блокировки отправка проверила бы фото до удаления, а статус сменила после.
	 */
	@Test
	void profileIsNotSubmittedWhileItsPhotoIsBeingDeleted() throws Exception {
		var person = world.withFilledProfile(Sex.MALE, 2);
		long id = world.profileOf(person);
		var worker = Executors.newSingleThreadExecutor();
		Future<MvcTestResult> submit;
		try {
			submit = transactions.execute(tx -> {
				// Удаление в самом разгаре: анкета под блокировкой, фото уже стёрты, транзакция ещё не закончена
				profiles.lockedStatus(id);
				jdbc.sql("delete from photos where profile_id = :id and kind = 'PHOTO'").param("id", id).update();
				var request = worker.submit(() -> person.browser().post("/api/v1/profiles/" + id + "/submit", null));
				assertThatThrownBy(() -> request.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return request;
			});
		}
		finally {
			worker.shutdown();
		}

		assertThat(submit.get(15, TimeUnit.SECONDS)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.incomplete");
	}

	private long photoCount(long profileId) {
		return jdbc.sql("select count(*) from photos where profile_id = :id and kind = 'PHOTO'")
			.param("id", profileId)
			.query(Long.class)
			.single();
	}

	private static void waitFor(BooleanSupplier condition) throws InterruptedException {
		for (int i = 0; i < 200 && !condition.getAsBoolean(); i++) {
			Thread.sleep(25);
		}
		assertThat(condition.getAsBoolean()).isTrue();
	}

	/**
	 * За секунду хотя бы раз не занято ни одного соединения с базой. Чужая фоновая работа может занять
	 * соединение на миг; запрос, ждущий очереди внутри транзакции, держал бы его всю эту секунду.
	 */
	private boolean poolIsFreeAtSomeMoment() throws Exception {
		var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
		for (int i = 0; i < 40; i++) {
			if (pool.getActiveConnections() == 0) {
				return true;
			}
			Thread.sleep(25);
		}
		return false;
	}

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

	/** Своё фото в черновике человек удаляет сам: файл стирается, а не прячется. */
	@Test
	void ownerDeletesOwnPhotoWhileProfileIsDraft() {
		var person = world.withFilledProfile(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		long photo = TestWorld.number(person.browser().get("/api/v1/profiles/" + id + "/photos"), "id");
		assertThat(photoCount(id)).isEqualTo(1);

		assertThat(person.browser().delete("/api/v1/photos/" + photo)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(jdbc.sql("select count(*) from photos where id = :id").param("id", photo).query(Long.class).single()).isZero();
		assertThat(person.browser().get("/api/v1/photos/" + photo)).hasStatus(HttpStatus.NOT_FOUND);
		// Второй раз удалять нечего
		assertThat(person.browser().delete("/api/v1/photos/" + photo)).hasStatus(HttpStatus.NOT_FOUND);
		// Селфи осталось, но без обычного фото анкету на проверку не отправить
		assertThat(stored(id, "SELFIE")).isEqualTo(1);
		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.incomplete");
	}

	/**
	 * Все места на обработку заняты дольше, чем сервер готов ждать. Человек получает понятный отказ
	 * «попробуйте позже», а не ошибку 500 и не бесконечное ожидание. Тест длится эти самые секунды.
	 */
	@Test
	void uploadIsRefusedPolitelyWhenServerStaysBusyWithOtherPhotos() throws Exception {
		var person = world.participant();
		long id = world.newProfile(person);
		person.browser().put("/api/v1/consents/PHOTO", null);
		var url = "/api/v1/profiles/" + id + "/photos";
		assertThat(ImageProcessor.UPLOADS.tryAcquire(ImageProcessor.UPLOAD_SLOTS, 5, TimeUnit.SECONDS)).isTrue();
		long started = System.nanoTime();
		try {
			assertThat(person.browser().upload(url, TestWorld.picture(300, 200))).hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("photo.busy");
		}
		finally {
			ImageProcessor.UPLOADS.release(ImageProcessor.UPLOAD_SLOTS);
		}
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofSeconds(ImageProcessor.WAIT_SECONDS),
				Duration.ofSeconds(ImageProcessor.WAIT_SECONDS + 5));
		assertThat(photoCount(id)).isZero();

		// Место освободилось — та же загрузка проходит
		assertThat(person.browser().upload(url, TestWorld.picture(300, 200))).hasStatus(HttpStatus.CREATED);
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
