package kg.kismet.matching;

import java.util.Set;

/**
 * Кого этой анкете больше не предлагать: уже ответил «интересно» или «не подходит»,
 * есть пара, один заблокировал другого. Правило знает модуль pairing — он и реализует интерфейс.
 */
public interface CandidateFilter {

	Set<Long> excludedFor(long profileId);

}
