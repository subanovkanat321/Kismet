package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import kg.kismet.profile.LifeValue;
import kg.kismet.profile.ProfileDraft;

class ProfileRulesTests {

	private static final LocalDate TODAY = LocalDate.of(2027, 1, 10);

	@Test
	void emptyDraftIsValidButNotReadyToSubmit() {
		assertThat(ProfileRules.invalid(ProfileDraft.empty(), TODAY)).isEmpty();
		assertThat(ProfileRules.missing(ProfileDraft.empty())).hasSize(26)
			.contains(Map.of("field", "name", "code", "required"), Map.of("field", "topValues", "code", "exactly_three"))
			// необязательные поля в списке не появляются
			.noneMatch(error -> Set.of("school", "partnerRegions", "healthNote").contains(error.get("field")));
	}

	@Test
	void under18IsRejectedExactlyOnBirthday() {
		assertThat(ProfileRules.invalid(born(LocalDate.of(2009, 1, 11)), TODAY))
			.containsExactly(Map.of("field", "birthDate", "code", "too_young"));
		assertThat(ProfileRules.invalid(born(LocalDate.of(2009, 1, 10)), TODAY)).isEmpty();
	}

	@Test
	void rangesAndAgeOrder() {
		var draft = new ProfileDraft(null, null, null, 90, 20, null, null, null, null, null, null, null, null, null, null,
				null, null, null, Set.of(LifeValue.FAMILY, LifeValue.CAREER, LifeValue.HEALTH, LifeValue.WEALTH), null, null, 40, 30,
				null, null, null, null, "я".repeat(1001), null);

		assertThat(ProfileRules.invalid(draft, TODAY)).extracting(error -> error.get("field") + ":" + error.get("code"))
			.containsExactlyInAnyOrder("heightCm:out_of_range", "weightKg:out_of_range", "partnerAgeTo:less_than_from",
					"topValues:too_many", "about:too_long");
	}

	private static ProfileDraft born(LocalDate date) {
		return new ProfileDraft(null, null, date, null, null, null, null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null, null, null, null, null, null, null, null, null);
	}

}
