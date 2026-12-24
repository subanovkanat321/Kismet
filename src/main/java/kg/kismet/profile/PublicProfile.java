package kg.kismet.profile;

import java.util.Set;

import kg.kismet.shared.Sex;

/**
 * Что о человеке видят другие участники. Два разных типа на две стадии — чтобы имя или район
 * нельзя было отдать кандидату по ошибке: в типе {@link Candidate} этих полей просто нет.
 */
public final class PublicProfile {

	private PublicProfile() {
	}

	/** Кандидат: без имени, веса, фото; место и работа — в общих чертах. */
	public record Candidate(long number, Sex sex, int age, Integer heightCm, Region region, Region birthRegion,
			Education education, WorkField workField, MaritalStatus maritalStatus, Children children,
			Set<Language> languages, PreferredLanguage preferredLanguage, ReadyToMarry readyToMarry,
			FutureLiving futureLiving, Set<LifeValue> topValues) {
	}

	/** После взаимного интереса: добавляются имя, вес, точное место и работа, рассказ о себе. */
	public record Paired(Candidate general, String name, Integer weightKg, String district, String school,
			String occupation, String about) {
	}

}
