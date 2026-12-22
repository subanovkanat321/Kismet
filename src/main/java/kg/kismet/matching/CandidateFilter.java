package kg.kismet.matching;

import java.util.Set;

/**
 * Кого этой анкете больше не предлагать: уже ответил «интересно» или «не подходит»,
 * есть пара, один заблокировал другого. Правило знает модуль pairing — он и реализует интерфейс.
 */
public interface CandidateFilter {

	Set<Long> excludedFor(long profileId);

	/**
	 * Кого показать в первую очередь: тех, кто уже ответил этой анкете «интересно».
	 * Человеку об этом не говорят — кандидат просто оказывается среди пяти.
	 */
	/** Анкете сейчас никого не предлагают (например, действует ограничение от менеджера). */
	default boolean suspended(long profileId) {
		return false;
	}

	default Set<Long> prioritizedFor(long profileId) {
		return Set.of();
	}

}
