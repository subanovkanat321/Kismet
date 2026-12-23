package kg.kismet.media.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.ConsentWithdrawn;
import kg.kismet.identity.Accounts;
import kg.kismet.consent.Consents;
import kg.kismet.consent.Purpose;
import kg.kismet.media.PhotoAccess;
import kg.kismet.profile.ProfileApproved;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.ProfileSubmitted;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.Profiles.Access;
import kg.kismet.profile.SubmissionRequirement;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;

@Service
class MediaService {

	static final int MAX_PHOTOS = 3;

	/** Селфи нужно только для сверки с фото; через 30 дней после одобрения оно стирается. */
	static final Duration SELFIE_KEPT = Duration.ofDays(30);

	private final PhotoRepository repository;

	private final Profiles profiles;

	private final Consents consents;

	private final List<PhotoAccess> viewers;

	private final AuditLog audit;

	private final Clock clock;

	private final Accounts accounts;

	private final TransactionTemplate transactions;

	MediaService(PhotoRepository repository, Profiles profiles, Consents consents, List<PhotoAccess> viewers,
			AuditLog audit, Clock clock, Accounts accounts, TransactionTemplate transactions) {
		this.transactions = transactions;
		this.accounts = accounts;
		this.repository = repository;
		this.profiles = profiles;
		this.consents = consents;
		this.viewers = viewers;
		this.audit = audit;
		this.clock = clock;
	}

	record Item(long id, boolean selfie, boolean present) {
	}

	/** Свои фото (с селфи) или фото чужой анкеты, если их уже можно видеть. */
	List<Item> list(CurrentUser user, long profileId) {
		boolean owner = profiles.access(user, profileId).filter(access -> access == Access.OWNER).isPresent();
		if (!owner && !maySee(user, profileId)) {
			throw notFound();
		}
		return repository.list(profileId)
			.stream()
			.filter(photo -> owner || !photo.selfie())
			.map(photo -> new Item(photo.id(), photo.selfie(), photo.present()))
			.toList();
	}

	/**
	 * @param kind MANAGER — менеджер сервиса; PARTICIPANT — участник
	 * @param viewerNumber номер анкеты участника; {@code null} у менеджера и у участника, чья анкета уже удалена
	 */
	record Viewed(String kind, Long viewerNumber, OffsetDateTime at) {
	}

	/** «Кто смотрел мои фото»: человек видит номера анкет и время, менеджера — как «менеджер». */
	List<Viewed> views(CurrentUser user, long profileId) {
		if (profiles.access(user, profileId).filter(access -> access == Access.OWNER).isEmpty()) {
			throw notFound();
		}
		var views = repository.views(profileId);
		// Роли и анкеты всех смотревших — двумя запросами, а не двумя на каждого из ста
		var viewers = views.stream().map(PhotoRepository.View::viewerUserId).toList();
		var staff = accounts.staffAmong(viewers);
		var numbers = profiles.numbersByOwner(viewers);
		return views.stream()
			.map(view -> staff.contains(view.viewerUserId()) ? new Viewed("MANAGER", null, view.at())
					: new Viewed("PARTICIPANT", numbers.get(view.viewerUserId()), view.at()))
			.toList();
	}

	List<Item> listForManager(CurrentUser manager, long profileId) {
		profiles.forManager(manager, profileId).orElseThrow(MediaService::notFound);
		return repository.list(profileId).stream().map(photo -> new Item(photo.id(), photo.selfie(), photo.present())).toList();
	}

	/**
	 * Загрузить фото может только сам человек: это его лицо и его согласие.
	 * <p>
	 * Картинка обрабатывается до транзакции. Обработка и очередь на неё ({@link ImageProcessor}) занимают
	 * секунды, и всё это время запрос держал бы соединение с базой. Соединений в пуле немного: несколько
	 * медленных загрузок оставили бы без базы весь остальной сайт. Транзакция — только на запись.
	 */
	Item upload(CurrentUser user, long profileId, boolean selfie, byte[] file) {
		requireOwner(user, profileId);
		requireUploadAllowed(user, profiles.summary(profileId).orElseThrow(MediaService::notFound).status());
		var image = busyAware(() -> ImageProcessor.normalize(file))
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "photo.invalid"));
		return transactions.execute(tx -> {
			// Пока картинка обрабатывалась, анкету могли отправить на проверку, а согласие — отозвать.
			// Проверяем заново, теперь под блокировкой анкеты: до конца транзакции её статус не изменится,
			// а вторая загрузка того же человека подождёт и увидит уже записанное фото — предел не обойти
			requireUploadAllowed(user, profiles.lockedStatus(profileId).orElseThrow(MediaService::notFound));
			if (selfie) {
				repository.deleteSelfie(profileId);
			}
			else if (repository.countPhotos(profileId) >= MAX_PHOTOS) {
				throw ApiProblem.exception(HttpStatus.CONFLICT, "photo.too_many");
			}
			return new Item(repository.insert(profileId, selfie, image, OffsetDateTime.now(clock)), selfie, true);
		});
	}

	@Transactional
	void delete(CurrentUser user, long photoId) {
		var photo = repository.find(photoId).orElseThrow(MediaService::notFound);
		requireOwner(user, photo.profileId());
		// Под той же блокировкой, что загрузка: анкета не уйдёт на проверку, пока фото удаляется
		requireEditable(profiles.lockedStatus(photo.profileId()).orElseThrow(MediaService::notFound));
		repository.delete(photoId);
	}

	/**
	 * Фото для участника. Своё — как есть. Чужое — только если пара это уже разрешает,
	 * с номером анкеты смотрящего поверх и записью «кто смотрел». Селфи другим не отдаётся никогда.
	 * <p>
	 * Общей транзакции нет намеренно, как и у загрузки: номер наносится секунды и ещё ждёт своей очереди,
	 * а соединение с базой на это время не нужно. Просмотр записывается после обработки и до отдачи:
	 * запись не удалась — фото не уходит; обработка не удалась — лишнего просмотра в списке нет.
	 */
	byte[] content(CurrentUser user, long photoId) {
		var photo = repository.find(photoId).filter(PhotoRepository.Row::present).orElseThrow(MediaService::notFound);
		if (profiles.access(user, photo.profileId()).filter(access -> access == Access.OWNER).isPresent()) {
			return repository.content(photoId).orElseThrow(MediaService::notFound);
		}
		if (photo.selfie() || !maySee(user, photo.profileId())) {
			throw notFound();
		}
		var marked = marked(photoId, profiles.ofOwner(user.id()).map(own -> "№" + own.id()).orElse("U" + user.id()));
		repository.recordView(photo.profileId(), photoId, user.id(), OffsetDateTime.now(clock));
		return marked;
	}

	/** Фото для менеджера: только анкеты своего пола, с отметкой менеджера и записью в журнал. */
	byte[] contentForManager(CurrentUser manager, long photoId) {
		var photo = repository.find(photoId).filter(PhotoRepository.Row::present).orElseThrow(MediaService::notFound);
		profiles.forManager(manager, photo.profileId()).orElseThrow(MediaService::notFound);
		var marked = marked(photoId, "M" + manager.id());
		// «Кто смотрел» и журнал действий — вместе: либо обе записи, либо ни одной, и только потом фото
		transactions.executeWithoutResult(tx -> {
			repository.recordView(photo.profileId(), photoId, manager.id(), OffsetDateTime.now(clock));
			audit.record(manager.id(), photo.selfie() ? "selfie.viewed" : "photo.viewed", "profile", photo.profileId());
		});
		return marked;
	}

	/** Фото с отметкой смотрящего поверх. Соединение с базой нужно только на чтение файла. */
	private byte[] marked(long photoId, String mark) {
		var original = repository.content(photoId).orElseThrow(MediaService::notFound);
		return busyAware(() -> ImageProcessor.watermark(original, mark));
	}

	/** Сервер занят другими фото — просим повторить позже, а не копим запросы в памяти. */
	private static <T> T busyAware(java.util.function.Supplier<T> work) {
		try {
			return work.get();
		}
		catch (ImageProcessor.Busy e) {
			throw ApiProblem.exception(HttpStatus.SERVICE_UNAVAILABLE, "photo.busy");
		}
	}

	@EventListener
	void on(ProfileDeleted event) {
		repository.deleteAll(event.profileId());
	}

	@EventListener
	void on(ConsentWithdrawn event) {
		if (event.purpose() == Purpose.PHOTO) {
			profiles.ofOwner(event.userId()).ifPresent(profile -> {
				// Та же блокировка, что у загрузки: фото, которое в эту секунду дописывается, сначала
				// запишется — и будет стёрто вместе с остальными, а не останется без согласия
				profiles.lockedStatus(profile.id());
				repository.deleteAll(profile.id());
			});
		}
	}

	@EventListener
	void on(ProfileApproved event) {
		repository.scheduleSelfieErasure(event.profileId(), OffsetDateTime.now(clock).plus(SELFIE_KEPT));
	}

	/**
	 * Анкета снова на проверке (например, после отзыва и нового согласия): менеджеру опять нужно
	 * селфи для сверки, поэтому отсчёт 30 дней снимается и начнётся заново с одобрения.
	 */
	@EventListener
	void on(ProfileSubmitted event) {
		repository.keepSelfie(event.profileId());
	}

	/** Раз в час: стереть селфи, срок хранения которых вышел. */
	@Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
	@Transactional
	void eraseOldSelfies() {
		repository.eraseDue(OffsetDateTime.now(clock));
	}

	private boolean maySee(CurrentUser user, long profileId) {
		return viewers.stream().anyMatch(rule -> rule.maySeePhotos(user, profileId));
	}

	private void requireOwner(CurrentUser user, long profileId) {
		var access = profiles.access(user, profileId).orElseThrow(MediaService::notFound);
		if (access != Access.OWNER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
	}

	private void requireUploadAllowed(CurrentUser user, ProfileStatus status) {
		requireEditable(status);
		if (!consents.has(user.id(), Purpose.PHOTO)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "consent.photo_required");
		}
	}

	/** Фото меняются, только пока анкета — черновик или возвращена на доработку. */
	private static void requireEditable(ProfileStatus status) {
		if (status == ProfileStatus.SUBMITTED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.under_review");
		}
		if (status == ProfileStatus.APPROVED) {
			// Иначе фото можно подменить уже после сверки с селфи
			throw ApiProblem.exception(HttpStatus.CONFLICT, "photo.locked");
		}
	}

	private static RuntimeException notFound() {
		return ApiProblem.exception(HttpStatus.NOT_FOUND, "photo.not_found");
	}

	/** Без фото и селфи анкету на проверку не отправить. */
	@org.springframework.stereotype.Component
	static class PhotoRequired implements SubmissionRequirement {

		private final PhotoRepository repository;

		PhotoRequired(PhotoRepository repository) {
			this.repository = repository;
		}

		@Override
		public Optional<String> missing(long profileId) {
			return repository.list(profileId).stream().anyMatch(photo -> !photo.selfie()) ? Optional.empty()
					: Optional.of("photo.required");
		}

	}

	@org.springframework.stereotype.Component
	static class SelfieRequired implements SubmissionRequirement {

		private final PhotoRepository repository;

		SelfieRequired(PhotoRepository repository) {
			this.repository = repository;
		}

		@Override
		public Optional<String> missing(long profileId) {
			// Селфи, стёртое через 30 дней после прошлого одобрения, не считается: сверять не с чем
			return repository.list(profileId).stream().anyMatch(photo -> photo.selfie() && photo.present())
					? Optional.empty() : Optional.of("selfie.required");
		}

	}

}
