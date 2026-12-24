package kg.kismet.matching;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import kg.kismet.shared.TransactionLock;

/** Подбор: кого предлагать анкете и с каким процентом. */
@Service
public class Matching {

	/** Сколько кандидатов человек видит одновременно. */
	public static final int SHOWN = 5;

	private static final Logger log = LoggerFactory.getLogger(Matching.class);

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

	private final TransactionLock locks;

	Matching(Profiles profiles, Questionnaire questionnaire, ScoreStore scores, List<CandidateFilter> filters, Clock clock,
			@Value("${kismet.matching.min-profiles-per-sex:30}") int minProfilesPerSex, MatchingEdits edits,
			TransactionTemplate transactions, TransactionLock locks) {
		this.locks = locks;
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
		// Ответил «интересно», а потом получил ограничение — вне очереди он уже не идёт
		first.removeAll(withheldAmong(first));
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
		var stored = scores.listFor(profileId).stream().filter(candidate -> !excluded.contains(candidate.profileId())).toList();
		// Список считали ночью, а ограничение человек мог получить днём
		var withheld = withheldAmong(stored.stream().map(Candidate::profileId).toList());
		return withheld.isEmpty() ? stored : stored.stream().filter(candidate -> !withheld.contains(candidate.profileId())).toList();
	}

	/** Кого из этих анкет сейчас никому не предлагают. */
	private Set<Long> withheldAmong(Collection<Long> profileIds) {
		if (profileIds.isEmpty()) {
			return Set.of();
		}
		var withheld = new HashSet<Long>();
		filters.forEach(filter -> withheld.addAll(filter.withheldAmong(profileIds)));
		return withheld;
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
		locks.acquire(RECOMPUTE);
		scores.deleteAllOf(profileId);
		var me = inMatching(profileId) ? side(profileId) : Optional.<Side>empty();
		if (me.isEmpty()) {
			return;
		}
		var run = new Run();
		compare(profileId, me.get(), run, withheldAmong(List.of(profileId)).isEmpty());
		// В чужие списки анкета попадает, только если проходит в лучшие (ScoreStore#merge)
		scores.merge(run.rows(), run.startedAt);
	}

	/**
	 * Пересчитать всех: ночью и после смены правил. После пересчёта люди, менявшие ответы или
	 * требования, снова видят кандидатов.
	 * <p>
	 * Каждый парень сравнивается с каждой девушкой — пар столько, сколько парней, умноженное на девушек.
	 * Чтобы работа с базой так не росла: анкета и ответы каждого читаются один раз ({@link Run}); лучшие
	 * кандидаты каждой анкеты копятся в памяти ({@link Best}); в базу они пишутся один раз, пачками.
	 * Запросов и строк получается «по числу анкет», а не «по числу пар».
	 * <p>
	 * Цена — память под анкеты девушек и списки лучших, и то, что ответ, изменённый прямо во время
	 * пересчёта, учтётся только следующей ночью (сам человек до неё кандидатов и так не видит).
	 */
	@Transactional
	public void recomputeAll() {
		long startedNanos = System.nanoTime();
		locks.acquire(RECOMPUTE);
		var run = new Run();
		// Пары «парень — девушка» считаются со стороны парней: обе строки пары получаются за один проход
		for (long man : run.visible(Sex.MALE)) {
			side(man).ifPresent(me -> compare(man, me, run, !run.withheld(Sex.MALE).contains(man)));
		}
		var rows = run.rows();
		scores.replaceAll(rows, run.startedAt);
		// Изменения, сделанные уже во время пересчёта, дождутся следующей ночи
		edits.applied(run.startedAt);
		// Только числа: по ним видно, когда пересчёт перестаёт укладываться в ночь
		log.info("Полный пересчёт подбора: парней {}, девушек {}, строк записано {}, заняло {} мс",
				run.visible(Sex.MALE).size(), run.visible(Sex.FEMALE).size(), rows.size(),
				(System.nanoTime() - startedNanos) / 1_000_000);
	}

	/**
	 * Пересчёты идут по одному. Два одновременных — например, парня и девушки — пишут одни и те же две
	 * строки («он для неё» и «она для него») в разном порядке и могли бы намертво заблокировать друг
	 * друга; а точечный пересчёт во время ночного писал бы в таблицу, которую ночной вот-вот заменит.
	 */
	private static final String RECOMPUTE = "matching:recompute";

	/**
	 * Сравнить анкету со всеми анкетами другого пола. Результат каждой пары идёт в два списка: её
	 * собственный и список того, с кем сравнили.
	 *
	 * @param offered саму анкету сейчас предлагают другим; нет (у владельца действует мера) — в чужие
	 * списки она не идёт. Вернётся она туда с ночным пересчётом после конца меры
	 */
	private void compare(long profileId, Side me, Run run, boolean offered) {
		// Тех, кому уже ответили, и тех, кого сейчас никому не предлагают, не храним: иначе они
		// занимали бы места в списке лучших, и новых кандидатов человек бы не увидел
		var excluded = excludedFor(profileId);
		var opposite = me.profile().sex().opposite();
		excluded.addAll(run.withheld(opposite));
		var hiddenFrom = new HashSet<Long>();
		filters.forEach(filter -> hiddenFrom.addAll(filter.hiddenFrom(profileId)));
		for (long otherId : run.visible(opposite)) {
			var other = run.side(otherId);
			if (other.isEmpty() || MatchRules.rejected(me, other.get()).isPresent()) {
				continue;
			}
			var result = MatchRules.score(me, other.get(), run.questions);
			int flags = result.card().redFlags().size();
			if (!excluded.contains(otherId)) {
				run.offer(new ScoreStore.Row(profileId, otherId, result.percent(), flags));
			}
			if (offered && !hiddenFrom.contains(otherId)) {
				run.offer(new ScoreStore.Row(otherId, profileId, result.percent(), flags));
			}
		}
	}

	/** Один пересчёт: то, что читается один раз, и то, что копится для записи. */
	private final class Run {

		private final OffsetDateTime startedAt = OffsetDateTime.now(clock);

		private final List<Question> questions = countedQuestions();

		private final Map<Sex, List<Long>> visible = new EnumMap<>(Sex.class);

		private final Map<Sex, Set<Long>> withheld = new EnumMap<>(Sex.class);

		private final Map<Long, Optional<Side>> sides = new HashMap<>();

		private final Map<Long, Best> lists = new HashMap<>();

		/** Одобренные и не скрытые анкеты этого пола. */
		List<Long> visible(Sex sex) {
			return visible.computeIfAbsent(sex, profiles::approvedVisible);
		}

		/** Анкеты этого пола, которые сейчас никому не предлагают. Один запрос на весь пересчёт. */
		Set<Long> withheld(Sex sex) {
			return withheld.computeIfAbsent(sex, key -> withheldAmong(visible(key)));
		}

		/** Анкета и ответы того, с кем сравнивают. */
		Optional<Side> side(long profileId) {
			return sides.computeIfAbsent(profileId, Matching.this::side);
		}

		void offer(ScoreStore.Row row) {
			lists.computeIfAbsent(row.owner(), owner -> new Best(scores.kept())).offer(row);
		}

		List<ScoreStore.Row> rows() {
			return lists.values().stream().flatMap(best -> best.rows.stream()).toList();
		}

	}

	/**
	 * Лучшие кандидаты одной анкеты, не больше предела. Когда места кончились, новый кандидат вытесняет
	 * худшего — так в памяти лежат не все пары, а только то, что останется в базе.
	 */
	private static final class Best {

		/** Худший первым: меньше процент, при равном — больше номер анкеты. Обратно порядку показа. */
		private static final Comparator<ScoreStore.Row> WORST_FIRST = Comparator.comparingInt(ScoreStore.Row::percent)
			.thenComparing(Comparator.comparingLong(ScoreStore.Row::candidate).reversed());

		private final PriorityQueue<ScoreStore.Row> rows = new PriorityQueue<>(WORST_FIRST);

		private final int limit;

		Best(int limit) {
			this.limit = limit;
		}

		void offer(ScoreStore.Row row) {
			rows.add(row);
			if (rows.size() > limit) {
				rows.poll();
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
