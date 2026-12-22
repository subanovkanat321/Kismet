package kg.kismet.moderation.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.Accounts;
import kg.kismet.matching.CandidateFilter;
import kg.kismet.matching.Matching;
import kg.kismet.moderation.internal.Ladder.Kind;
import kg.kismet.moderation.internal.Ladder.Reason;
import kg.kismet.moderation.internal.ModerationRepository.Penalty;
import kg.kismet.moderation.internal.ModerationRepository.Report;
import kg.kismet.notify.Notifications;
import kg.kismet.pairing.Pairs;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

@Service
class ModerationService implements CandidateFilter {

	/** За сколько менеджер должен ответить на жалобу. */
	static final Duration REPORT_PERIOD = Duration.ofHours(24);

	static final Duration RESTRICTION = Duration.ofDays(3);

	static final Duration APPEAL_PERIOD = Duration.ofDays(7);

	private final ModerationRepository repository;

	private final Profiles profiles;

	private final Pairs pairs;

	private final Matching matching;

	private final Accounts accounts;

	private final Notifications notifications;

	private final AuditLog audit;

	private final Clock clock;

	ModerationService(ModerationRepository repository, Profiles profiles, Pairs pairs, @Lazy Matching matching,
			Accounts accounts, Notifications notifications, AuditLog audit, Clock clock) {
		this.repository = repository;
		this.profiles = profiles;
		this.pairs = pairs;
		this.matching = matching;
		this.accounts = accounts;
		this.notifications = notifications;
		this.audit = audit;
		this.clock = clock;
	}

	/** Жалоба для менеджера: что случилось и какая мера положена по правилам, если жалоба верна. */
	record ReportView(Report report, Sex reporterSex, boolean overdue, Kind proposed, List<Penalty> earlier) {
	}

	// ───────────── Участник ─────────────

	/** Заблокировать: пара (если есть) закрывается, друг другу их больше не предлагают. */
	@Transactional
	void block(CurrentUser user, long targetId) {
		long mine = myProfile(user);
		requireKnown(mine, targetId);
		repository.block(mine, targetId, OffsetDateTime.now(clock));
		pairs.closeBetween(mine, targetId, user.id(), "BLOCKED");
		audit.record(user.id(), "profile.blocked", "profile", targetId);
	}

	/** Пожаловаться: человек заодно блокируется, жалобу разбирает менеджер. */
	@Transactional
	long report(CurrentUser user, long targetId, Reason reason, String text) {
		long mine = myProfile(user);
		requireKnown(mine, targetId);
		if (repository.hasOpenReport(mine, targetId)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "report.exists");
		}
		var now = OffsetDateTime.now(clock);
		long id = repository.insertReport(mine, targetId, reason, text == null || text.isBlank() ? null : text.strip(), now,
				now.plus(REPORT_PERIOD));
		repository.block(mine, targetId, now);
		pairs.closeBetween(mine, targetId, user.id(), "BLOCKED");
		audit.record(user.id(), "report.created", "report", id);
		return id;
	}

	List<Penalty> myPenalties(CurrentUser user) {
		return repository.findPenaltiesOfUser(user.id());
	}

	@Transactional
	void appeal(CurrentUser user, long penaltyId, String text) {
		repository.findPenalty(penaltyId)
			.filter(penalty -> penalty.userId() == user.id())
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "penalty.not_found"));
		if (!repository.appeal(penaltyId, text.strip(), OffsetDateTime.now(clock))) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "appeal.not_possible");
		}
		audit.record(user.id(), "penalty.appealed", "penalty", penaltyId);
	}

	// ───────────── Менеджер ─────────────

	/** Открытые жалобы: менеджер видит жалобы от людей своего пола, главный — все. */
	List<ReportView> openReports(CurrentUser manager) {
		var now = OffsetDateTime.now(clock);
		return repository.findOpenReports()
			.stream()
			.map(report -> view(report, now))
			.filter(view -> manager.managesSex() == null || view.reporterSex() == manager.managesSex())
			.toList();
	}

	private ReportView view(Report report, OffsetDateTime now) {
		var target = profiles.summary(report.targetProfileId());
		var owner = target.map(Profiles.Summary::ownerUserId).orElse(null);
		var proposed = owner == null ? null : Ladder.next(report.reason(), repository.countPenalties(owner, report.reason()));
		return new ReportView(report, profiles.summary(report.reporterProfileId()).map(Profiles.Summary::sex).orElse(null),
				now.isAfter(report.dueAt()), proposed, repository.findPenaltiesOfProfile(report.targetProfileId()));
	}

	/**
	 * Решение по жалобе. Если жалоба верна, применяется мера по лестнице. Решает менеджер:
	 * программа только подсказывает, какая мера положена.
	 */
	@Transactional
	void resolve(CurrentUser manager, long reportId, boolean justified, String note) {
		var report = repository.findReport(reportId).orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "report.not_found"));
		var reporterSex = profiles.summary(report.reporterProfileId()).map(Profiles.Summary::sex).orElse(null);
		if (manager.managesSex() != null && reporterSex != null && reporterSex != manager.managesSex()) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "report.not_found");
		}
		var now = OffsetDateTime.now(clock);
		if (!repository.resolveReport(reportId, manager.id(), justified, note == null || note.isBlank() ? null : note.strip(), now)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "report.resolved");
		}
		audit.record(manager.id(), justified ? "report.justified" : "report.rejected", "report", reportId);
		profiles.summary(report.reporterProfileId())
			.map(Profiles.Summary::ownerUserId)
			.ifPresent(owner -> notifications.send(owner, "report.resolved", reportId));
		if (justified) {
			profiles.summary(report.targetProfileId())
				.filter(target -> target.ownerUserId() != null)
				.ifPresent(target -> punish(manager, target, report.reason(), reportId, now));
		}
	}

	private void punish(CurrentUser manager, Profiles.Summary target, Reason reason, Long reportId, OffsetDateTime now) {
		long owner = target.ownerUserId();
		var kind = Ladder.next(reason, repository.countPenalties(owner, reason));
		long id = repository.insertPenalty(owner, target.id(), kind, reason.name(), reportId, manager.id(), now,
				kind == Kind.RESTRICTION ? now.plus(RESTRICTION) : null, now.plus(APPEAL_PERIOD));
		audit.record(manager.id(), "penalty." + kind.name().toLowerCase(), "penalty", id);
		notifications.send(owner, "penalty." + kind.name().toLowerCase(), id);
		if (kind == Kind.BAN) {
			pairs.withdraw(target.id(), manager.id(), "MODERATION");
			accounts.block(manager.id(), owner);
		}
	}

	List<Penalty> appeals(CurrentUser chief) {
		requireChief(chief);
		return repository.findAppeals();
	}

	/** Менеджер записывает обжалование со слов человека: с закрытым аккаунтом сам он войти не может. */
	@Transactional
	void appealByPhone(CurrentUser manager, long penaltyId, String text) {
		if (!repository.appeal(penaltyId, text.strip(), OffsetDateTime.now(clock))) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "appeal.not_possible");
		}
		audit.record(manager.id(), "penalty.appeal_recorded", "penalty", penaltyId);
	}

	/** Обжалование решает главный менеджер. Отмена закрытия аккаунта возвращает вход. */
	@Transactional
	void decideAppeal(CurrentUser chief, long penaltyId, boolean cancel) {
		requireChief(chief);
		var penalty = repository.findPenalty(penaltyId).orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "penalty.not_found"));
		if (!repository.decideAppeal(penaltyId, cancel)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "appeal.not_possible");
		}
		audit.record(chief.id(), cancel ? "penalty.cancelled" : "penalty.upheld", "penalty", penaltyId);
		if (cancel && penalty.kind() == Kind.BAN) {
			accounts.unblock(chief.id(), penalty.userId());
		}
		notifications.send(penalty.userId(), cancel ? "appeal.cancelled" : "appeal.upheld", penaltyId);
	}

	// ───────────── Правила для подбора ─────────────

	/** Не предлагать тех, с кем есть блокировка в любую сторону, и тех, у кого действует мера. */
	@Override
	public Set<Long> excludedFor(long profileId) {
		var excluded = new HashSet<>(repository.blockedEitherWay(profileId));
		excluded.addAll(repository.suspendedProfiles(OffsetDateTime.now(clock)));
		return excluded;
	}

	/** Пока действует ограничение, человеку никого не предлагают — и ответить кандидату он не может. */
	@Override
	public boolean suspended(long profileId) {
		return repository.suspended(profileId, OffsetDateTime.now(clock));
	}

	@EventListener
	void on(ProfileDeleted event) {
		repository.eraseReportTextsOf(event.profileId());
	}

	/** Жаловаться и блокировать можно только того, кого человек видел: кандидата или человека из своей пары. */
	private void requireKnown(long mine, long targetId) {
		boolean known = pairs.partnersOf(mine).contains(targetId)
				|| matching.current(mine).stream().anyMatch(candidate -> candidate.profileId() == targetId);
		if (!known) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found");
		}
	}

	private long myProfile(CurrentUser user) {
		return profiles.ofOwner(user.id())
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"))
			.id();
	}

	private static void requireChief(CurrentUser user) {
		if (user.role() != Role.CHIEF_MANAGER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
	}

}
