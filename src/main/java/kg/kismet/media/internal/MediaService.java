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

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.ConsentWithdrawn;
import kg.kismet.identity.Accounts;
import kg.kismet.shared.Role;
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

	MediaService(PhotoRepository repository, Profiles profiles, Consents consents, List<PhotoAccess> viewers,
			AuditLog audit, Clock clock, Accounts accounts) {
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
		return repository.views(profileId)
			.stream()
			.map(view -> accounts.roleOf(view.viewerUserId()).filter(Role::isStaff).isPresent()
					? new Viewed("MANAGER", null, view.at())
					: new Viewed("PARTICIPANT", profiles.ofOwner(view.viewerUserId()).map(Profiles.Summary::id).orElse(null),
							view.at()))
			.toList();
	}

	List<Item> listForManager(CurrentUser manager, long profileId) {
		profiles.forManager(manager, profileId).orElseThrow(MediaService::notFound);
		return repository.list(profileId).stream().map(photo -> new Item(photo.id(), photo.selfie(), photo.present())).toList();
	}

	/** Загрузить фото может только сам человек: это его лицо и его согласие. */
	@Transactional
	Item upload(CurrentUser user, long profileId, boolean selfie, byte[] file) {
		requireOwnerEditing(user, profileId);
		if (!consents.has(user.id(), Purpose.PHOTO)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "consent.photo_required");
		}
		var image = busyAware(() -> ImageProcessor.normalize(file))
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "photo.invalid"));
		if (selfie) {
			repository.deleteSelfie(profileId);
		}
		else if (repository.list(profileId).stream().filter(photo -> !photo.selfie()).count() >= MAX_PHOTOS) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "photo.too_many");
		}
		long id = repository.insert(profileId, selfie, image, OffsetDateTime.now(clock));
		return new Item(id, selfie, true);
	}

	@Transactional
	void delete(CurrentUser user, long photoId) {
		var photo = repository.find(photoId).orElseThrow(MediaService::notFound);
		requireOwnerEditing(user, photo.profileId());
		repository.delete(photoId);
	}

	/**
	 * Фото для участника. Своё — как есть. Чужое — только если пара это уже разрешает,
	 * с номером анкеты смотрящего поверх и записью «кто смотрел». Селфи другим не отдаётся никогда.
	 */
	@Transactional
	byte[] content(CurrentUser user, long photoId) {
		var photo = repository.find(photoId).filter(PhotoRepository.Row::present).orElseThrow(MediaService::notFound);
		if (profiles.access(user, photo.profileId()).filter(access -> access == Access.OWNER).isPresent()) {
			return repository.content(photoId);
		}
		if (photo.selfie() || !maySee(user, photo.profileId())) {
			throw notFound();
		}
		repository.recordView(photo.profileId(), photoId, user.id(), OffsetDateTime.now(clock));
		var mark = profiles.ofOwner(user.id()).map(own -> "№" + own.id()).orElse("U" + user.id());
		return busyAware(() -> ImageProcessor.watermark(repository.content(photoId), mark));
	}

	/** Фото для менеджера: только анкеты своего пола, с отметкой менеджера и записью в журнал. */
	@Transactional
	byte[] contentForManager(CurrentUser manager, long photoId) {
		var photo = repository.find(photoId).filter(PhotoRepository.Row::present).orElseThrow(MediaService::notFound);
		profiles.forManager(manager, photo.profileId()).orElseThrow(MediaService::notFound);
		repository.recordView(photo.profileId(), photoId, manager.id(), OffsetDateTime.now(clock));
		audit.record(manager.id(), photo.selfie() ? "selfie.viewed" : "photo.viewed", "profile", photo.profileId());
		return busyAware(() -> ImageProcessor.watermark(repository.content(photoId), "M" + manager.id()));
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
			profiles.ofOwner(event.userId()).ifPresent(profile -> repository.deleteAll(profile.id()));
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

	private void requireOwnerEditing(CurrentUser user, long profileId) {
		var access = profiles.access(user, profileId).orElseThrow(MediaService::notFound);
		if (access != Access.OWNER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var status = profiles.summary(profileId).orElseThrow().status();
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
