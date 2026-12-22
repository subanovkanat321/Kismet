package kg.kismet;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import kg.kismet.shared.ApiProblem;

/**
 * Ошибки всех контроллеров — в одном формате: Problem Details с полем {@code code}
 * ({@link ApiProblem}). Базовый класс Spring уже превращает в Problem Details свои исключения
 * (404 на неизвестный путь, 400 на кривой JSON); здесь к ним добавляется код.
 */
@RestControllerAdvice
class ApiErrors extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

	/**
	 * Проверка полей ({@code @Valid}) нашла ошибки: 422 и список полей. Не 400: запрос разобран,
	 * просто данные не подходят. Код ошибки поля — имя правила ({@code NotBlank}, {@code Size}).
	 * Само отклонённое значение в ответ и в лог не попадает: это может быть телефон.
	 */
	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		var problem = ApiProblem.of(HttpStatus.UNPROCESSABLE_CONTENT, "validation.failed");
		problem.setProperty(ApiProblem.ERRORS, ex.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(error -> Map.of("field", error.getField(), "code", String.valueOf(error.getCode())))
			.toList());
		return ResponseEntity.unprocessableContent().body(problem);
	}

	/** Ошибкам самого Spring (404, 400, 405…) дописываем код вида {@code http.404} и убираем адрес запроса. */
	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		var response = super.handleExceptionInternal(ex, body, headers, status, request);
		if (response != null && response.getBody() instanceof ProblemDetail problem) {
			return new ResponseEntity<>(ApiProblem.of(problem, "http." + status.value()), response.getHeaders(),
					response.getStatusCode());
		}
		return response;
	}

	/**
	 * Всё непредвиденное: 500 без подробностей наружу. В лог — только класс ошибки и место в коде,
	 * без текста исключения: в тексте ошибки базы бывает целая строка таблицы с личными данными.
	 */
	@ExceptionHandler(Exception.class)
	ResponseEntity<ProblemDetail> unexpected(Exception ex) throws Exception {
		if (ex instanceof AccessDeniedException || ex instanceof AuthenticationException) {
			// Отказ в доступе из контроллера обрабатывает Spring Security (401 / 403)
			throw ex;
		}
		log.error("Необработанная ошибка: {}", describe(ex));
		return ResponseEntity.internalServerError().body(ApiProblem.of(HttpStatus.INTERNAL_SERVER_ERROR, "internal"));
	}

	/** Цепочка «класс ошибки → класс причины» и первая строка нашего кода в стеке. */
	static String describe(Throwable ex) {
		var text = new StringBuilder();
		for (Throwable cause = ex; cause != null && text.length() < 500; cause = cause.getCause()) {
			text.append(text.isEmpty() ? "" : " <- ").append(cause.getClass().getName());
			for (var frame : cause.getStackTrace()) {
				if (frame.getClassName().startsWith("kg.kismet")) {
					text.append(" at ").append(frame);
					break;
				}
			}
			if (cause.getCause() == cause) {
				break;
			}
		}
		return text.toString();
	}

}
