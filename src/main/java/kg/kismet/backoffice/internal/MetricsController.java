package kg.kismet.backoffice.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.matching.Matching;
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

	private final Matching matching;

	private final Clock clock;

	MetricsController(Profiles profiles, Pairs pairs, Moderation moderation, Matching matching, Clock clock) {
		this.profiles = profiles;
		this.pairs = pairs;
		this.moderation = moderation;
		this.matching = matching;
		this.clock = clock;
	}

	@GetMapping("/api/admin/v1/metrics")
	Map<String, Integer> metrics() {
		// «Сейчас» берём один раз и по часам приложения: все три числа «просрочено» считаются на один момент
		var now = OffsetDateTime.now(clock);
		var all = new LinkedHashMap<String, Integer>();
		all.putAll(profiles.stats(now));
		all.putAll(pairs.stats(now));
		all.putAll(moderation.stats(now));
		// Сколько одобренных анкет каждого пола нужно, чтобы подбор открылся: панель рисует шкалу «4 из 30»
		all.put("gateNeeded", matching.gate().needed());
		return all;
	}

}
