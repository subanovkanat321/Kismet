package kg.kismet.matching;

import java.util.Collection;
import java.util.Set;

/**
 * Кого этой анкете больше не предлагать: уже ответил «интересно» или «не подходит»,
 * есть пара, один заблокировал другого. Правила знают модули pairing и moderation — они и
 * реализуют интерфейс.
 */
public interface CandidateFilter {

	Set<Long> excludedFor(long profileId);

	/**
	 * Кого из названных анкет сейчас не предлагают никому (например, у владельца действует мера).
	 * Спрашивают про конкретные анкеты — полсотни кандидатов одного человека, — а не про всех таких
	 * людей на сайте: их список с годами только растёт.
	 */
	default Set<Long> withheldAmong(Collection<Long> profileIds) {
		return Set.of();
	}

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
