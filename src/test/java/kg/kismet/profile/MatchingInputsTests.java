package kg.kismet.profile;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import kg.kismet.shared.Sex;

/**
 * Запись «на что смотрит подбор» собирается из анкеты поле в поле. Тест меняет каждое поле анкеты
 * по очереди: поле из списка обязано изменить запись, остальные — нет. Ошибка при переносе
 * (например, «возраст до» взят из «возраст от») или новое поле анкеты, о котором забыли решить,
 * влияет ли оно на подбор, здесь обнаружится.
 */
class MatchingInputsTests {

	/** Поля анкеты, которые подбору не нужны. Новое поле анкеты нужно вписать либо сюда, либо в MatchingInputs. */
	private static final Set<String> NOT_FOR_MATCHING = Set.of("name", "heightCm", "weightKg", "district", "birthRegion",
			"education", "school", "workField", "occupation", "preferredLanguage", "about", "healthNote");

	private static final ProfileDraft FILLED = new ProfileDraft("Имя", Sex.MALE, LocalDate.of(1998, 5, 20), 172, 68,
			Region.BISHKEK, "район", Region.NARYN, Education.HIGHER, "школа", WorkField.IT, "работа",
			EnumSet.of(Language.KYRGYZ), PreferredLanguage.KYRGYZ, MaritalStatus.NEVER_MARRIED, Children.NONE,
			ReadyToMarry.IN_6_MONTHS,
			FutureLiving.CITY, EnumSet.of(LifeValue.FAMILY), OwnMeans.INCOME_NO_HOME, PartnerMeans.NOT_IMPORTANT, 20, 35,
			EnumSet.of(MaritalStatus.NEVER_MARRIED), false, EnumSet.of(ReligionLevel.PARTLY_PRACTISING),
			EnumSet.of(Region.BISHKEK), "о себе", "здоровье");

	/** Та же анкета, но каждое поле другое. */
	private static final ProfileDraft OTHER = new ProfileDraft("Другое", Sex.FEMALE, LocalDate.of(1990, 1, 1), 160, 55,
			Region.OSH_CITY, "другой", Region.BISHKEK, Education.SECONDARY, "другая", WorkField.EDUCATION, "другая",
			EnumSet.of(Language.RUSSIAN), PreferredLanguage.RUSSIAN, MaritalStatus.DIVORCED, Children.WITH_ME,
			ReadyToMarry.NOW,
			FutureLiving.VILLAGE, EnumSet.of(LifeValue.CAREER), OwnMeans.HOME_AND_INCOME, PartnerMeans.STABLE_INCOME, 25, 40,
			EnumSet.of(MaritalStatus.DIVORCED), true, EnumSet.of(ReligionLevel.FULLY_PRACTISING), EnumSet.of(Region.NARYN),
			"иначе", "иное");

	@Test
	void eachProfileFieldEitherChangesMatchingInputsOrIsListedAsIrrelevant() throws Exception {
		var inputNames = Arrays.stream(MatchingInputs.class.getRecordComponents()).map(RecordComponent::getName).toList();
		var fields = ProfileDraft.class.getRecordComponents();
		for (int i = 0; i < fields.length; i++) {
			var name = fields[i].getName();
			assertThat(fields[i].getAccessor().invoke(OTHER)).as("в тесте поле %s должно отличаться", name)
				.isNotEqualTo(fields[i].getAccessor().invoke(FILLED));
			boolean changes = !withOneFieldFrom(OTHER, i).matchingInputs().equals(FILLED.matchingInputs());

			assertThat(inputNames.contains(name) != NOT_FOR_MATCHING.contains(name))
				.as("поле анкеты %s должно быть либо в MatchingInputs, либо в списке ненужных подбору", name)
				.isTrue();
			assertThat(changes).as("изменение поля %s меняет то, на что смотрит подбор", name).isEqualTo(inputNames.contains(name));
		}
		assertThat(inputNames).as("в MatchingInputs нет полей, которых нет в анкете")
			.isSubsetOf(Arrays.stream(fields).map(RecordComponent::getName).toList());
	}

	/** «Любой регион» приходит и пустым списком, и отсутствием списка: для подбора это одно и то же. */
	@Test
	void noPartnerRegionsAndEmptyListAreTheSame() throws Exception {
		int regions = Arrays.stream(ProfileDraft.class.getRecordComponents()).map(RecordComponent::getName).toList().indexOf("partnerRegions");
		var none = with(FILLED, regions, null);
		var empty = with(FILLED, regions, Set.of());

		assertThat(none.matchingInputs()).isEqualTo(empty.matchingInputs());
		assertThat(none.matchingInputs().partnerRegions()).isEmpty();
		assertThat(none.matchingInputs()).isNotEqualTo(FILLED.matchingInputs());
	}

	/** Без любого из нужных полей пару не посчитать; без необязательных (регион супруга) — можно. */
	@Test
	void inputsAreCompleteOnlyWithEverythingMatchingNeeds() throws Exception {
		assertThat(FILLED.matchingInputs().complete()).isTrue();
		assertThat(ProfileDraft.empty().matchingInputs().complete()).isFalse();
		var fields = ProfileDraft.class.getRecordComponents();
		for (int i = 0; i < fields.length; i++) {
			var name = fields[i].getName();
			boolean optional = NOT_FOR_MATCHING.contains(name) || name.equals("partnerRegions") || name.equals("region");
			assertThat(with(FILLED, i, null).matchingInputs().complete()).as("анкета без поля %s годится для подбора", name)
				.isEqualTo(optional);
		}
	}

	private static ProfileDraft withOneFieldFrom(ProfileDraft other, int index) throws Exception {
		return with(FILLED, index, ProfileDraft.class.getRecordComponents()[index].getAccessor().invoke(other));
	}

	private static ProfileDraft with(ProfileDraft draft, int index, Object value) throws Exception {
		var fields = ProfileDraft.class.getRecordComponents();
		var values = new Object[fields.length];
		var types = new Class<?>[fields.length];
		for (int i = 0; i < fields.length; i++) {
			values[i] = i == index ? value : fields[i].getAccessor().invoke(draft);
			types[i] = fields[i].getType();
		}
		return ProfileDraft.class.getDeclaredConstructor(types).newInstance(values);
	}

}
