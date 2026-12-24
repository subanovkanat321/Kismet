package kg.kismet.moderation.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.AccountDeleted;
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
import kg.kismet.shared.TransactionLock;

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

	private final TransactionLock locks;

	ModerationService(ModerationRepository repository, Profiles profiles, Pairs pairs, @Lazy Matching matching,
			Accounts accounts, Notifications notifications, AuditLog audit, Clock clock, TransactionLock locks) {
		this.locks = locks;
		this.repository = repository;
		this.profiles = profiles;
		this.pairs = pairs;
		this.matching = matching;
		this.accounts = accounts;
		this.notifications = notifications;
		this.audit = audit;
		this.clock = clock;
	}

	/** Жалоба, как её видит менеджер. Номеров аккаунтов здесь нет: менеджеру они не нужны. */
	record ReportItem(long id, long reporterProfileId, long targetProfileId, Reason reason, String text,
			OffsetDateTime createdAt, OffsetDateTime dueAt) {
	}

	/**
	 * Прежняя мера в карточке жалобы. Текста обжалования здесь нет: его читает только главный
	 * менеджер, когда решает обжалование.
	 */
	record EarlierPenalty(long id, Kind kind, String reason, OffsetDateTime createdAt, OffsetDateTime until,
			String appealStatus) {
	}

	/** Жалоба для менеджера: что случилось и какая мера положена по правилам, если жалоба верна. */
	record ReportView(ReportItem report, Sex reporterSex, boolean overdue, Kind proposed, List<EarlierPenalty> earlier) {
	}

	/** Мера, как её видят сам человек и главный менеджер (с текстом обжалования). */
	record PenaltyView(long id, long profileId, Kind kind, String reason, OffsetDateTime createdAt, OffsetDateTime until,
			OffsetDateTime appealUntil, String appealText, String appealStatus) {

		static PenaltyView of(Penalty penalty) {
			return new PenaltyView(penalty.id(), penalty.profileId(), penalty.kind(), penalty.reason(), penalty.createdAt(),
					penalty.until(), penalty.appealUntil(), penalty.appealText(), penalty.appealStatus());
		}

	}

	// ───────────── Участник ─────────────

	/** Заблокировать: пара (если есть) закрывается, друг другу их больше не предлагают. */
	@Transactional
	void block(CurrentUser user, long targetId) {
		long mine = myProfile(user);
		long targetOwner = requireKnown(mine, targetId);
		repository.block(user.id(), targetOwner, OffsetDateTime.now(clock));
		pairs.closeBetween(mine, targetId, user.id(), "BLOCKED");
		audit.record(user.id(), "profile.blocked", "profile", targetId);
	}

	/** Пожаловаться: человек заодно блокируется, жалобу разбирает менеджер. */
	@Transactional
	long report(CurrentUser user, long targetId, Reason reason, String text) {
		long mine = myProfile(user);
		long targetOwner = requireKnown(mine, targetId);
		if (repository.hasOpenReport(user.id(), targetOwner)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "report.exists");
		}
		var now = OffsetDateTime.now(clock);
		long id;
		try {
			id = repository.insertReport(mine, targetId, user.id(), targetOwner, reason,
					text == null || text.isBlank() ? null : text.strip(), now, now.plus(REPORT_PERIOD));
		}
		catch (DuplicateKeyException e) {
			// Два нажатия кнопки в одну секунду: проверку выше прошли оба, вторую жалобу не пустила база
			throw ApiProblem.exception(HttpStatus.CONFLICT, "report.exists");
		}
		repository.block(user.id(), targetOwner, now);
		pairs.closeBetween(mine, targetId, user.id(), "BLOCKED");
		audit.record(user.id(), "report.created", "report", id);
		return id;
	}

	List<PenaltyView> myPenalties(CurrentUser user) {
		return repository.findPenaltiesOfUser(user.id()).stream().map(PenaltyView::of).toList();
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

	/**
	 * Открытые жалобы: менеджер видит жалобы от людей своего пола, главный — все.
	 * <p>
	 * Панель запрашивает этот список при каждом переходе между разделами, поэтому запросов здесь
	 * постоянное число, а не «несколько на каждую жалобу»: пол жаловавшихся и прежние меры читаются
	 * сразу для всего списка, и меры — только для жалоб, которые этот менеджер увидит.
	 */
	List<ReportView> openReports(CurrentUser manager) {
		var now = OffsetDateTime.now(clock);
		var open = repository.findOpenReports();
		var sexes = reporterSexes(open);
		var mine = open.stream().filter(report -> manager.manages(sexes.get(report.id()))).toList();
		var targets = mine.stream().map(Report::targetUserId).filter(Objects::nonNull).collect(Collectors.toSet());
		var penalties = repository.findPenaltiesOfUsers(targets).stream().collect(Collectors.groupingBy(Penalty::userId));
		return mine.stream()
			.map(report -> view(report, sexes.get(report.id()), penalties.getOrDefault(report.targetUserId(), List.of()), now))
			.toList();
	}

	/** @param penalties все меры того, на кого жалуются, от новых к старым */
	private static ReportView view(Report report, Sex reporterSex, List<Penalty> penalties, OffsetDateTime now) {
		// Ступень лестницы — по числу прежних мер за то же; отменённые по обжалованию не считаются
		long same = penalties.stream()
			.filter(penalty -> report.reason().name().equals(penalty.reason()) && !"CANCELLED".equals(penalty.appealStatus()))
			.count();
		var proposed = report.targetUserId() == null ? null : Ladder.next(report.reason(), (int) same);
		var earlier = penalties.stream()
			.map(penalty -> new EarlierPenalty(penalty.id(), penalty.kind(), penalty.reason(), penalty.createdAt(), penalty.until(),
					penalty.appealStatus()))
			.toList();
		var item = new ReportItem(report.id(), report.reporterProfileId(), report.targetProfileId(), report.reason(),
				report.text(), report.createdAt(), report.dueAt());
		return new ReportView(item, reporterSex, now.isAfter(report.dueAt()), proposed, earlier);
	}

	/**
	 * Пол жаловавшихся, по номеру жалобы (пусто — человека уже нет): то же правило, что в
	 * {@link #reporterSex}, но для всего списка сразу.
	 */
	private Map<Long, Sex> reporterSexes(List<Report> reports) {
		var byProfile = profiles.summaries(reports.stream().map(Report::reporterProfileId).collect(Collectors.toSet()));
		// Анкеты из жалобы уже нет — берём нынешнюю анкету того же человека
		var orphans = reports.stream()
			.filter(report -> !byProfile.containsKey(report.reporterProfileId()) && report.reporterUserId() != null)
			.map(Report::reporterUserId)
			.collect(Collectors.toSet());
		var current = profiles.numbersByOwner(orphans);
		var byCurrent = profiles.summaries(current.values());
		var sexes = new HashMap<Long, Sex>();
		for (var report : reports) {
			var summary = byProfile.get(report.reporterProfileId());
			if (summary == null && report.reporterUserId() != null) {
				summary = byCurrent.get(current.get(report.reporterUserId()));
			}
			sexes.put(report.id(), summary == null ? null : summary.sex());
		}
		return sexes;
	}

	/** Пол того, кто жаловался: по анкете из жалобы, а если её уже нет — по нынешней анкете человека. */
	private Sex reporterSex(Report report) {
		return profiles.summary(report.reporterProfileId())
			.or(() -> report.reporterUserId() == null ? java.util.Optional.empty() : profiles.ofOwner(report.reporterUserId()))
			.map(Profiles.Summary::sex)
			.orElse(null);
	}

	/**
	 * Решение по жалобе. Если жалоба верна, применяется мера по лестнице. Решает менеджер:
	 * программа только подсказывает, какая мера положена.
	 */
	@Transactional
	void resolve(CurrentUser manager, long reportId, boolean justified, String note) {
		var report = repository.findReport(reportId).orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "report.not_found"));
		if (!manager.manages(reporterSex(report))) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "report.not_found");
		}
		if (report.targetUserId() != null) {
			// Решения о мерах одному человеку — по очереди. Иначе две жалобы, решённые одновременно, обе
			// посчитали бы «прежних мер нет» и дали бы два предупреждения вместо предупреждения и ограничения
			locks.acquire("penalty:" + report.targetUserId());
		}
		var now = OffsetDateTime.now(clock);
		// Анкеты, на которую жаловались, уже нет: о человеке не остаётся ни текста жалобы, ни заметки
		boolean targetGone = profiles.summary(report.targetProfileId()).isEmpty();
		var kept = targetGone || note == null || note.isBlank() ? null : note.strip();
		if (!repository.resolveReport(reportId, manager.id(), justified, kept, now)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "report.resolved");
		}
		if (targetGone) {
			repository.eraseTextOf(reportId);
		}
		audit.record(manager.id(), justified ? "report.justified" : "report.rejected", "report", reportId);
		if (report.reporterUserId() != null && profiles.ofOwner(report.reporterUserId()).isPresent()) {
			notifications.send(report.reporterUserId(), "report.resolved", reportId);
		}
		if (justified && report.targetUserId() != null) {
			punish(manager, report.targetUserId(), report.targetProfileId(), report.reason(), reportId, now);
		}
	}

	/**
	 * @param reportedProfileId анкета, на которую жаловались; мера записывается на аккаунт, а номер
	 * анкеты остаётся для справки (самой анкеты может уже не быть)
	 */
	private void punish(CurrentUser manager, long owner, long reportedProfileId, Reason reason, Long reportId,
			OffsetDateTime now) {
		var current = profiles.ofOwner(owner);
		var kind = Ladder.next(reason, repository.countPenalties(owner, reason));
		long id = repository.insertPenalty(owner, current.map(Profiles.Summary::id).orElse(reportedProfileId), kind,
				reason.name(), reportId, manager.id(), now, kind == Kind.RESTRICTION ? now.plus(RESTRICTION) : null,
				now.plus(APPEAL_PERIOD));
		audit.record(manager.id(), "penalty." + kind.name().toLowerCase(Locale.ROOT), "penalty", id);
		notifications.send(owner, "penalty." + kind.name().toLowerCase(Locale.ROOT), id);
		if (kind == Kind.BAN) {
			current.ifPresent(profile -> pairs.withdraw(profile.id(), manager.id(), "MODERATION"));
			accounts.block(manager.id(), owner);
		}
	}

	List<PenaltyView> appeals(CurrentUser chief) {
		requireChief(chief);
		return repository.findAppeals().stream().map(PenaltyView::of).toList();
	}

	/**
	 * Менеджер записывает обжалование со слов человека: с закрытым аккаунтом сам он войти не может.
	 * Записать может менеджер, который ведёт анкеты его пола, или главный: чужие меры менеджеру не видны.
	 */
	@Transactional
	void appealByPhone(CurrentUser manager, long penaltyId, String text) {
		var penalty = repository.findPenalty(penaltyId)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "penalty.not_found"));
		if (!manager.manages(profiles.ofOwner(penalty.userId()).map(Profiles.Summary::sex).orElse(null))) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "penalty.not_found");
		}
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
		locks.acquire("penalty:" + penalty.userId());
		if (!repository.decideAppeal(penaltyId, cancel)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "appeal.not_possible");
		}
		audit.record(chief.id(), cancel ? "penalty.cancelled" : "penalty.upheld", "penalty", penaltyId);
		// Вход возвращается, только если не осталось другого закрытия аккаунта: их может быть два
		// (по разным жалобам), и отмена одного не отменяет второе
		if (cancel && penalty.kind() == Kind.BAN && !repository.hasActiveBan(penalty.userId())) {
			accounts.unblock(chief.id(), penalty.userId());
		}
		if (profiles.ofOwner(penalty.userId()).isEmpty()) {
			// Анкеты уже нет: текст был нужен только для этого решения
			repository.eraseAppealTextOf(penaltyId);
		}
		notifications.send(penalty.userId(), cancel ? "appeal.cancelled" : "appeal.upheld", penaltyId);
	}

	// ───────────── Правила для подбора ─────────────

	/** Не предлагать тех, с кем есть блокировка в любую сторону. */
	@Override
	public Set<Long> excludedFor(long profileId) {
		return profiles.ofOwners(blockedWith(profileId));
	}

	/** Тех, у кого действует ограничение или закрыт аккаунт, не предлагают никому. */
	@Override
	public Set<Long> withheldAmong(Collection<Long> profileIds) {
		var summaries = profiles.summaries(profileIds).values();
		var owners = summaries.stream().map(Profiles.Summary::ownerUserId).filter(Objects::nonNull).collect(Collectors.toSet());
		var suspended = repository.suspendedAmong(owners, OffsetDateTime.now(clock));
		return summaries.stream()
			.filter(summary -> suspended.contains(summary.ownerUserId()))
			.map(Profiles.Summary::id)
			.collect(Collectors.toSet());
	}

	/** Блокировка действует в обе стороны: заблокированным эту анкету тоже не предлагают. */
	@Override
	public Set<Long> hiddenFrom(long profileId) {
		return profiles.ofOwners(blockedWith(profileId));
	}

	private Set<Long> blockedWith(long profileId) {
		var owner = profiles.summary(profileId).map(Profiles.Summary::ownerUserId).orElse(null);
		return owner == null ? Set.of() : repository.blockedEitherWay(owner);
	}

	/** Пока действует ограничение, человеку никого не предлагают — и ответить кандидату он не может. */
	@Override
	public boolean suspended(long profileId) {
		var owner = profiles.summary(profileId).map(Profiles.Summary::ownerUserId).orElse(null);
		return owner != null && repository.suspended(owner, OffsetDateTime.now(clock));
	}

	/**
	 * Анкета удалена. Блокировки и меры остаются: они записаны на аккаунт и действуют на новую
	 * анкету того же человека. Стирается свободный текст — то, что человек писал сам, и то, что
	 * писали о нём.
	 */
	@EventListener
	void on(ProfileDeleted event) {
		repository.eraseTextsWrittenBy(event.profileId());
		repository.eraseResolvedAbout(event.profileId());
		if (event.ownerUserId() != null) {
			repository.eraseDecidedAppealTextsOf(event.ownerUserId());
		}
	}

	/** Аккаунт удалён: войти в него больше нельзя, блокировки не нужны. Меры остаются без текста. */
	@EventListener
	void on(AccountDeleted event) {
		repository.forgetBlocksOf(event.userId());
	}

	/**
	 * Жаловаться и блокировать можно только того, кого человек видел: кандидата или человека из своей пары.
	 *
	 * @return аккаунт владельца этой анкеты
	 */
	private long requireKnown(long mine, long targetId) {
		boolean known = pairs.partnersOf(mine).contains(targetId)
				|| matching.current(mine).stream().anyMatch(candidate -> candidate.profileId() == targetId);
		var owner = known ? profiles.summary(targetId).map(Profiles.Summary::ownerUserId).orElse(null) : null;
		if (owner == null) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found");
		}
		return owner;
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
