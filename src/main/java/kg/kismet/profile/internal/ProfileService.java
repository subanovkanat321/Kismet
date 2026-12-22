package kg.kismet.profile.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.Consents;
import kg.kismet.consent.Purpose;
import kg.kismet.identity.Accounts;
import kg.kismet.profile.ProfileChanged;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.profile.ProfileDraft;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.ProfileSubmitted;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.Profiles.Access;
import kg.kismet.profile.SubmissionRequirement;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;

@Service
class ProfileService {

	/** Сколько анкет родственников может вести один человек. */
	static final int MAX_RELATIVES = 5;

	/** Срок, за который человек должен принять анкету, начатую родственником. */
	static final Duration CLAIM_PERIOD = Duration.ofDays(14);

	private final ProfileRepository repository;

	private final Profiles profiles;

	private final Consents consents;

	private final Accounts accounts;

	private final DataProtection protection;

	private final List<SubmissionRequirement> requirements;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final ErasureJournal journal;

	ProfileService(ProfileRepository repository, Profiles profiles, Consents consents, Accounts accounts,
			DataProtection protection, List<SubmissionRequirement> requirements, AuditLog audit,
			ApplicationEventPublisher events, Clock clock, ErasureJournal journal) {
		this.journal = journal;
		this.repository = repository;
		this.profiles = profiles;
		this.consents = consents;
		this.accounts = accounts;
		this.protection = protection;
		this.requirements = requirements;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	/** Анкета глазами того, кто её ведёт. */
	record View(long id, ProfileStatus status, String returnReason, boolean hidden, Access access, boolean claimed,
			OffsetDateTime claimExpiresAt, ProfileDraft fields) {
	}

	List<View> mine(CurrentUser user) {
		var ids = new ArrayList<Long>();
		repository.findByOwner(user.id()).ifPresent(own -> ids.add(own.id()));
		repository.findByRepresentative(user.id()).forEach(relative -> ids.add(relative.id()));
		return ids.stream().map(id -> view(user, id)).toList();
	}

	View view(CurrentUser user, long profileId) {
		var access = access(user, profileId);
		var meta = repository.findMeta(profileId).orElseThrow();
		var fields = repository.findDraft(profileId).orElseThrow();
		if (access != Access.OWNER) {
			// Здоровье и требование к религиозности — только самому человеку
			fields = withSensitive(fields, null, null);
		}
		return new View(meta.id(), meta.status(), meta.returnReason(), meta.hidden(), access, meta.claimed(),
				meta.claimExpiresAt(), fields);
	}

	@Transactional
	View createOwn(CurrentUser user) {
		if (user.role() != Role.PARTICIPANT) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "profile.owner_phone_required");
		}
		try {
			long id = repository.insertOwn(user.id(), OffsetDateTime.now(clock));
			audit.record(user.id(), "profile.created", "profile", id);
			return view(user, id);
		}
		catch (DuplicateKeyException e) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.exists");
		}
	}

	/** Родственник начинает анкету человека. Телефон нужен, чтобы менеджер отправил человеку ссылку. */
	@Transactional
	View createForRelative(CurrentUser user, String rawPhone) {
		if (user.role() != Role.REPRESENTATIVE) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		if (repository.findByRepresentative(user.id()).size() >= MAX_RELATIVES) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.too_many");
		}
		var index = protection.index(phone.value());
		if (accounts.phoneRegistered(phone) || repository.phoneInUse(index)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "phone.taken");
		}
		var now = OffsetDateTime.now(clock);
		long id = repository.insertForRelative(user.id(), protection.seal(phone.value(), ProfileRepository.phoneContext()),
				index, now, now.plus(CLAIM_PERIOD));
		audit.record(user.id(), "profile.created_for_relative", "profile", id);
		return view(user, id);
	}

	@Transactional
	View save(CurrentUser user, long profileId, ProfileDraft input) {
		var access = access(user, profileId);
		if (!access.canEdit()) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var meta = repository.findMeta(profileId).orElseThrow();
		if (meta.status() == ProfileStatus.SUBMITTED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.under_review");
		}
		var current = repository.findDraft(profileId).orElseThrow();
		var draft = input;
		if (access == Access.REPRESENTATIVE_EDIT) {
			// До согласия самого человека родственник не вписывает ни здоровье, ни религию
			if (input.healthNote() != null || input.partnerReligionLevels() != null) {
				throw ApiProblem.exception(HttpStatus.FORBIDDEN, "profile.field_not_allowed");
			}
		}
		else {
			long owner = user.id();
			if (input.partnerReligionLevels() != null && !consents.has(owner, Purpose.RELIGION)) {
				throw ApiProblem.exception(HttpStatus.CONFLICT, "consent.religion_required");
			}
			if (input.healthNote() != null && !input.healthNote().isBlank() && !consents.has(owner, Purpose.HEALTH)) {
				throw ApiProblem.exception(HttpStatus.CONFLICT, "consent.health_required");
			}
		}
		if (meta.status() == ProfileStatus.APPROVED
				&& (!Objects.equals(current.sex(), input.sex()) || !Objects.equals(current.birthDate(), input.birthDate()))) {
			// После проверки пол и дату рождения меняет только менеджер
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.locked_field");
		}
		var errors = ProfileRules.invalid(draft, LocalDate.now(clock));
		if (!errors.isEmpty()) {
			throw incomplete("validation.failed", errors);
		}
		repository.saveDraft(profileId, scrubbed(draft));
		if (meta.status() == ProfileStatus.APPROVED) {
			events.publishEvent(new ProfileChanged(profileId));
		}
		return view(user, profileId);
	}

	/** Отправить на проверку может только сам человек: родственник анкету не публикует. */
	/**
	 * Чего не хватает, чтобы отправить анкету на проверку: пустые поля, тест, фото, селфи.
	 * Ничего не меняет — по этому списку кабинет показывает человеку, что делать дальше.
	 */
	@Transactional(readOnly = true)
	List<Map<String, String>> missing(CurrentUser user, long profileId) {
		access(user, profileId);
		return missing(profileId, repository.findDraft(profileId).orElseThrow());
	}

	private List<Map<String, String>> missing(long profileId, ProfileDraft draft) {
		var errors = new ArrayList<>(ProfileRules.missing(draft));
		for (var requirement : requirements) {
			requirement.missing(profileId).ifPresent(code -> errors.add(Map.of("field", "_", "code", code)));
		}
		return errors;
	}

	@Transactional
	View submit(CurrentUser user, long profileId) {
		if (access(user, profileId) != Access.OWNER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var draft = repository.findDraft(profileId).orElseThrow();
		var errors = missing(profileId, draft);
		if (!errors.isEmpty()) {
			throw incomplete("profile.incomplete", errors);
		}
		if (!repository.changeStatus(profileId, List.of(ProfileStatus.DRAFT, ProfileStatus.RETURNED),
				ProfileStatus.SUBMITTED, null, OffsetDateTime.now(clock))) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.already_submitted");
		}
		audit.record(user.id(), "profile.submitted", "profile", profileId);
		events.publishEvent(new ProfileSubmitted(profileId, draft.sex()));
		return view(user, profileId);
	}

	@Transactional
	View setHidden(CurrentUser user, long profileId, boolean hidden) {
		if (access(user, profileId) != Access.OWNER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		repository.setHidden(profileId, hidden);
		audit.record(user.id(), hidden ? "profile.hidden" : "profile.shown", "profile", profileId);
		events.publishEvent(new ProfileChanged(profileId));
		return view(user, profileId);
	}

	@Transactional
	void delete(CurrentUser user, long profileId) {
		if (!access(user, profileId).canEdit()) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		delete(user.id(), profileId, "profile.deleted");
	}

	/** Удаляет анкету и сообщает модулям, чтобы в той же транзакции стёрли ответы и фото. */
	void delete(Long actorId, long profileId, String action) {
		var createdAt = repository.createdAt(profileId);
		if (repository.delete(profileId)) {
			events.publishEvent(new ProfileDeleted(profileId));
			audit.record(actorId, action, "profile", profileId);
			// Чтобы анкета не вернулась, если базу когда-нибудь восстановят из старой копии
			createdAt.ifPresent(at -> journal.recordAfterCommit(profileId, at));
		}
	}

	private Access access(CurrentUser user, long profileId) {
		return profiles.access(user, profileId)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"));
	}

	private static ProfileDraft scrubbed(ProfileDraft d) {
		return new ProfileDraft(text(d.name()), d.sex(), d.birthDate(), d.heightCm(), d.weightKg(), d.region(),
				text(d.district()), d.birthRegion(), d.education(), text(d.school()), d.workField(), text(d.occupation()),
				d.languages(), d.maritalStatus(), d.children(), d.readyToMarry(), d.futureLiving(), d.topValues(),
				d.ownMeans(), d.partnerMeans(), d.partnerAgeFrom(), d.partnerAgeTo(), d.partnerMarital(),
				d.partnerWithChildren(), d.partnerReligionLevels(), d.partnerRegions(), text(d.about()), d.healthNote());
	}

	private static String text(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		return ContactScrubber.scrub(value.strip()).text();
	}

	static ProfileDraft withSensitive(ProfileDraft d, java.util.Set<kg.kismet.profile.ReligionLevel> religion,
			String health) {
		return new ProfileDraft(d.name(), d.sex(), d.birthDate(), d.heightCm(), d.weightKg(), d.region(), d.district(),
				d.birthRegion(), d.education(), d.school(), d.workField(), d.occupation(), d.languages(),
				d.maritalStatus(), d.children(), d.readyToMarry(), d.futureLiving(), d.topValues(), d.ownMeans(),
				d.partnerMeans(), d.partnerAgeFrom(), d.partnerAgeTo(), d.partnerMarital(), d.partnerWithChildren(),
				religion, d.partnerRegions(), d.about(), health);
	}

	private static RuntimeException incomplete(String code, Collection<Map<String, String>> errors) {
		var problem = ApiProblem.of(HttpStatus.UNPROCESSABLE_CONTENT, code);
		problem.setProperty(ApiProblem.ERRORS, errors);
		return new org.springframework.web.ErrorResponseException(HttpStatus.UNPROCESSABLE_CONTENT, problem, null);
	}

	static int age(LocalDate birthDate, LocalDate today) {
		return Period.between(birthDate, today).getYears();
	}

}
