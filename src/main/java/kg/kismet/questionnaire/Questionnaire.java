package kg.kismet.questionnaire;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import kg.kismet.questionnaire.internal.QuestionRepository;

/** Вопросы и ответы для других модулей (подбор). */
@Service
public class Questionnaire {

	private final QuestionRepository repository;

	Questionnaire(QuestionRepository repository) {
		this.repository = repository;
	}

	public List<Question> activeQuestions() {
		return repository.findQuestions(true);
	}

	/** Ответы анкеты по номеру вопроса; ответы о религии расшифрованы. */
	public Map<Long, Answer> answers(long profileId) {
		return repository.findAnswers(profileId);
	}

	/**
	 * Сколько анкет ответили на каждый из этих вопросов: новый вопрос входит в процент после 30 ответов.
	 * Вопросы называет вызывающий, потому что считать ответы по всей таблице дорого, а нужно это число
	 * только для вопросов, добавленных после запуска.
	 */
	public Map<Long, Integer> answerCounts(Collection<Long> questionIds) {
		return questionIds.isEmpty() ? Map.of() : repository.answerCounts(questionIds);
	}

}
