package kg.kismet.matching.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import kg.kismet.matching.MatchCard;
import kg.kismet.matching.MatchCard.Topic;
import kg.kismet.profile.Children;
import kg.kismet.profile.FutureLiving;
import kg.kismet.profile.OwnMeans;
import kg.kismet.profile.PartnerMeans;
import kg.kismet.profile.MatchingInputs;
import kg.kismet.profile.ReadyToMarry;
import kg.kismet.profile.ReligionLevel;
import kg.kismet.questionnaire.Answer;
import kg.kismet.questionnaire.Question;
import kg.kismet.questionnaire.Section;

/**
 * Правила совместимости из ТЗ (раздел 6). Чистые функции: на входе две анкеты с ответами,
 * на выходе — подходит ли пара и на сколько процентов. Ни базы, ни сети, ни времени.
 * <p>
 * Три шага: жёсткий фильтр → процент с двух сторон → красные предупреждения.
 * Изменили правило или вес — увеличьте {@link #VERSION}: номер записывается рядом с каждым
 * сохранённым процентом, и по нему видно, по каким правилам тот посчитан. Сами проценты обновит
 * ночной пересчёт: он каждую ночь считает всё заново.
 */
public final class MatchRules {

	public static final int VERSION = 1;

	/** Веса разделов, в сумме 100. */
	static final Map<String, Integer> WEIGHTS = Map.of("FAMILY", 30, "RELIGION", 15, "CHARACTER", 15, "COMMUNICATION",
			15, "LIVING", 10, "REQUIREMENTS", 10, "DAILY", 5);

	static final String REQUIREMENTS = "REQUIREMENTS";

	// Вопросы, на которые ссылаются сами правила
	static final long RELIGION_LEVEL = 1;

	static final long CHILDREN_COUNT = 8;

	static final long WOMAN_WORK = 11;

	static final long DRESS = 12;

	static final long TOBACCO = 34;

	private static final int MAX_RED_FLAGS = 3;

	private static final int RED_FLAG_PENALTY = 5;

	private MatchRules() {
	}

	/**
	 * Одна сторона пары. Из анкеты сюда попадает только {@link MatchingInputs}: правило не может
	 * опереться на поле, изменение которого не считается «изменением для подбора».
	 */
	public record Side(MatchingInputs profile, int age, Map<Long, Answer> answers) {
	}

	public record Result(int percent, MatchCard card) {
	}

	// ───────────── Шаг 1. Жёсткий фильтр ─────────────

	/** Причина, по которой пару не показывают; пусто — пара возможна. Правило симметрично. */
	public static Optional<String> rejected(Side a, Side b) {
		if (a.profile().sex() == b.profile().sex()) {
			return Optional.of("sex");
		}
		if (a.profile().readyToMarry() == ReadyToMarry.UNKNOWN || b.profile().readyToMarry() == ReadyToMarry.UNKNOWN) {
			return Optional.of("not_ready");
		}
		return oneWay(a, b).or(() -> oneWay(b, a));
	}

	/** Требования {@code me} к {@code other}. */
	private static Optional<String> oneWay(Side me, Side other) {
		var wants = me.profile();
		var is = other.profile();
		if (other.age() < wants.partnerAgeFrom() || other.age() > wants.partnerAgeTo()) {
			return Optional.of("age");
		}
		if (!wants.partnerMarital().contains(is.maritalStatus())) {
			return Optional.of("marital");
		}
		if (is.children() != Children.NONE && !wants.partnerWithChildren()) {
			return Optional.of("children");
		}
		var level = other.answers().get(RELIGION_LEVEL);
		if (level == null || !wants.partnerReligionLevels().contains(ReligionLevel.values()[level.value() - 1])) {
			return Optional.of("religion");
		}
		boolean meAbroad = wants.futureLiving() == FutureLiving.ABROAD;
		boolean otherHome = is.futureLiving() == FutureLiving.CITY || is.futureLiving() == FutureLiving.VILLAGE;
		if (meAbroad && otherHome) {
			return Optional.of("country");
		}
		var myTobacco = me.answers().get(TOBACCO);
		var otherTobacco = other.answers().get(TOBACCO);
		if (myTobacco != null && otherTobacco != null && myTobacco.value() == 1 && otherTobacco.value() == 4) {
			return Optional.of("tobacco");
		}
		if (wants.languages().stream().noneMatch(is.languages()::contains)) {
			return Optional.of("language");
		}
		return Optional.empty();
	}

	// ───────────── Шаги 2 и 3. Процент ─────────────

	/** @param questions вопросы, входящие в расчёт (действующие; новые — уже набравшие 30 ответов) */
	public static Result score(Side a, Side b, List<Question> questions) {
		var itemsA = items(a, b, questions);
		var itemsB = items(b, a, questions);
		double forA = total(sections(itemsA));
		double forB = total(sections(itemsB));
		var flags = redFlags(a, b, itemsA, itemsB);
		return new Result(combine(forA, forB, flags.size()), card(itemsA, itemsB, flags, forA, forB));
	}

	/** Итог: корень из произведения двух процентов минус 5 за каждое красное предупреждение (не больше трёх). */
	static int combine(double forA, double forB, int redFlags) {
		double value = Math.sqrt(forA * forB) - RED_FLAG_PENALTY * Math.min(redFlags, MAX_RED_FLAGS);
		return (int) Math.max(0, Math.round(value));
	}

	/** Процент одной стороны: среднее по разделам с их весами. Раздел без оценки в расчёт не входит. */
	static double total(Map<String, Double> sectionScores) {
		double sum = 0;
		double weights = 0;
		for (var entry : sectionScores.entrySet()) {
			int weight = WEIGHTS.get(entry.getKey());
			sum += weight * entry.getValue();
			weights += weight;
		}
		return weights == 0 ? 0 : sum / weights;
	}

	/** Одна оценённая тема: вопрос теста или пункт анкеты. */
	record Item(Topic topic, double score, int weight, boolean skill) {
	}

	/** Оценки раздела: сумма (вес × оценка) / сумма весов. Все веса 0 — раздела нет. */
	static Map<String, Double> sections(List<Item> items) {
		var sums = new LinkedHashMap<String, double[]>();
		for (var item : items) {
			var sum = sums.computeIfAbsent(item.topic().section(), key -> new double[2]);
			sum[0] += item.weight() * item.score();
			sum[1] += item.weight();
		}
		var result = new LinkedHashMap<String, Double>();
		sums.forEach((section, sum) -> {
			if (sum[1] > 0) {
				result.put(section, sum[0] / sum[1]);
			}
		});
		return result;
	}

	/** Все темы глазами {@code me}: оценка сходства и вес, который тема имеет для {@code me}. */
	static List<Item> items(Side me, Side other, List<Question> questions) {
		var items = new ArrayList<Item>();
		for (var question : questions) {
			var mine = me.answers().get(question.id());
			var theirs = other.answers().get(question.id());
			if (mine == null || theirs == null) {
				// На вопрос ответил только один (например, 5–7 видят не все) — не сравниваем
				continue;
			}
			int weight = mine.importance() == null ? 1 : mine.importance();
			var topic = new Topic(question.section().name(), question.section() == Section.RELIGION ? null : question.id(),
					null);
			items.add(new Item(topic, questionScore(question, mine.value(), theirs.value()), weight, question.skill()));
		}
		var wants = me.profile();
		var is = other.profile();
		items.add(requirement("READY", 100 - 25.0 * Math.abs(wants.readyToMarry().ordinal() - is.readyToMarry().ordinal())));
		items.add(requirement("REGION",
				wants.partnerRegions() == null || wants.partnerRegions().isEmpty() || wants.partnerRegions().contains(is.region())
						? 100 : 0));
		items.add(requirement("LIVING", living(wants.futureLiving(), is.futureLiving())));
		long common = wants.topValues().stream().filter(is.topValues()::contains).count();
		items.add(requirement("VALUES", Math.round(common * 100.0 / 3)));
		items.add(requirement("MEANS", means(wants.partnerMeans(), is.ownMeans())));
		return items;
	}

	private static Item requirement(String item, double score) {
		return new Item(new Topic(REQUIREMENTS, null, item), score, 1, false);
	}

	static double questionScore(Question question, int a, int b) {
		if (question.skill()) {
			// Умение решать ссоры: важен уровень обоих, а не то, что они одинаковы.
			// Ответ 1 («полностью согласен») — уровень 100, ответ 5 — уровень 0
			return ((5 - a) * 25.0 + (5 - b) * 25.0) / 2;
		}
		if (question.kind() == Question.Kind.SCALE5) {
			return 100 - 25.0 * Math.abs(a - b);
		}
		if (a == b) {
			return 100;
		}
		if (question.neutralValue() != null && (a == question.neutralValue() || b == question.neutralValue())) {
			return 75;
		}
		if (!question.ordinal()) {
			// У вариантов нет порядка («что важнее в религии») — «соседних» не бывает
			return 50;
		}
		return Math.abs(a - b) == 1 ? 50 : 0;
	}

	private static double living(FutureLiving a, FutureLiving b) {
		if (a == b) {
			return 100;
		}
		return a == FutureLiving.FLEXIBLE || b == FutureLiving.FLEXIBLE ? 75 : 25;
	}

	/** Чего я жду от достатка супруга и что у него есть. */
	private static double means(PartnerMeans wants, OwnMeans has) {
		return switch (wants) {
			case NOT_IMPORTANT -> 100;
			case STABLE_INCOME -> switch (has) {
				case HOME_AND_INCOME, INCOME_NO_HOME -> 100;
				case UNSTABLE_INCOME -> 50;
				case STUDYING_OR_NOT_WORKING -> 0;
			};
			case HOME_AND_INCOME -> switch (has) {
				case HOME_AND_INCOME -> 100;
				case INCOME_NO_HOME -> 50;
				case UNSTABLE_INCOME, STUDYING_OR_NOT_WORKING -> 0;
			};
		};
	}

	/** Противоположные мнения о работе жены, одежде, числе детей или достатке. */
	private static List<Topic> redFlags(Side a, Side b, List<Item> itemsA, List<Item> itemsB) {
		var flags = new ArrayList<Topic>();
		for (long id : List.of(WOMAN_WORK, DRESS)) {
			var mine = a.answers().get(id);
			var theirs = b.answers().get(id);
			if (mine != null && theirs != null && Math.abs(mine.value() - theirs.value()) >= 3) {
				flags.add(new Topic("FAMILY", id, null));
			}
		}
		var mine = a.answers().get(CHILDREN_COUNT);
		var theirs = b.answers().get(CHILDREN_COUNT);
		if (mine != null && theirs != null && mine.value() <= 3 && theirs.value() <= 3
				&& Math.abs(mine.value() - theirs.value()) >= 2) {
			flags.add(new Topic("FAMILY", CHILDREN_COUNT, null));
		}
		if (score(itemsA, "MEANS") == 0 || score(itemsB, "MEANS") == 0) {
			flags.add(new Topic(REQUIREMENTS, null, "MEANS"));
		}
		return flags;
	}

	private static double score(List<Item> items, String requirement) {
		return items.stream().filter(item -> requirement.equals(item.topic().item())).findFirst().orElseThrow().score();
	}

	private static MatchCard card(List<Item> itemsA, List<Item> itemsB, List<Topic> flags, double forA, double forB) {
		// Тема общая для двоих: оценка — среднее по всем ответам темы с обеих сторон, важность — наибольшая.
		// Обычно в теме один вопрос. У религии тема одна на весь раздел (номер вопроса карточка не называет),
		// и в неё попадает несколько вопросов. Поэтому сначала собираем все ответы темы, потом считаем среднее:
		// если усреднять по одному, последний вопрос весил бы больше половины, а первый — почти ничего.
		record Ranked(Topic topic, double score, int weight, boolean skill) {
		}
		var byTopic = new LinkedHashMap<Topic, List<Item>>();
		for (var items : List.of(itemsA, itemsB)) {
			for (var item : items) {
				byTopic.computeIfAbsent(item.topic(), topic -> new ArrayList<>()).add(item);
			}
		}
		var ranked = byTopic.entrySet().stream()
			.map(entry -> new Ranked(entry.getKey(), entry.getValue().stream().mapToDouble(Item::score).average().orElse(0),
					entry.getValue().stream().mapToInt(Item::weight).max().orElse(0),
					entry.getValue().stream().anyMatch(Item::skill)))
			.toList();
		var similar = ranked.stream()
			.filter(item -> !item.skill() && item.score() >= 75 && item.weight() > 0)
			.sorted(Comparator.comparingDouble(Ranked::score).reversed().thenComparing(Comparator.comparingInt(Ranked::weight).reversed()))
			.map(Ranked::topic)
			.distinct()
			.limit(3)
			.toList();
		var different = ranked.stream()
			.filter(item -> item.score() <= 50)
			.sorted(Comparator.comparingDouble(Ranked::score).thenComparing(Comparator.comparingInt(Ranked::weight).reversed()))
			.map(Ranked::topic)
			.distinct()
			.limit(3)
			.toList();
		var talk = new ArrayList<>(flags);
		different.stream().filter(topic -> !talk.contains(topic)).forEach(talk::add);
		return new MatchCard(combine(forA, forB, flags.size()), similar, different, talk.stream().limit(3).toList(),
				flags.stream().limit(MAX_RED_FLAGS).toList());
	}

	/** Вопросы, входящие в расчёт: исходные — сразу, добавленные позже — после 30 ответов. */
	public static List<Question> counted(List<Question> active, Map<Long, Integer> answerCounts, int minAnswers) {
		return active.stream()
			.filter(question -> question.core() || answerCounts.getOrDefault(question.id(), 0) >= minAnswers)
			.toList();
	}

}
