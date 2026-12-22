package kg.kismet.matching;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.matching.internal.MatchRules;
import kg.kismet.matching.internal.MatchRules.Side;
import kg.kismet.matching.internal.ScoreStore;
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

	Matching(Profiles profiles, Questionnaire questionnaire, ScoreStore scores, List<CandidateFilter> filters, Clock clock,
			@Value("${kismet.matching.min-profiles-per-sex:30}") int minProfilesPerSex) {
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
	 */
	public List<Candidate> current(long profileId) {
		if (!gate().open() || !inMatching(profileId) || filters.stream().anyMatch(filter -> filter.suspended(profileId))) {
			return List.of();
		}
		var excluded = new HashSet<Long>();
		var first = new HashSet<Long>();
		filters.forEach(filter -> {
			excluded.addAll(filter.excludedFor(profileId));
			first.addAll(filter.prioritizedFor(profileId));
		});
		first.removeAll(excluded);
		var stored = scores.listFor(profileId).stream().filter(candidate -> !excluded.contains(candidate.profileId())).toList();
		var result = new ArrayList<Candidate>();
		for (long id : first) {
			// Мог не попасть в сохранённые 50 лучших — тогда считаем на месте
			stored.stream()
				.filter(candidate -> candidate.profileId() == id)
				.findFirst()
				.or(() -> inMatching(id) ? card(profileId, id).map(card -> new Candidate(id, card.percent())) : Optional.empty())
				.ifPresent(result::add);
		}
		result.sort(java.util.Comparator.comparingInt(Candidate::percent).reversed());
		stored.stream().filter(candidate -> !first.contains(candidate.profileId())).forEach(result::add);
		return result.stream().limit(SHOWN).toList();
	}

	/** Карточка совпадения двух анкет по их текущим ответам; пусто — пара не проходит жёсткий фильтр. */
	public Optional<MatchCard> card(long profileA, long profileB) {
		return Optional.ofNullable(cards(profileA, List.of(profileB)).get(profileB));
	}

	/**
	 * Карточки совпадения анкеты с несколькими другими. Свои ответы и список вопросов читаются
	 * один раз, а не для каждой карточки. Анкет, не прошедших жёсткий фильтр, в ответе нет.
	 */
	public Map<Long, MatchCard> cards(long profileId, Collection<Long> others) {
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
		scores.deleteAllOf(profileId);
		var me = inMatching(profileId) ? side(profileId) : Optional.<Side>empty();
		if (me.isEmpty()) {
			return;
		}
		var questions = countedQuestions();
		var now = OffsetDateTime.now(clock);
		for (long otherId : profiles.approvedVisible(me.get().profile().sex().opposite())) {
			var other = side(otherId);
			if (other.isEmpty() || MatchRules.rejected(me.get(), other.get()).isPresent()) {
				continue;
			}
			var result = MatchRules.score(me.get(), other.get(), questions);
			int flags = result.card().redFlags().size();
			scores.save(profileId, otherId, result.percent(), flags, now);
			scores.save(otherId, profileId, result.percent(), flags, now);
		}
		scores.prune();
	}

	/** Пересчитать всех: ночью и после смены правил. */
	@Transactional
	public void recomputeAll() {
		var all = new ArrayList<>(profiles.approvedVisible(Sex.MALE));
		// Пары «парень — девушка» считаются со стороны парней; девушек без пары чистим отдельно
		profiles.approvedVisible(Sex.FEMALE).forEach(scores::deleteAllOf);
		all.forEach(this::recompute);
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
		Map<Long, Integer> counts = questionnaire.answerCounts();
		return MatchRules.counted(questionnaire.activeQuestions(), counts, MIN_ANSWERS_FOR_NEW_QUESTION);
	}

}
