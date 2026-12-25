package kg.kismet.profile.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.Accounts;
import kg.kismet.profile.ProfileApproved;
import kg.kismet.profile.ProfileDraft;
import kg.kismet.profile.ProfileReturned;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/**
 * Проверка анкет менеджером: очередь, просмотр, звонок по номеру, одобрение, возврат.
 * <p>
 * Перед одобрением менеджер звонит человеку и отмечает, что номер настоящий. Номер человек
 * вписывает при регистрации сам, и больше его никто не проверяет: двое обмениваются телефонами
 * без менеджера. Поэтому без отметки о звонке анкету одобрить нельзя — никому, включая главного
 * менеджера.
 */
@Service
class ReviewService {

	/** Срок проверки по правилам сервиса. */
	static final Duration REVIEW_PERIOD = Duration.ofHours(24);

	private final ProfileRepository repository;

	private final Profiles profiles;

	private final Accounts accounts;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	ReviewService(ProfileRepository repository, Profiles profiles, Accounts accounts, AuditLog audit,
			ApplicationEventPublisher events, Clock clock) {
		this.repository = repository;
		this.profiles = profiles;
		this.accounts = accounts;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	record Item(long id, Sex sex, OffsetDateTime submittedAt, OffsetDateTime dueAt, boolean overdue) {
	}

	/**
	 * @param hasHealthNote есть ли ответ о здоровье; сам ответ открывает только главный менеджер
	 * @param phoneConfirmedAt когда менеджер подтвердил телефон звонком; пусто — ещё не подтверждён.
	 * Сам номер сюда не входит: его показывают отдельно, с записью в журнал
	 */
	record Detail(long id, ProfileStatus status, boolean relativeStarted, boolean hasHealthNote,
			OffsetDateTime phoneConfirmedAt, ProfileDraft fields) {
	}

	record Health(String healthNote) {
	}

	record Phone(String phone) {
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
				fields.healthNote() != null, phoneConfirmedAt(summary).orElse(null),
				ProfileService.withSensitive(fields, fields.partnerReligionLevels(), null));
	}

	/**
	 * Номер, по которому менеджер звонит перед одобрением. Открывается только у анкеты на проверке,
	 * и каждое открытие пишется в журнал. Если анкету начинал родственник, номер всё равно самого
	 * человека: отправить анкету на проверку может только он.
	 */
	@Transactional
	Phone phone(CurrentUser manager, long profileId) {
		var summary = pending(manager, profileId);
		var phone = accounts.phoneOf(summary.ownerUserId()).map(PhoneNumber::value).orElseThrow();
		audit.record(manager.id(), "phone.viewed_by_manager", "profile", profileId);
		return new Phone(phone);
	}

	/**
	 * Менеджер дозвонился: по номеру отвечает человек, и анкета его. Отметка остаётся у аккаунта:
	 * если анкету потом вернут на доработку, второй раз звонить не нужно.
	 * <p>
	 * Отметка ставится на тот номер, который менеджер видел на экране и по которому звонил. Пока
	 * номер не подтверждён, человек может исправить его в настройках — в том числе во время самого
	 * звонка. Тогда подтверждать нечего: менеджер открывает номер заново и звонит по новому.
	 *
	 * @param calledPhone номер, по которому менеджер звонил
	 */
	@Transactional
	void confirmPhone(CurrentUser manager, long profileId, String calledPhone) {
		var summary = pending(manager, profileId);
		var called = PhoneNumber.parse(calledPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		if (accounts.confirmPhone(summary.ownerUserId(), called, OffsetDateTime.now(clock))) {
			audit.record(manager.id(), "phone.confirmed", "profile", profileId);
			return;
		}
		// Отметка не поставлена. Если номер уже подтверждён, это повторное нажатие: оно ничего не
		// меняет и в журнал второй раз не попадает. Иначе номер у аккаунта уже не тот, по которому звонили
		if (phoneConfirmedAt(summary).isEmpty()) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "review.phone_changed");
		}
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
		// Сначала статус, потом телефон. Если бы телефон проверялся только у анкеты, которую мы прочли
		// как «на проверке», запрос, пришедший одновременно с повторной отправкой анкеты, прочёл бы
		// прежний статус, проверку телефона пропустил бы — а строка ниже одобрила бы уже отправленную
		var summary = pending(manager, profileId);
		if (phoneConfirmedAt(summary).isEmpty()) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "review.phone_not_confirmed");
		}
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

	/** Анкета, которая сейчас на проверке: только с такой менеджер работает по телефону. */
	private Profiles.Summary pending(CurrentUser manager, long profileId) {
		var summary = find(manager, profileId);
		if (summary.status() != ProfileStatus.SUBMITTED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "review.not_pending");
		}
		return summary;
	}

	private Optional<OffsetDateTime> phoneConfirmedAt(Profiles.Summary summary) {
		return Optional.ofNullable(summary.ownerUserId()).flatMap(accounts::phoneConfirmedAt);
	}

}
