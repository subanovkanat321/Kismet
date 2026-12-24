package kg.kismet.questionnaire.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.ConsentWithdrawn;
import kg.kismet.consent.Consents;
import kg.kismet.consent.Purpose;
import kg.kismet.profile.MatchingEdits;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.Profiles.Access;
import kg.kismet.profile.SubmissionRequirement;
import kg.kismet.questionnaire.Answer;
import kg.kismet.questionnaire.AnswersChanged;
import kg.kismet.questionnaire.Question;
import kg.kismet.questionnaire.Section;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;

@Service
class QuestionnaireService implements SubmissionRequirement {

	private final QuestionRepository repository;

	private final Profiles profiles;

	private final Consents consents;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final MatchingEdits edits;

	private final AuditLog audit;

	QuestionnaireService(QuestionRepository repository, Profiles profiles, Consents consents,
			ApplicationEventPublisher events, Clock clock, MatchingEdits edits, AuditLog audit) {
		this.audit = audit;
		this.edits = edits;
		this.repository = repository;
		this.profiles = profiles;
		this.consents = consents;
		this.events = events;
		this.clock = clock;
	}

	/**
	 * Вопрос, каким его видит отвечающий: текст и варианты. Того, как ответ считается в подборе
	 * (нейтральный вариант, «умение», порядок, зависимости), здесь нет — человеку это знать незачем.
	 */
	record Asked(long id, Section section, Question.Kind kind, String textRu, String textKy, boolean asksImportance,
			List<Question.Option> options) {

		static Asked of(Question question) {
			return new Asked(question.id(), question.section(), question.kind(), question.textRu(), question.textKy(),
					question.asksImportance(), question.options());
		}

	}

	/** Вопрос вместе с ответом человека (если уже отвечал). */
	record Item(Asked question, Answer answer) {
	}

	/**
	 * Итог сохранения ответа: странице хватает этого, чтобы не загружать тест заново.
	 *
	 * @param listChanged ответ открыл или скрыл зависимые вопросы — список нужно взять заново
	 * @param edits как в {@link Test}
	 */
	record Saved(int total, int answered, boolean listChanged, MatchingEdits.State edits) {
	}

	/**
	 * Новый вопрос. Одна транзакция на вопрос, его варианты ответа и запись в журнале: если что-то
	 * из этого не сохранится, не останется ничего. Иначе в тесте у всех появился бы вопрос с выбором
	 * без части вариантов.
	 */
	@Transactional
	long create(CurrentUser chief, Question question) {
		long id = repository.insertQuestion(question, OffsetDateTime.now(clock));
		audit.record(chief.id(), "question.created", "question", id);
		return id;
	}

	/**
	 * Снять вопрос с показа. Вопросы основного теста снять нельзя: на ответах на них держатся правила
	 * подбора (отношение к религии, дети, табак — см. MatchRules в модуле matching). Без такого вопроса
	 * новый человек не смог бы на него ответить и молча остался бы без кандидатов. Основной тест
	 * меняется миграцией вместе с правилами, а не кнопкой.
	 */
	@Transactional
	void retire(CurrentUser chief, long questionId) {
		var question = repository.findQuestions(true)
			.stream()
			.filter(active -> active.id() == questionId)
			.findFirst()
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "question.not_found"));
		if (question.core()) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "question.core");
		}
		if (!repository.retire(questionId, OffsetDateTime.now(clock))) {
			// между чтением и записью вопрос успел снять кто-то другой
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "question.not_found");
		}
		audit.record(chief.id(), "question.retired", "question", questionId);
	}

	/**
	 * @param religionConsentNeeded вопросы о религии не показаны, потому что человек не дал на них согласия
	 * @param ownerOnlyHidden часть вопросов не показана родственнику: на них отвечает только сам человек
	 * @param edits у одобренной анкеты, для её владельца: сколько раз ещё можно менять ответы
	 */
	record Test(List<Item> items, int total, int answered, boolean religionConsentNeeded, boolean ownerOnlyHidden,
			MatchingEdits.State edits) {
	}

	Test test(CurrentUser user, long profileId) {
		var access = access(user, profileId);
		var answers = repository.findAnswers(profileId);
		boolean owner = access == Access.OWNER;
		boolean religion = owner && consents.has(user.id(), Purpose.RELIGION);
		var items = visible(repository.findQuestions(true), answers, owner, religion).stream()
			.map(question -> new Item(Asked.of(question), answers.get(question.id())))
			.toList();
		int answered = (int) items.stream().filter(item -> item.answer() != null).count();
		boolean approved = profiles.summary(profileId).filter(summary -> summary.status() == ProfileStatus.APPROVED).isPresent();
		return new Test(items, items.size(), answered, owner && !religion, !owner,
				owner && approved ? edits.state(profileId) : null);
	}

	@Transactional
	Saved answer(CurrentUser user, long profileId, long questionId, int value, Integer importance) {
		var access = access(user, profileId);
		if (!access.canEdit()) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var summary = profiles.summary(profileId).orElseThrow();
		if (summary.status() == ProfileStatus.SUBMITTED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.under_review");
		}
		boolean owner = access == Access.OWNER;
		boolean religion = owner && consents.has(user.id(), Purpose.RELIGION);
		var questions = repository.findQuestions(true);
		var answers = repository.findAnswers(profileId);
		var shown = visible(questions, answers, owner, religion);
		var question = shown.stream()
			.filter(candidate -> candidate.id() == questionId)
			.findFirst()
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "question.not_found"));
		if (value < 1 || value > question.optionCount()) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "answer.invalid");
		}
		if (question.asksImportance() ? importance == null || !List.of(0, 1, 3).contains(importance)
				: importance != null) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "answer.importance_invalid");
		}
		boolean approved = summary.status() == ProfileStatus.APPROVED;
		var given = new Answer(questionId, value, importance);
		if (approved && given.equals(answers.get(questionId))) {
			// Тот же ответ: ничего не меняется, попытка не тратится
			return saved(shown, shown, answers, owner ? edits.state(profileId) : null);
		}
		if (approved) {
			// После одобрения ответы влияют на подбор: число изменений ограничено (см. MatchingEdits)
			edits.register(user.id(), profileId);
		}
		repository.saveAnswer(profileId, question, value, importance, OffsetDateTime.now(clock));
		// Ответ мог скрыть зависимые вопросы (например, 5–7): их прежние ответы больше не нужны
		var hidden = questions.stream()
			.filter(dependent -> dependent.dependsOn() != null && dependent.dependsOn() == questionId)
			.filter(dependent -> !dependent.dependsOnValues().contains(value))
			.map(Question::id)
			.toList();
		repository.deleteAnswers(profileId, hidden);
		if (approved) {
			events.publishEvent(new AnswersChanged(profileId));
		}
		var now = new HashMap<>(answers);
		now.put(questionId, given);
		hidden.forEach(now::remove);
		return saved(shown, visible(questions, now, owner, religion), now,
				owner && approved ? edits.state(profileId) : null);
	}

	private static Saved saved(List<Question> before, List<Question> after, Map<Long, Answer> answers,
			MatchingEdits.State edits) {
		int answered = (int) after.stream().filter(question -> answers.containsKey(question.id())).count();
		return new Saved(after.size(), answered, !ids(before).equals(ids(after)), edits);
	}

	private static List<Long> ids(List<Question> questions) {
		return questions.stream().map(Question::id).toList();
	}

	/** Анкету нельзя отправить на проверку, пока человек не ответил на все свои вопросы. */
	@Override
	public Optional<String> missing(long profileId) {
		var owner = profiles.summary(profileId).map(Profiles.Summary::ownerUserId).orElse(null);
		if (owner == null) {
			return Optional.of("test.incomplete");
		}
		if (!consents.has(owner, Purpose.RELIGION)) {
			return Optional.of("consent.religion_required");
		}
		var answers = repository.findAnswers(profileId);
		boolean complete = visible(repository.findQuestions(true), answers, true, true).stream()
			.allMatch(question -> answers.containsKey(question.id()));
		return complete ? Optional.empty() : Optional.of("test.incomplete");
	}

	/** Анкета удалена — ответы стираются в той же транзакции. */
	@EventListener
	void on(ProfileDeleted event) {
		repository.deleteAllAnswers(event.profileId());
	}

	/** Согласие на вопросы о религии отозвано — ответы на них стираются сразу. */
	@EventListener
	void on(ConsentWithdrawn event) {
		if (event.purpose() == Purpose.RELIGION) {
			profiles.ofOwner(event.userId())
				.ifPresent(profile -> repository.deleteSectionAnswers(profile.id(), Section.RELIGION));
		}
	}

	/**
	 * Какие вопросы видит человек. Чистая функция от вопросов и уже данных ответов:
	 * зависимый вопрос показывается, только если на «родительский» дан нужный ответ.
	 */
	static List<Question> visible(List<Question> questions, Map<Long, Answer> answers, boolean owner,
			boolean religionConsent) {
		return questions.stream()
			.filter(question -> owner || !question.section().ownerOnly())
			.filter(question -> question.section() != Section.RELIGION || religionConsent)
			.filter(question -> {
				if (question.dependsOn() == null) {
					return true;
				}
				var parent = answers.get(question.dependsOn());
				return parent != null && question.dependsOnValues().contains(parent.value());
			})
			.toList();
	}

	private Access access(CurrentUser user, long profileId) {
		return profiles.access(user, profileId)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"));
	}

}
