package kg.kismet.matching;

import java.util.List;

/**
 * Карточка совпадения: процент, три сходства, три различия, темы для первого разговора.
 * Карточка называет темы, а не ответы: чужой ответ из неё узнать нельзя.
 *
 * @param redFlags темы, где мнения противоположны: «обсудите заранее»
 */
public record MatchCard(int percent, List<Topic> similar, List<Topic> different, List<Topic> talkAbout,
		List<Topic> redFlags) {

	/**
	 * Тема: вопрос теста ({@code questionId}), пункт анкеты ({@code item}: READY, REGION, LIVING, VALUES,
	 * MEANS) или целый раздел (у религии — только раздел, без номера вопроса).
	 */
	public record Topic(String section, Long questionId, String item) {
	}

}
