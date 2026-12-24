package kg.kismet.profile;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;

/**
 * Изменения одобренной анкеты, которые влияют на подбор: ответы теста и требования к супругу.
 * <p>
 * Зачем ограничение. Процент совпадения считается из ответов двух людей. Если менять свои ответы
 * по одному и каждый раз смотреть, как изменился процент, можно вычислить чужие ответы — в том
 * числе о религии. Поэтому действуют два правила:
 * <ul>
 * <li>после изменения человек не видит ни кандидатов, ни карточек совпадения до ночного пересчёта:
 * сколько бы он ни менял за день, результат он увидит один раз — наутро;</li>
 * <li>таких «дней изменений» — не больше {@link #MAX_PER_PERIOD} за {@link #PERIOD}.</li>
 * </ul>
 * Правила не убирают утечку совсем (процент всегда что-то говорит об ответах другого человека),
 * но делают её медленной: пять наблюдений в месяц вместо сотни за час.
 */
@Service
public class MatchingEdits {

	public static final int MAX_PER_PERIOD = 5;

	public static final Duration PERIOD = Duration.ofDays(30);

	/**
	 * @param pending изменения сделаны, а ночного пересчёта ещё не было: кандидаты пока не показываются
	 * @param left сколько раз в этом периоде ещё можно начать менять
	 * @param availableAt когда снова можно будет менять, если попытки кончились; иначе {@code null}
	 */
	public record State(boolean pending, int left, OffsetDateTime availableAt) {
	}

	private final JdbcClient jdbc;

	private final AuditLog audit;

	private final Clock clock;

	MatchingEdits(JdbcClient jdbc, AuditLog audit, Clock clock) {
		this.jdbc = jdbc;
		this.audit = audit;
		this.clock = clock;
	}

	public boolean pending(long profileId) {
		return jdbc.sql("select exists(select 1 from matching_changes where profile_id = :profile and applied_at is null)")
			.param("profile", profileId)
			.query(Boolean.class)
			.single();
	}

	public State state(long profileId) {
		var now = OffsetDateTime.now(clock);
		boolean pending = pending(profileId);
		int used = used(profileId, now);
		// Пока день изменений открыт, менять можно дальше — он уже посчитан
		int left = Math.max(0, MAX_PER_PERIOD - used);
		return new State(pending, left, left > 0 || pending ? null : availableAt(profileId, now));
	}

	/**
	 * Человек меняет то, что влияет на подбор. Первое изменение открывает «день изменений»;
	 * следующие до ночного пересчёта в него же и входят.
	 *
	 * @throws org.springframework.web.ErrorResponseException 409 {@code changes.limit} — попытки на этот период кончились
	 */
	@Transactional
	public void register(long actorUserId, long profileId) {
		if (pending(profileId)) {
			return;
		}
		var now = OffsetDateTime.now(clock);
		if (used(profileId, now) >= MAX_PER_PERIOD) {
			var problem = ApiProblem.of(HttpStatus.CONFLICT, "changes.limit");
			problem.setProperty("availableAt", availableAt(profileId, now));
			throw new org.springframework.web.ErrorResponseException(HttpStatus.CONFLICT, problem, null);
		}
		// Два одновременных запроса: строку вставит один, второй увидит её как уже открытый день
		int opened = jdbc.sql("""
				insert into matching_changes (profile_id, started_at) values (:profile, :now)
				on conflict (profile_id) where applied_at is null do nothing""")
			.param("profile", profileId)
			.param("now", now)
			.update();
		if (opened > 0) {
			audit.record(actorUserId, "matching.edit_started", "profile", profileId);
		}
	}

	/**
	 * Ночной пересчёт прошёл: изменения, начатые не позже его начала, учтены, люди снова видят
	 * кандидатов. Начатые уже во время пересчёта ждут следующей ночи.
	 * <p>
	 * Заодно стираются учтённые дни изменений старше {@link #PERIOD}: лимит считает только дни внутри
	 * периода, так что эти строки уже ни на что не влияют, а таблица иначе только росла бы.
	 */
	@Transactional
	public void applied(OffsetDateTime recomputeStartedAt) {
		var now = OffsetDateTime.now(clock);
		jdbc.sql("update matching_changes set applied_at = :now where applied_at is null and started_at <= :before")
			.param("now", now)
			.param("before", recomputeStartedAt)
			.update();
		jdbc.sql("delete from matching_changes where applied_at is not null and started_at <= :old")
			.param("old", now.minus(PERIOD))
			.update();
	}

	/** Есть изменения, которые ждут пересчёта дольше этого срока (ночной пересчёт был пропущен). */
	public boolean waitingLongerThan(Duration age) {
		return jdbc.sql("select exists(select 1 from matching_changes where applied_at is null and started_at < :before)")
			.param("before", OffsetDateTime.now(clock).minus(age))
			.query(Boolean.class)
			.single();
	}

	private int used(long profileId, OffsetDateTime now) {
		return jdbc.sql("select count(*) from matching_changes where profile_id = :profile and started_at > :since")
			.param("profile", profileId)
			.param("since", now.minus(PERIOD))
			.query(Integer.class)
			.single();
	}

	/** Когда самый старый день изменений выйдет из периода и освободит попытку. */
	private OffsetDateTime availableAt(long profileId, OffsetDateTime now) {
		return jdbc.sql("select min(started_at) from matching_changes where profile_id = :profile and started_at > :since")
			.param("profile", profileId)
			.param("since", now.minus(PERIOD))
			.query(OffsetDateTime.class)
			.optional()
			.map(oldest -> oldest.plus(PERIOD))
			.orElse(null);
	}

}
