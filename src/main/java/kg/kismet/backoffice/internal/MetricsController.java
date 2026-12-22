package kg.kismet.backoffice.internal;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.moderation.Moderation;
import kg.kismet.pairing.Pairs;
import kg.kismet.profile.Profiles;

/**
 * Показатели из ТЗ (раздел 9): сколько анкет дошло до конца, сколько парней и девушек,
 * сколько пар дошло до знакомства и встречи, что просрочено, сколько жалоб.
 * Только числа — ни одной анкеты.
 */
@RestController
class MetricsController {

	private final Profiles profiles;

	private final Pairs pairs;

	private final Moderation moderation;

	MetricsController(Profiles profiles, Pairs pairs, Moderation moderation) {
		this.profiles = profiles;
		this.pairs = pairs;
		this.moderation = moderation;
	}

	@GetMapping("/api/admin/v1/metrics")
	Map<String, Integer> metrics() {
		var all = new LinkedHashMap<String, Integer>();
		all.putAll(profiles.stats());
		all.putAll(pairs.stats());
		all.putAll(moderation.stats());
		return all;
	}

}
