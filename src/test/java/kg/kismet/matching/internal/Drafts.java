package kg.kismet.matching.internal;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import kg.kismet.matching.internal.MatchRules.Side;
import kg.kismet.profile.Children;
import kg.kismet.profile.Education;
import kg.kismet.profile.FutureLiving;
import kg.kismet.profile.Language;
import kg.kismet.profile.LifeValue;
import kg.kismet.profile.MaritalStatus;
import kg.kismet.profile.OwnMeans;
import kg.kismet.profile.PartnerMeans;
import kg.kismet.profile.ProfileDraft;
import kg.kismet.profile.ReadyToMarry;
import kg.kismet.profile.Region;
import kg.kismet.profile.ReligionLevel;
import kg.kismet.profile.WorkField;
import kg.kismet.questionnaire.Answer;
import kg.kismet.shared.Sex;

/** Для тестов правил: «обычный» человек, у которого меняют одно-два поля. */
final class Drafts {

	private Drafts() {
	}

	/** Поля анкеты по именам; {@link #side} собирает из них анкету. */
	static Map<String, Object> person(Sex sex) {
		var fields = new HashMap<String, Object>();
		fields.put("sex", sex);
		fields.put("languages", Set.of(Language.KYRGYZ, Language.RUSSIAN));
		fields.put("maritalStatus", MaritalStatus.NEVER_MARRIED);
		fields.put("children", Children.NONE);
		fields.put("readyToMarry", ReadyToMarry.IN_6_MONTHS);
		fields.put("futureLiving", FutureLiving.CITY);
		fields.put("topValues", Set.of(LifeValue.FAMILY, LifeValue.RELIGION, LifeValue.EDUCATION));
		fields.put("ownMeans", OwnMeans.INCOME_NO_HOME);
		fields.put("partnerMeans", PartnerMeans.NOT_IMPORTANT);
		fields.put("partnerAgeFrom", 20);
		fields.put("partnerAgeTo", 35);
		fields.put("partnerMarital", Set.of(MaritalStatus.NEVER_MARRIED));
		fields.put("partnerWithChildren", false);
		fields.put("partnerReligionLevels", Set.of(ReligionLevel.PARTLY_PRACTISING, ReligionLevel.FULLY_PRACTISING));
		fields.put("partnerRegions", Set.of());
		fields.put("region", Region.BISHKEK);
		fields.put("age", 27);
		return fields;
	}

	@SuppressWarnings("unchecked")
	static Side side(Map<String, Object> f, Map<Long, Answer> answers) {
		var draft = new ProfileDraft("Имя", (Sex) f.get("sex"), LocalDate.of(1999, 1, 1), 170, 65, (Region) f.get("region"),
				"район", Region.NARYN, Education.HIGHER, null, WorkField.IT, "работа", (Set<Language>) f.get("languages"),
				kg.kismet.profile.PreferredLanguage.KYRGYZ,
				(MaritalStatus) f.get("maritalStatus"), (Children) f.get("children"), (ReadyToMarry) f.get("readyToMarry"),
				(FutureLiving) f.get("futureLiving"), (Set<LifeValue>) f.get("topValues"), (OwnMeans) f.get("ownMeans"),
				(PartnerMeans) f.get("partnerMeans"), (Integer) f.get("partnerAgeFrom"), (Integer) f.get("partnerAgeTo"),
				(Set<MaritalStatus>) f.get("partnerMarital"), (Boolean) f.get("partnerWithChildren"),
				(Set<ReligionLevel>) f.get("partnerReligionLevels"), (Set<Region>) f.get("partnerRegions"), "о себе", null);
		return new Side(draft.matchingInputs(), (Integer) f.get("age"), answers);
	}

	/** Ответы: номер вопроса → значение; важность не указана. */
	static Map<Long, Answer> answers(Object... pairs) {
		var answers = new HashMap<Long, Answer>();
		// по умолчанию: «верю, соблюдаю часть» и «не курю, но не против»
		answers.put(1L, new Answer(1, 3, null));
		answers.put(34L, new Answer(34, 2, null));
		for (int i = 0; i < pairs.length; i += 2) {
			long id = ((Number) pairs[i]).longValue();
			answers.put(id, pairs[i + 1] instanceof Answer answer ? answer : new Answer(id, (Integer) pairs[i + 1], null));
		}
		return answers;
	}

}
