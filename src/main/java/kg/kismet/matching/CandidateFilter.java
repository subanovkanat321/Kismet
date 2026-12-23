package kg.kismet.matching;

import java.util.Set;

/**
 * Кого этой анкете больше не предлагать: уже ответил «интересно» или «не подходит»,
 * есть пара, один заблокировал другого. Правило знает модуль pairing — он и реализует интерфейс.
 */
public interface CandidateFilter {

	Set<Long> excludedFor(long profileId);

	/**
	 * Обратное к {@link #excludedFor}: чьим владельцам эту анкету больше не предлагать. Нужно при
	 * пересчёте: строку «для анкеты А — кандидат Б» незачем хранить, если А уже ответил Б.
	 */
	default Set<Long> hiddenFrom(long profileId) {
		return Set.of();
	}

	/** Анкете сейчас никого не предлагают (например, действует ограничение от менеджера). */
	default boolean suspended(long profileId) {
		return false;
	}

	/**
	 * Кого показать в первую очередь: тех, кто уже ответил этой анкете «интересно».
	 * Человеку об этом не говорят — кандидат просто оказывается среди пяти.
	 */
	default Set<Long> prioritizedFor(long profileId) {
		return Set.of();
	}

}
