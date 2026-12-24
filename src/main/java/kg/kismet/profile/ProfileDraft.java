package kg.kismet.profile;

import java.time.LocalDate;
import java.util.Set;

import kg.kismet.shared.Sex;

/**
 * Поля анкеты (29 по ТЗ; фото — отдельно, в модуле media) и язык общения, которого в ТЗ не было.
 * Любое поле может быть пустым: анкета сохраняется по ходу заполнения, полнота проверяется только
 * при отправке на проверку.
 */
public record ProfileDraft(String name, Sex sex, LocalDate birthDate, Integer heightCm, Integer weightKg,
		Region region, String district, Region birthRegion, Education education, String school, WorkField workField,
		String occupation, Set<Language> languages, PreferredLanguage preferredLanguage, MaritalStatus maritalStatus,
		Children children,
		ReadyToMarry readyToMarry, FutureLiving futureLiving, Set<LifeValue> topValues, OwnMeans ownMeans,
		PartnerMeans partnerMeans, Integer partnerAgeFrom, Integer partnerAgeTo, Set<MaritalStatus> partnerMarital,
		Boolean partnerWithChildren, Set<ReligionLevel> partnerReligionLevels, Set<Region> partnerRegions, String about,
		String healthNote) {

	/** То из анкеты, на что смотрит подбор. */
	public MatchingInputs matchingInputs() {
		return MatchingInputs.of(this);
	}

	public static ProfileDraft empty() {
		return new ProfileDraft(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null, null, null, null, null, null, null, null, null);
	}

}
