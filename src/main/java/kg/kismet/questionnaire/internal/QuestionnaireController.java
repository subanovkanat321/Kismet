package kg.kismet.questionnaire.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.audit.AuditLog;
import kg.kismet.questionnaire.Question;
import kg.kismet.questionnaire.Section;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;

@RestController
class QuestionnaireController {

	private final QuestionnaireService service;

	private final QuestionRepository repository;

	private final AuditLog audit;

	private final Clock clock;

	private final kg.kismet.profile.Profiles profiles;

	QuestionnaireController(QuestionnaireService service, QuestionRepository repository, AuditLog audit, Clock clock,
			kg.kismet.profile.Profiles profiles) {
		this.profiles = profiles;
		this.service = service;
		this.repository = repository;
		this.audit = audit;
		this.clock = clock;
	}

	record AnswerRequest(@NotNull Integer value, Integer importance) {
	}

	record NewOption(@NotBlank String textRu, @NotBlank String textKy) {
	}

	record NewQuestion(@NotNull Section section, @NotNull Question.Kind kind, @NotBlank String textRu,
			@NotBlank String textKy, boolean asksImportance, boolean ordinal, List<@Valid NewOption> options) {
	}

	record AdminQuestion(Question question, int answers) {
	}

	record Created(long id) {
	}

	@GetMapping("/api/v1/profiles/{profileId}/questions")
	QuestionnaireService.Test test(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId) {
		return service.test(user, profileId);
	}

	/** Ответ сохраняется сразу, по одному: человек может закрыть страницу и продолжить позже. */
	@PutMapping("/api/v1/profiles/{profileId}/answers/{questionId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void answer(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId, @PathVariable long questionId,
			@Valid @RequestBody AnswerRequest body) {
		service.answer(user, profileId, questionId, body.value(), body.importance());
	}

	/**
	 * Подсказка менеджеру при проверке анкеты: тест пройден слишком быстро или на все вопросы
	 * со шкалой дан один и тот же ответ. Сами ответы менеджеру не показываются.
	 */
	record TestCheck(boolean tooFast, boolean sameAnswers, long seconds) {
	}

	@GetMapping("/api/admin/v1/profiles/{profileId}/test-check")
	TestCheck check(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId) {
		profiles.forManager(manager, profileId)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"));
		var answers = repository.findAnswers(profileId);
		var scale = repository.findQuestions(true)
			.stream()
			.filter(question -> question.kind() == Question.Kind.SCALE5 && answers.containsKey(question.id()))
			.map(question -> answers.get(question.id()).value())
			.toList();
		long seconds = repository.secondsSpent(profileId);
		// Тест из 30+ вопросов быстрее чем за 90 секунд внимательно не пройти
		return new TestCheck(!answers.isEmpty() && seconds < 90, scale.size() >= 10 && scale.stream().distinct().count() == 1, seconds);
	}

	/** Все вопросы, включая снятые с показа, и сколько людей ответило на каждый. */
	@GetMapping("/api/admin/v1/questions")
	List<AdminQuestion> all() {
		Map<Long, Integer> counts = repository.answerCounts();
		return repository.findQuestions(false)
			.stream()
			.map(question -> new AdminQuestion(question, counts.getOrDefault(question.id(), 0)))
			.toList();
	}

	/** Новый вопрос — только главный менеджер: вопрос меняет подбор для всех. */
	@PostMapping("/api/admin/v1/questions")
	@ResponseStatus(HttpStatus.CREATED)
	@PreAuthorize("hasRole('CHIEF_MANAGER')")
	Created create(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody NewQuestion body) {
		var options = body.options() == null ? List.<NewOption>of() : body.options();
		if (body.kind() == Question.Kind.CHOICE ? options.size() < 2 || options.size() > 6 : !options.isEmpty()) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "question.options_invalid");
		}
		var numbered = new java.util.ArrayList<Question.Option>();
		for (int i = 0; i < options.size(); i++) {
			numbered.add(new Question.Option(i + 1, options.get(i).textRu(), options.get(i).textKy()));
		}
		long id = repository.insertQuestion(new Question(0, body.section(), body.kind(), body.textRu(), body.textKy(),
				body.asksImportance(), body.ordinal(), null, java.util.Set.of(), 0, true, numbered, null, false, false),
				OffsetDateTime.now(clock));
		audit.record(user.id(), "question.created", "question", id);
		return new Created(id);
	}

	/** Вопрос не удаляется, а снимается с показа: прежние ответы и история остаются. */
	@PostMapping("/api/admin/v1/questions/{id}/retire")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@PreAuthorize("hasRole('CHIEF_MANAGER')")
	void retire(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		if (!repository.retire(id, OffsetDateTime.now(clock))) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "question.not_found");
		}
		audit.record(user.id(), "question.retired", "question", id);
	}

}
