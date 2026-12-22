package kg.kismet.shared;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Ошибка API в формате Problem Details (RFC 9457) с нашим полем {@code code}.
 * <p>
 * Сайт на двух языках, поэтому сервер не присылает готовый текст ошибки: он присылает
 * постоянный код ({@code auth.required}), а фронт показывает перевод. Текст можно править
 * и переводить, не трогая сервер; код — часть контракта API, его менять нельзя.
 */
public final class ApiProblem {

	/** Имя поля с кодом ошибки. */
	public static final String CODE = "code";

	/** Имя поля со списком ошибок по полям формы: {@code [{"field": "...", "code": "..."}]}. */
	public static final String ERRORS = "errors";

	private ApiProblem() {
	}

	public static ProblemDetail of(HttpStatus status, String code) {
		var problem = new WithoutInstance(ProblemDetail.forStatus(status));
		problem.setProperty(CODE, code);
		return problem;
	}

	/** Копия ошибки, созданной самим Spring, без адреса запроса и с кодом (если своего нет). */
	public static ProblemDetail of(ProblemDetail springProblem, String code) {
		var problem = new WithoutInstance(springProblem);
		problem.setInstance(null);
		if (problem.getProperties() == null || !problem.getProperties().containsKey(CODE)) {
			problem.setProperty(CODE, code);
			// Текст Spring может повторять присланное значение («Failed to convert 'abc'»)
			problem.setDetail(null);
		}
		return problem;
	}

	/**
	 * Spring сам дописывает в ошибку поле {@code instance} — адрес запроса. В адресе может
	 * оказаться то, что прислал человек, а ответы с ошибками часто попадают в логи и отчёты
	 * фронта. Поле нам не нужно (есть номер запроса), поэтому не даём его заполнить.
	 */
	private static final class WithoutInstance extends ProblemDetail {

		private boolean sealed;

		WithoutInstance(ProblemDetail other) {
			super(other);
			super.setInstance(null);
			this.sealed = true;
		}

		@Override
		public void setInstance(java.net.URI instance) {
			if (!this.sealed) {
				super.setInstance(instance);
			}
		}

	}

	/** Исключение для сервисов и контроллеров: {@code throw ApiProblem.exception(CONFLICT, "invite.used")}. */
	public static ErrorResponseException exception(HttpStatus status, String code) {
		return new ErrorResponseException(status, of(status, code), null);
	}

}
