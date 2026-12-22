package kg.kismet.questionnaire;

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

	/** Сколько анкет ответили на каждый вопрос: новый вопрос входит в процент после 30 ответов. */
	public Map<Long, Integer> answerCounts() {
		return repository.answerCounts();
	}

}
