package kg.kismet.profile.internal;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import kg.kismet.profile.ProfileDraft;

/**
 * Правила полей анкеты. Чистые функции без базы: легко проверять тестами.
 * {@link #invalid} — что неверно в черновике (проверяется при каждом сохранении);
 * {@link #missing} — чего не хватает, чтобы отправить анкету на проверку.
 */
final class ProfileRules {

	private ProfileRules() {
	}

	static List<Map<String, String>> invalid(ProfileDraft d, LocalDate today) {
		var errors = new ArrayList<Map<String, String>>();
		tooLong(errors, "name", d.name(), 60);
		tooLong(errors, "district", d.district(), 80);
		tooLong(errors, "school", d.school(), 120);
		tooLong(errors, "occupation", d.occupation(), 80);
		tooLong(errors, "about", d.about(), 1000);
		tooLong(errors, "healthNote", d.healthNote(), 500);
		if (d.birthDate() != null) {
			int age = Period.between(d.birthDate(), today).getYears();
			if (age < 18) {
				errors.add(error("birthDate", "too_young"));
			}
			else if (age > 80) {
				errors.add(error("birthDate", "out_of_range"));
			}
		}
		range(errors, "heightCm", d.heightCm(), 120, 230);
		range(errors, "weightKg", d.weightKg(), 30, 250);
		range(errors, "partnerAgeFrom", d.partnerAgeFrom(), 18, 80);
		range(errors, "partnerAgeTo", d.partnerAgeTo(), 18, 80);
		if (d.partnerAgeFrom() != null && d.partnerAgeTo() != null && d.partnerAgeFrom() > d.partnerAgeTo()) {
			errors.add(error("partnerAgeTo", "less_than_from"));
		}
		if (d.topValues() != null && d.topValues().size() > 3) {
			errors.add(error("topValues", "too_many"));
		}
		return errors;
	}

	static List<Map<String, String>> missing(ProfileDraft d) {
		var errors = new ArrayList<Map<String, String>>();
		required(errors, "name", d.name());
		required(errors, "sex", d.sex());
		required(errors, "birthDate", d.birthDate());
		required(errors, "heightCm", d.heightCm());
		required(errors, "weightKg", d.weightKg());
		required(errors, "region", d.region());
		required(errors, "district", d.district());
		required(errors, "birthRegion", d.birthRegion());
		required(errors, "education", d.education());
		required(errors, "workField", d.workField());
		required(errors, "occupation", d.occupation());
		required(errors, "languages", d.languages());
		required(errors, "preferredLanguage", d.preferredLanguage());
		required(errors, "maritalStatus", d.maritalStatus());
		required(errors, "children", d.children());
		required(errors, "readyToMarry", d.readyToMarry());
		required(errors, "futureLiving", d.futureLiving());
		if (d.topValues() == null || d.topValues().size() != 3) {
			errors.add(error("topValues", "exactly_three"));
		}
		required(errors, "ownMeans", d.ownMeans());
		required(errors, "partnerMeans", d.partnerMeans());
		required(errors, "partnerAgeFrom", d.partnerAgeFrom());
		required(errors, "partnerAgeTo", d.partnerAgeTo());
		required(errors, "partnerMarital", d.partnerMarital());
		required(errors, "partnerWithChildren", d.partnerWithChildren());
		required(errors, "partnerReligionLevels", d.partnerReligionLevels());
		required(errors, "about", d.about());
		// Необязательные: school, partnerRegions (пусто — любой регион), healthNote
		return errors;
	}

	private static void required(List<Map<String, String>> errors, String field, Object value) {
		boolean empty = value == null || (value instanceof String text && text.isBlank())
				|| (value instanceof Collection<?> items && items.isEmpty());
		if (empty) {
			errors.add(error(field, "required"));
		}
	}

	private static void tooLong(List<Map<String, String>> errors, String field, String value, int max) {
		if (value != null && value.length() > max) {
			errors.add(error(field, "too_long"));
		}
	}

	private static void range(List<Map<String, String>> errors, String field, Integer value, int min, int max) {
		if (value != null && (value < min || value > max)) {
			errors.add(error(field, "out_of_range"));
		}
	}

	private static Map<String, String> error(String field, String code) {
		return Map.of("field", field, "code", code);
	}

}
