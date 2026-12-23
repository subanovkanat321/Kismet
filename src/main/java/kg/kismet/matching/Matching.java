package kg.kismet.matching;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.matching.internal.MatchRules;
import kg.kismet.matching.internal.MatchRules.Side;
import kg.kismet.matching.internal.ScoreStore;
import kg.kismet.profile.MatchingEdits;
import kg.kismet.profile.ProfileDraft;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.questionnaire.Question;
import kg.kismet.questionnaire.Questionnaire;
import kg.kismet.shared.Sex;

/** Подбор: кого предлагать анкете и с каким процентом. */
@Service
public class Matching {

	/** Сколько кандидатов человек видит одновременно. */
	public static final int SHOWN = 5;

	/** Новый вопрос входит в расчёт, когда на него ответили столько людей. */
	static final int MIN_ANSWERS_FOR_NEW_QUESTION = 30;

	/** Кандидат с процентом. */
	public record Candidate(long profileId, int percent) {
	}

	/** @param needed сколько одобренных анкет каждого пола нужно, чтобы список открылся */
	public record Gate(boolean open, int men, int women, int needed) {
	}

	private final Profiles profiles;

	private final Questionnaire questionnaire;

	private final ScoreStore scores;

	private final List<CandidateFilter> filters;

	private final Clock clock;

	private final int minProfilesPerSex;

	private final MatchingEdits edits;

	private final TransactionTemplate transactions;

	Matching(Profiles profiles, Questionnaire questionnaire, ScoreStore scores, List<CandidateFilter> filters, Clock clock,
			@Value("${kismet.matching.min-profiles-per-sex:30}") int minProfilesPerSex, MatchingEdits edits,
			TransactionTemplate transactions) {
		this.edits = edits;
		this.transactions = transactions;
		this.profiles = profiles;
		this.questionnaire = questionnaire;
		this.scores = scores;
		this.filters = filters;
		this.clock = clock;
		this.minProfilesPerSex = minProfilesPerSex;
	}

	/** Список кандидатов открывается, когда набралось достаточно одобренных анкет каждого пола. */
	public Gate gate() {
		var counts = profiles.approvedCounts();
		int men = counts.get(Sex.MALE);
		int women = counts.get(Sex.FEMALE);
		return new Gate(men >= minProfilesPerSex && women >= minProfilesPerSex, men, women, minProfilesPerSex);
	}

	/**
	 * Пять лучших кандидатов анкеты прямо сейчас. Тех, кому человек уже ответил, здесь нет —
	 * на их место встают следующие по проценту.
	 * <p>
	 * Пусто, пока человек меняет ответы или требования и ночной пересчёт ещё не прошёл
	 * ({@link MatchingEdits}): иначе по скачкам процента можно вычислить чужие ответы.
	 */
	public List<Candidate> current(long profileId) {
		if (!gate().open() || !inMatching(profileId) || edits.pending(profileId)
				|| filters.stream().anyMatch(filter -> filter.suspended(profileId))) {
			return List.of();
		}
		var excluded = excludedFor(profileId);
		var first = new HashSet<Long>();
		filters.forEach(filter -> first.addAll(filter.prioritizedFor(profileId)));
		first.removeAll(excluded);
		var stored = stored(profileId, excluded);
		var result = new ArrayList<Candidate>();
		for (long id : first) {
			// Мог не попасть в сохранённые лучшие — тогда считаем на месте
			stored.stream()
				.filter(candidate -> candidate.profileId() == id)
				.findFirst()
				.or(() -> inMatching(id) ? card(profileId, id).map(card -> new Candidate(id, card.percent())) : Optional.empty())
				.ifPresent(result::add);
		}
		result.sort(BEST_FIRST);
		stored.stream().filter(candidate -> !first.contains(candidate.profileId())).forEach(result::add);
		// Сначала выбираем пятерых (ответившие «интересно» — вне очереди), потом ставим их по проценту:
		// по месту в списке не видно, кто из них уже проявил интерес
		return result.stream().limit(SHOWN).sorted(BEST_FIRST).toList();
	}

	private static final Comparator<Candidate> BEST_FIRST = Comparator.comparingInt(Candidate::percent)
		.reversed()
		.thenComparingLong(Candidate::profileId);

	/** Сохранённые кандидаты, которых ещё можно показать. */
	private List<Candidate> stored(long profileId, Set<Long> excluded) {
		var stored = usable(profileId, excluded);
		if (stored.size() >= SHOWN || scores.countFor(profileId) < scores.kept()) {
			return stored;
		}
		// Хранится только часть лучших. Человек ответил почти всем из них, а подходящие люди ещё
		// могут быть — считаем заново: в хранилище попадут те, кому он ещё не отвечал
		transactions.executeWithoutResult(status -> recompute(profileId));
		return usable(profileId, excluded);
	}

	private List<Candidate> usable(long profileId, Set<Long> excluded) {
		return scores.listFor(profileId).stream().filter(candidate -> !excluded.contains(candidate.profileId())).toList();
	}

	private Set<Long> excludedFor(long profileId) {
		var excluded = new HashSet<Long>();
		filters.forEach(filter -> excluded.addAll(filter.excludedFor(profileId)));
		return excluded;
	}

	/**
	 * Карточка совпадения двух анкет по их текущим ответам; пусто — пара не проходит жёсткий фильтр.
	 * Для самого сервиса и менеджера. Участнику карточку отдаёт {@link #visibleCard}.
	 */
	public Optional<MatchCard> card(long profileA, long profileB) {
		return Optional.ofNullable(cards(profileA, List.of(profileB)).get(profileB));
	}

	/** Карточка для показа участнику — владельцу анкеты {@code viewerProfileId}. */
	public Optional<MatchCard> visibleCard(long viewerProfileId, long otherProfileId) {
		return Optional.ofNullable(visibleCards(viewerProfileId, List.of(otherProfileId)).get(otherProfileId));
	}

	/**
	 * Карточки для показа участнику. Пусто, если его анкета не одобрена или он меняет ответы и ночной
	 * пересчёт ещё не прошёл: карточка считается из текущих ответов, и без этого запрета черновик
	 * (где изменения не ограничены) или открытая пара давали бы тот же способ вычислить чужие ответы.
	 */
	public Map<Long, MatchCard> visibleCards(long viewerProfileId, Collection<Long> others) {
		boolean approved = profiles.summary(viewerProfileId)
			.filter(profile -> profile.status() == ProfileStatus.APPROVED)
			.isPresent();
		return approved && !edits.pending(viewerProfileId) ? cards(viewerProfileId, others) : Map.of();
	}

	/**
	 * Карточки совпадения анкеты с несколькими другими. Свои ответы и список вопросов читаются
	 * один раз, а не для каждой карточки. Анкет, не прошедших жёсткий фильтр, в ответе нет.
	 */
	Map<Long, MatchCard> cards(long profileId, Collection<Long> others) {
		var me = side(profileId);
		if (me.isEmpty() || others.isEmpty()) {
			return Map.of();
		}
		var questions = countedQuestions();
		var cards = new LinkedHashMap<Long, MatchCard>();
		for (long otherId : others) {
			side(otherId).filter(other -> MatchRules.rejected(me.get(), other).isEmpty())
				.ifPresent(other -> cards.put(otherId, MatchRules.score(me.get(), other, questions).card()));
		}
		return cards;
	}

	/**
	 * Пересчитать анкету со всеми анкетами другого пола. Вызывается после одобрения и после
	 * изменения ответов. Повторный вызов безопасен: результат тот же.
	 */
	@Transactional
	public void recompute(long profileId) {
		recompute(profileId, new Run());
		scores.prune();
	}

	/**
	 * Пересчитать всех: ночью и после смены правил. После пересчёта люди, менявшие ответы или
	 * требования, снова видят кандидатов.
	 * <p>
	 * Каждая девушка сравнивается с каждым парнем, поэтому её анкету и ответы читаем один раз
	 * за ночь ({@link Run}), а не заново для каждого парня: запросов к базе становится
	 * «парни + девушки» вместо «парни × девушки». Лишние строки тоже убираем один раз, в конце.
	 * Цена — память под анкеты одного пола и то, что ответ, изменённый прямо во время пересчёта,
	 * учтётся только следующей ночью (сам человек до неё кандидатов и так не видит).
	 */
	@Transactional
	public void recomputeAll() {
		var run = new Run();
		// Пары «парень — девушка» считаются со стороны парней; девушек без пары чистим отдельно
		profiles.approvedVisible(Sex.FEMALE).forEach(scores::deleteAllOf);
		profiles.approvedVisible(Sex.MALE).forEach(profileId -> recompute(profileId, run));
		scores.prune();
		// Изменения, сделанные уже во время пересчёта, дождутся следующей ночи
		edits.applied(run.startedAt);
	}

	/** То, что за один пересчёт читается один раз: вопросы, входящие в расчёт, и анкеты второй стороны. */
	private final class Run {

		private final OffsetDateTime startedAt = OffsetDateTime.now(clock);

		private final List<Question> questions = countedQuestions();

		private final Map<Long, Optional<Side>> others = new HashMap<>();

		Optional<Side> other(long profileId) {
			return others.computeIfAbsent(profileId, Matching.this::side);
		}

	}

	private void recompute(long profileId, Run run) {
		scores.deleteAllOf(profileId);
		var me = inMatching(profileId) ? side(profileId) : Optional.<Side>empty();
		if (me.isEmpty()) {
			return;
		}
		// Хранится не всё, а лучшие (ScoreStore#kept). Тех, кому уже ответили, не храним: иначе они
		// занимали бы места, и после полусотни ответов новых кандидатов человек бы не увидел
		var excluded = excludedFor(profileId);
		var hiddenFrom = new HashSet<Long>();
		filters.forEach(filter -> hiddenFrom.addAll(filter.hiddenFrom(profileId)));
		for (long otherId : profiles.approvedVisible(me.get().profile().sex().opposite())) {
			var other = run.other(otherId);
			if (other.isEmpty() || MatchRules.rejected(me.get(), other.get()).isPresent()) {
				continue;
			}
			var result = MatchRules.score(me.get(), other.get(), run.questions);
			int flags = result.card().redFlags().size();
			if (!excluded.contains(otherId)) {
				scores.save(profileId, otherId, result.percent(), flags, run.startedAt);
			}
			if (!hiddenFrom.contains(otherId)) {
				scores.save(otherId, profileId, result.percent(), flags, run.startedAt);
			}
		}
	}

	private boolean inMatching(long profileId) {
		return profiles.summary(profileId)
			.filter(profile -> profile.status() == ProfileStatus.APPROVED && !profile.hidden())
			.isPresent();
	}

	private Optional<Side> side(long profileId) {
		return profiles.draft(profileId)
			.filter(Matching::complete)
			.map(draft -> new Side(draft, Period.between(draft.birthDate(), LocalDate.now(clock)).getYears(),
					questionnaire.answers(profileId)));
	}

	/** Одобренная анкета заполнена полностью; проверка — на случай стёртых по отзыву согласия данных. */
	private static boolean complete(ProfileDraft draft) {
		return draft.sex() != null && draft.birthDate() != null && draft.partnerAgeFrom() != null
				&& draft.partnerAgeTo() != null && draft.partnerMarital() != null && draft.partnerWithChildren() != null
				&& draft.partnerReligionLevels() != null && draft.languages() != null && draft.topValues() != null
				&& draft.readyToMarry() != null && draft.futureLiving() != null && draft.maritalStatus() != null
				&& draft.children() != null && draft.ownMeans() != null && draft.partnerMeans() != null;
	}

	private List<Question> countedQuestions() {
		var active = questionnaire.activeQuestions();
		// Число ответов нужно только вопросам, добавленным после запуска: они входят в расчёт после 30 ответов.
		// Пока таких вопросов нет, запроса нет вовсе, а раньше на каждую карточку читалась вся таблица ответов
		var added = active.stream().filter(question -> !question.core()).map(Question::id).toList();
		return MatchRules.counted(active, questionnaire.answerCounts(added), MIN_ANSWERS_FOR_NEW_QUESTION);
	}

}
