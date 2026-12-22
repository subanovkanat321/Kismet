package kg.kismet.questionnaire;

import java.util.List;
import java.util.Set;

/**
 * Вопрос теста.
 *
 * @param optionCount сколько вариантов ответа (значения от 1 до optionCount); у шкалы — 5
 * @param dependsOn вопрос показывается, только если на вопрос {@code dependsOn} дан ответ из {@code dependsOnValues}
 */
public record Question(long id, Section section, Kind kind, String textRu, String textKy, boolean asksImportance,
		boolean ordinal, Long dependsOn, Set<Integer> dependsOnValues, int position, boolean active,
		List<Option> options) {

	public enum Kind {

		SCALE5, CHOICE

	}

	public record Option(int value, String textRu, String textKy) {
	}

	public int optionCount() {
		return kind == Kind.SCALE5 ? 5 : options.size();
	}

}
