package kg.kismet.matching.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import kg.kismet.matching.MatchCard.Topic;
import kg.kismet.profile.Children;
import kg.kismet.profile.FutureLiving;
import kg.kismet.profile.Language;
import kg.kismet.profile.LifeValue;
import kg.kismet.profile.MaritalStatus;
import kg.kismet.profile.OwnMeans;
import kg.kismet.profile.PartnerMeans;
import kg.kismet.profile.ReadyToMarry;
import kg.kismet.profile.Region;
import kg.kismet.profile.ReligionLevel;
import kg.kismet.questionnaire.Answer;
import kg.kismet.questionnaire.Question;
import kg.kismet.questionnaire.Section;
import kg.kismet.shared.Sex;

class MatchRulesTests {

	// ───────────── Пример из ТЗ ─────────────

	/** Раздел 6 ТЗ: Азамат и Айжана. 78,3% и 77,1% → корень 77,7% → минус 5 за одно предупреждение → 73%. */
	@Test
	void exampleFromSpecGives73() {
		var aizhanaForAzamat = sections(80, 90, 70, 75, 60, 85, 90);
		var azamatForAizhana = sections(74, 86, 70, 80, 70, 85, 80);

		double forAzamat = MatchRules.total(aizhanaForAzamat);
		double forAizhana = MatchRules.total(azamatForAizhana);

		assertThat(forAzamat).isCloseTo(78.3, within(0.06));
		assertThat(forAizhana).isCloseTo(77.1, within(0.06));
		assertThat(Math.sqrt(forAzamat * forAizhana)).isCloseTo(77.7, within(0.06));
		assertThat(MatchRules.combine(forAzamat, forAizhana, 1)).isEqualTo(73);
	}

	/** Там же: 95% и 40% — простое среднее дало бы 68%, формула даёт 62%. */
	@Test
	void oneSidedPairIsPulledDown() {
		assertThat(MatchRules.combine(95, 40, 0)).isEqualTo(62);
	}

	@Test
	void redFlagsCostFivePointsEachButNotMoreThanThree() {
		assertThat(MatchRules.combine(80, 80, 0)).isEqualTo(80);
		assertThat(MatchRules.combine(80, 80, 2)).isEqualTo(70);
		assertThat(MatchRules.combine(80, 80, 3)).isEqualTo(65);
		assertThat(MatchRules.combine(80, 80, 4)).isEqualTo(65);
		assertThat(MatchRules.combine(10, 10, 3)).isZero();
	}

	@Test
	void weightsSumTo100() {
		assertThat(MatchRules.WEIGHTS.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
	}

	// ───────────── Оценка одного вопроса ─────────────

	@Test
	void scaleQuestionLoses25PerStep() {
		var q = scale(14, Section.FAMILY);

		assertThat(List.of(1, 2, 3, 4, 5).stream().map(b -> MatchRules.questionScore(q, 1, b)))
			.containsExactly(100.0, 75.0, 50.0, 25.0, 0.0);
	}

	@Test
	void choiceQuestionSameAdjacentFarAndDontKnow() {
		var children = new Question(8, Section.FAMILY, Question.Kind.CHOICE, "", "", true, true, null, Set.of(), 8, true,
				List.of(), 4, false, true);

		assertThat(MatchRules.questionScore(children, 2, 2)).isEqualTo(100);
		assertThat(MatchRules.questionScore(children, 1, 2)).isEqualTo(50);
		assertThat(MatchRules.questionScore(children, 1, 3)).isZero();
		assertThat(MatchRules.questionScore(children, 4, 1)).isEqualTo(75);
		assertThat(MatchRules.questionScore(children, 3, 4)).isEqualTo(75);
	}

	/** Исправление ошибки прототипа: двое, которые оба «не умеют просить прощения», не получают 100%. */
	@Test
	void conflictSkillIsAverageLevelNotSimilarity() {
		var apology = new Question(27, Section.COMMUNICATION, Question.Kind.SCALE5, "", "", false, true, null, Set.of(), 27,
				true, List.of(), null, true, true);

		assertThat(MatchRules.questionScore(apology, 5, 5)).isZero();
		assertThat(MatchRules.questionScore(apology, 1, 1)).isEqualTo(100);
		assertThat(MatchRules.questionScore(apology, 1, 5)).isEqualTo(50);
		assertThat(MatchRules.questionScore(apology, 2, 3)).isEqualTo(62.5);
	}

	// ───────────── Важность ─────────────

	@Test
	void importanceChangesWeightInsideSection() {
		var questions = List.of(scale(10, Section.FAMILY), scale(11, Section.FAMILY));
		var b = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(10, 1, 11, 5));
		// вопрос 10 совпал (100), вопрос 11 — противоположно (0)
		var indifferent = family(MatchRules.items(side(10, 1, 1, 11, 1, 1), b, questions));
		var cares = family(MatchRules.items(side(10, 1, 1, 11, 1, 3), b, questions));
		var ignores = family(MatchRules.items(side(10, 1, 1, 11, 1, 0), b, questions));

		assertThat(indifferent).isEqualTo(50);
		assertThat(cares).isEqualTo(25);
		assertThat(ignores).isEqualTo(100);
	}

	@Test
	void sectionWhereEverythingIsUnimportantDropsOut() {
		var questions = List.of(scale(10, Section.FAMILY), scale(30, Section.LIVING));
		var me = side(10, 1, 0, 30, 2, 1);
		var other = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(10, 5, 30, 2));

		var sections = MatchRules.sections(MatchRules.items(me, other, questions));

		assertThat(sections).doesNotContainKey("FAMILY").containsEntry("LIVING", 100.0);
	}

	@Test
	void questionAnsweredByOnlyOneIsSkipped() {
		var questions = List.of(scale(6, Section.RELIGION), scale(14, Section.FAMILY));
		var me = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(6, 1, 14, 2));
		var other = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(14, 2));

		assertThat(MatchRules.sections(MatchRules.items(me, other, questions))).doesNotContainKey("RELIGION");
	}

	@Test
	void newQuestionCountsOnlyAfter30Answers() {
		var core = scale(14, Section.FAMILY);
		var added = new Question(40, Section.DAILY, Question.Kind.SCALE5, "", "", false, true, null, Set.of(), 40, true,
				List.of(), null, false, false);

		assertThat(MatchRules.counted(List.of(core, added), Map.of(40L, 29), 30)).containsExactly(core);
		assertThat(MatchRules.counted(List.of(core, added), Map.of(40L, 30), 30)).containsExactly(core, added);
	}

	// ───────────── Жёсткий фильтр ─────────────

	@Test
	void ordinaryPairPasses() {
		assertThat(MatchRules.rejected(man(Map.of()), woman(Map.of()))).isEmpty();
	}

	@Test
	void hardFilterRejectsInBothDirections() {
		assertThat(MatchRules.rejected(man(Map.of("age", 40)), woman(Map.of()))).contains("age");
		assertThat(MatchRules.rejected(man(Map.of()), woman(Map.of("age", 19)))).contains("age");
		assertThat(MatchRules.rejected(man(Map.of()), woman(Map.of("maritalStatus", MaritalStatus.DIVORCED)))).contains("marital");
		assertThat(MatchRules.rejected(man(Map.of("children", Children.WITH_ME)), woman(Map.of()))).contains("children");
		assertThat(MatchRules.rejected(man(Map.of("partnerReligionLevels", Set.of(ReligionLevel.NOT_BELIEVER))), woman(Map.of())))
			.contains("religion");
		assertThat(MatchRules.rejected(man(Map.of("futureLiving", FutureLiving.ABROAD)), woman(Map.of()))).contains("country");
		assertThat(MatchRules.rejected(man(Map.of()), woman(Map.of("readyToMarry", ReadyToMarry.UNKNOWN)))).contains("not_ready");
		assertThat(MatchRules.rejected(man(Map.of("languages", Set.of(Language.RUSSIAN))),
				woman(Map.of("languages", Set.of(Language.KYRGYZ)))))
			.contains("language");
		assertThat(MatchRules.rejected(man(Map.of()), man(Map.of()))).contains("sex");
	}

	@Test
	void whoWantsToLiveAnywhereFitsBoth() {
		assertThat(MatchRules.rejected(man(Map.of("futureLiving", FutureLiving.ABROAD)),
				woman(Map.of("futureLiving", FutureLiving.FLEXIBLE))))
			.isEmpty();
	}

	@Test
	void whoDoesNotAcceptTobaccoIsNotShownConstantUser() {
		var strict = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(34, 1));
		var smoker = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(34, 4));
		var sometimes = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(34, 3));

		assertThat(MatchRules.rejected(smoker, strict)).contains("tobacco");
		assertThat(MatchRules.rejected(sometimes, strict)).isEmpty();
	}

	// ───────────── Карточка ─────────────

	@Test
	void oppositeViewsOnWifesWorkRaiseRedFlagAndCostFivePoints() {
		var questions = List.of(scale(11, Section.FAMILY), scale(14, Section.FAMILY), scale(22, Section.CHARACTER));
		var he = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(11, 5, 14, 2, 22, 2));
		var same = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(11, 5, 14, 2, 22, 2));
		var opposite = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(11, 1, 14, 2, 22, 2));

		var calm = MatchRules.score(he, same, questions);
		var flagged = MatchRules.score(he, opposite, questions);

		assertThat(calm.card().redFlags()).isEmpty();
		assertThat(calm.percent()).isEqualTo(100);
		assertThat(flagged.card().redFlags()).containsExactly(new Topic("FAMILY", 11L, null));
		assertThat(flagged.card().talkAbout()).first().isEqualTo(new Topic("FAMILY", 11L, null));
		assertThat(flagged.card().different()).contains(new Topic("FAMILY", 11L, null));
		// раздел «семья»: (0 + 100) / 2 = 50 → итог по весам 30/15/10: (30·50 + 15·100 + 10·100) / 55 ≈ 72,7 → −5
		assertThat(flagged.percent()).isEqualTo(68);
	}

	@Test
	void materialExpectationsCanRaiseRedFlag() {
		var he = Drafts.side(with(Sex.MALE, Map.of("ownMeans", OwnMeans.STUDYING_OR_NOT_WORKING)), Drafts.answers());
		var she = Drafts.side(with(Sex.FEMALE, Map.of("partnerMeans", PartnerMeans.HOME_AND_INCOME)), Drafts.answers());

		assertThat(MatchRules.score(he, she, List.of()).card().redFlags()).containsExactly(new Topic("REQUIREMENTS", null, "MEANS"));
	}

	/** «1–2» и «5 и больше» — предупреждение; соседние ответы и «пока не знаю» — нет. */
	@Test
	void veryDifferentNumberOfChildrenRaisesRedFlag() {
		var one = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(8, 1));

		assertThat(MatchRules.score(one, womanWanting(3), List.of()).card().redFlags()).containsExactly(new Topic("FAMILY", 8L, null));
		assertThat(MatchRules.score(one, womanWanting(2), List.of()).card().redFlags()).isEmpty();
		assertThat(MatchRules.score(one, womanWanting(4), List.of()).card().redFlags()).isEmpty();
	}

	private static MatchRules.Side womanWanting(int children) {
		return Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(8, children));
	}

	/** Где жить: одно и то же — 100; один из двоих готов жить где угодно — 75; разные места — 25. */
	@Test
	void livingPlaceIsSameFlexibleOrDifferent() {
		assertThat(living(FutureLiving.CITY, FutureLiving.CITY)).isEqualTo(100);
		assertThat(living(FutureLiving.FLEXIBLE, FutureLiving.VILLAGE)).isEqualTo(75);
		assertThat(living(FutureLiving.CITY, FutureLiving.FLEXIBLE)).isEqualTo(75);
		assertThat(living(FutureLiving.CITY, FutureLiving.VILLAGE)).isEqualTo(25);
	}

	private static double living(FutureLiving his, FutureLiving hers) {
		return requirement(man(Map.of("futureLiving", his)), woman(Map.of("futureLiving", hers)), "LIVING");
	}

	/** Достаток: чего человек ждёт и что есть у другого. Ноль даёт красное предупреждение (тест ниже). */
	@Test
	void meansAreScoredAgainstWhatIsExpected() {
		assertThat(means(PartnerMeans.NOT_IMPORTANT, OwnMeans.STUDYING_OR_NOT_WORKING)).isEqualTo(100);

		assertThat(means(PartnerMeans.STABLE_INCOME, OwnMeans.HOME_AND_INCOME)).isEqualTo(100);
		assertThat(means(PartnerMeans.STABLE_INCOME, OwnMeans.INCOME_NO_HOME)).isEqualTo(100);
		assertThat(means(PartnerMeans.STABLE_INCOME, OwnMeans.UNSTABLE_INCOME)).isEqualTo(50);
		assertThat(means(PartnerMeans.STABLE_INCOME, OwnMeans.STUDYING_OR_NOT_WORKING)).isZero();

		assertThat(means(PartnerMeans.HOME_AND_INCOME, OwnMeans.HOME_AND_INCOME)).isEqualTo(100);
		assertThat(means(PartnerMeans.HOME_AND_INCOME, OwnMeans.INCOME_NO_HOME)).isEqualTo(50);
		assertThat(means(PartnerMeans.HOME_AND_INCOME, OwnMeans.UNSTABLE_INCOME)).isZero();
		assertThat(means(PartnerMeans.HOME_AND_INCOME, OwnMeans.STUDYING_OR_NOT_WORKING)).isZero();
	}

	private static double means(PartnerMeans sheWants, OwnMeans heHas) {
		return requirement(woman(Map.of("partnerMeans", sheWants)), man(Map.of("ownMeans", heHas)), "MEANS");
	}

	/** Оценка одного требования {@code me} к {@code other}. */
	private static double requirement(MatchRules.Side me, MatchRules.Side other, String name) {
		return MatchRules.items(me, other, List.of())
			.stream()
			.filter(item -> name.equals(item.topic().item()))
			.findFirst()
			.orElseThrow()
			.score();
	}

	/** Карточка называет тему религии целиком, без номера вопроса: по ней нельзя узнать чужой ответ. */
	@Test
	void religionAppearsOnCardOnlyAsWholeSection() {
		var questions = List.of(scale(6, Section.RELIGION), scale(7, Section.RELIGION));
		var he = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(6, 1, 7, 1));
		var she = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(6, 1, 7, 1));

		var card = MatchRules.score(he, she, questions).card();

		assertThat(card.similar()).contains(new Topic("RELIGION", null, null));
		assertThat(card.similar()).allMatch(topic -> !topic.section().equals("RELIGION") || topic.questionId() == null);
	}

	/**
	 * В теме «религия» несколько вопросов, и оценка темы — среднее по всем. Один совпавший ответ и один
	 * противоположный дают 50: тема попадает в «чем отличаетесь», в каком бы порядке ни шли вопросы.
	 */
	@Test
	void religionTopicIsTheAverageOfItsQuestionsInAnyOrder() {
		var same = scale(6, Section.RELIGION);
		var opposite = scale(7, Section.RELIGION);
		var he = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(6, 1, 7, 1));
		var she = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(6, 1, 7, 5));
		var religion = new Topic("RELIGION", null, null);

		var card = MatchRules.score(he, she, List.of(same, opposite)).card();
		var reordered = MatchRules.score(he, she, List.of(opposite, same)).card();

		assertThat(card.different()).contains(religion);
		assertThat(card.similar()).doesNotContain(religion);
		assertThat(reordered.different()).isEqualTo(card.different());
		assertThat(reordered.similar()).isEqualTo(card.similar());
	}

	/** Два совпавших ответа и один противоположный — среднее 67: тема ни «похожи», ни «отличаетесь». */
	@Test
	void religionTopicIsNotDecidedByItsLastQuestion() {
		var questions = List.of(scale(5, Section.RELIGION), scale(6, Section.RELIGION), scale(7, Section.RELIGION));
		var religion = new Topic("RELIGION", null, null);
		var he = Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(5, 1, 6, 1, 7, 1));

		// противоположный ответ стоит последним
		var lastDiffers = MatchRules.score(he, Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(5, 1, 6, 1, 7, 5)), questions).card();
		// противоположный ответ стоит первым
		var firstDiffers = MatchRules.score(he, Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers(5, 5, 6, 1, 7, 1)), questions).card();

		for (var card : List.of(lastDiffers, firstDiffers)) {
			assertThat(card.similar()).doesNotContain(religion);
			assertThat(card.different()).doesNotContain(religion);
		}
	}

	@Test
	void requirementsCompareValuesRegionAndTiming() {
		var he = Drafts.side(with(Sex.MALE, Map.of("partnerRegions", Set.of(Region.OSH_CITY), "topValues",
				Set.of(LifeValue.CAREER, LifeValue.WEALTH, LifeValue.FAMILY), "readyToMarry", ReadyToMarry.NOW)), Drafts.answers());
		var she = Drafts.side(Drafts.person(Sex.FEMALE), Drafts.answers());

		var items = MatchRules.items(he, she, List.of());

		assertThat(items).extracting(item -> item.topic().item() + "=" + (int) item.score())
			.containsExactly("READY=50", "REGION=0", "LIVING=100", "VALUES=33", "MEANS=100");
	}

	// ───────────── помощники ─────────────

	private static Map<String, Double> sections(double family, double religion, double character, double communication,
			double living, double requirements, double daily) {
		var map = new LinkedHashMap<String, Double>();
		map.put("FAMILY", family);
		map.put("RELIGION", religion);
		map.put("CHARACTER", character);
		map.put("COMMUNICATION", communication);
		map.put("LIVING", living);
		map.put("REQUIREMENTS", requirements);
		map.put("DAILY", daily);
		return map;
	}

	private static Question scale(long id, Section section) {
		return new Question(id, section, Question.Kind.SCALE5, "", "", false, true, null, Set.of(), (int) id, true,
				List.of(), null, false, true);
	}

	private static double family(List<MatchRules.Item> items) {
		return MatchRules.sections(items).get("FAMILY");
	}

	/** Мужчина с ответами: (вопрос, значение, важность) × 2. */
	private static MatchRules.Side side(long q1, int v1, int i1, long q2, int v2, int i2) {
		return Drafts.side(Drafts.person(Sex.MALE), Drafts.answers(q1, new Answer(q1, v1, i1), q2, new Answer(q2, v2, i2)));
	}

	private static Map<String, Object> with(Sex sex, Map<String, Object> changes) {
		var fields = Drafts.person(sex);
		fields.putAll(changes);
		return fields;
	}

	private static MatchRules.Side man(Map<String, Object> changes) {
		return Drafts.side(with(Sex.MALE, changes), Drafts.answers());
	}

	private static MatchRules.Side woman(Map<String, Object> changes) {
		return Drafts.side(with(Sex.FEMALE, changes), Drafts.answers());
	}

}
