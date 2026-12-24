package kg.kismet.profile;

import java.time.LocalDate;
import java.util.Set;

import kg.kismet.shared.Sex;

/**
 * Поля анкеты, на которые смотрит подбор, — и только они.
 * <p>
 * Правила подбора получают эту запись, а не всю анкету: поле, которого здесь нет, правило прочитать
 * не может. Поэтому вопрос «изменилось ли то, от чего зависит подбор» решается сравнением двух
 * записей, и список полей существует один раз. Раньше он был записан трижды (в правилах, в проверке
 * полноты и в проверке «это изменение тратит день изменений»), и новое правило могло начать читать
 * поле, о котором проверка изменений не знает, — такое поле можно было бы менять без ограничений
 * и по скачкам процента вычислять чужие ответы.
 */
public record MatchingInputs(Sex sex, LocalDate birthDate, Region region, Set<Language> languages,
		MaritalStatus maritalStatus, Children children, ReadyToMarry readyToMarry, FutureLiving futureLiving,
		Set<LifeValue> topValues, OwnMeans ownMeans, PartnerMeans partnerMeans, Integer partnerAgeFrom,
		Integer partnerAgeTo, Set<MaritalStatus> partnerMarital, Boolean partnerWithChildren,
		Set<ReligionLevel> partnerReligionLevels, Set<Region> partnerRegions) {

	public MatchingInputs {
		// «Любой регион» хранится и пустым списком, и отсутствием списка — это одно и то же
		partnerRegions = partnerRegions == null ? Set.of() : partnerRegions;
	}

	static MatchingInputs of(ProfileDraft draft) {
		return new MatchingInputs(draft.sex(), draft.birthDate(), draft.region(), draft.languages(),
				draft.maritalStatus(), draft.children(), draft.readyToMarry(), draft.futureLiving(), draft.topValues(),
				draft.ownMeans(), draft.partnerMeans(), draft.partnerAgeFrom(), draft.partnerAgeTo(),
				draft.partnerMarital(), draft.partnerWithChildren(), draft.partnerReligionLevels(),
				draft.partnerRegions());
	}

	/**
	 * Заполнено всё, без чего пару не посчитать. У одобренной анкеты это так всегда; проверка нужна на
	 * случай данных, стёртых по отзыву согласия (например, требований к религиозности супруга).
	 */
	public boolean complete() {
		return sex != null && birthDate != null && partnerAgeFrom != null && partnerAgeTo != null
				&& partnerMarital != null && partnerWithChildren != null && partnerReligionLevels != null
				&& languages != null && topValues != null && readyToMarry != null && futureLiving != null
				&& maritalStatus != null && children != null && ownMeans != null && partnerMeans != null;
	}

}
