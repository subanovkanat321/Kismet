package kg.kismet.profile.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.profile.ProfileApproved;
import kg.kismet.profile.ProfileDraft;
import kg.kismet.profile.ProfileReturned;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Проверка анкет менеджером: очередь, просмотр, одобрение, возврат. */
@Service
class ReviewService {

	/** Срок проверки по правилам сервиса. */
	static final Duration REVIEW_PERIOD = Duration.ofHours(24);

	private final ProfileRepository repository;

	private final Profiles profiles;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	ReviewService(ProfileRepository repository, Profiles profiles, AuditLog audit, ApplicationEventPublisher events,
			Clock clock) {
		this.repository = repository;
		this.profiles = profiles;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	record Item(long id, Sex sex, OffsetDateTime submittedAt, OffsetDateTime dueAt, boolean overdue) {
	}

	/** @param hasHealthNote есть ли ответ о здоровье; сам ответ открывает только главный менеджер */
	record Detail(long id, ProfileStatus status, boolean relativeStarted, boolean hasHealthNote, ProfileDraft fields) {
	}

	record Health(String healthNote) {
	}

	List<Item> queue(CurrentUser manager) {
		var now = OffsetDateTime.now(clock);
		return repository.findSubmitted(manager.managesSex())
			.stream()
			.map(row -> new Item(row.id(), row.sex(), row.at(), row.at().plus(REVIEW_PERIOD),
					now.isAfter(row.at().plus(REVIEW_PERIOD))))
			.toList();
	}

	/** Менеджер открыл анкету. Каждое открытие пишется в журнал. */
	@Transactional
	Detail open(CurrentUser manager, long profileId) {
		var summary = find(manager, profileId);
		var fields = repository.findDraft(profileId).orElseThrow();
		audit.record(manager.id(), "profile.viewed", "profile", profileId);
		return new Detail(profileId, summary.status(), summary.representativeUserId() != null,
				fields.healthNote() != null, ProfileService.withSensitive(fields, fields.partnerReligionLevels(), null));
	}

	/** Ответ о здоровье открывает только главный менеджер, и это видно в журнале. */
	@Transactional
	Health health(CurrentUser manager, long profileId) {
		if (manager.role() != Role.CHIEF_MANAGER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		find(manager, profileId);
		audit.record(manager.id(), "profile.health_viewed", "profile", profileId);
		return new Health(repository.findDraft(profileId).orElseThrow().healthNote());
	}

	@Transactional
	void approve(CurrentUser manager, long profileId) {
		var summary = find(manager, profileId);
		if (!repository.changeStatus(profileId, List.of(ProfileStatus.SUBMITTED), ProfileStatus.APPROVED, null,
				OffsetDateTime.now(clock))) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "review.not_pending");
		}
		audit.record(manager.id(), "profile.approved", "profile", profileId);
		events.publishEvent(new ProfileApproved(profileId, summary.sex()));
	}

	@Transactional
	void giveBack(CurrentUser manager, long profileId, String reason) {
		find(manager, profileId);
		if (!repository.changeStatus(profileId, List.of(ProfileStatus.SUBMITTED), ProfileStatus.RETURNED, reason.strip(),
				OffsetDateTime.now(clock))) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "review.not_pending");
		}
		audit.record(manager.id(), "profile.returned", "profile", profileId);
		events.publishEvent(new ProfileReturned(profileId));
	}

	private Profiles.Summary find(CurrentUser manager, long profileId) {
		return profiles.forManager(manager, profileId)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"));
	}

}
