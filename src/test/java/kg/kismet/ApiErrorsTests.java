package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.shared.ApiProblem;

/**
 * Формат ошибок API и главное правило логов: личные данные из запроса не попадают
 * ни в ответ с ошибкой, ни в лог. Контроллер — тестовый, база и Spring-контекст не нужны.
 */
@ExtendWith(OutputCaptureExtension.class)
class ApiErrorsTests {

	private static final String PHONE = "+996700123456";

	private final MockMvcTester mvc = MockMvcTester.of(List.of(new TestController()),
			builder -> builder.setControllerAdvice(new ApiErrors()).build());

	@Test
	void invalidFieldsGive422WithFieldCodesAndNoValues(CapturedOutput output) {
		var result = mvc.post()
			.uri("/test/people")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"\",\"phone\":\"" + PHONE + "\"}")
			.exchange();

		assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		var json = assertThat(result).bodyJson();
		json.extractingPath("$.code").isEqualTo("validation.failed");
		json.extractingPath("$.errors[?(@.field=='name')].code").asArray().containsExactly("NotBlank");
		json.extractingPath("$.errors[?(@.field=='phone')].code").asArray().containsExactly("Size");
		assertThat(result).body().asString().doesNotContain(PHONE);
		assertThat(output.getAll()).doesNotContain(PHONE);
	}

	@Test
	void businessErrorCarriesItsCode() {
		var json = assertThat(mvc.get().uri("/test/conflict")).hasStatus(HttpStatus.CONFLICT).bodyJson();

		json.extractingPath("$.code").isEqualTo("invite.used");
		// Адрес запроса в ошибку не попадает: в нём может быть присланное человеком
		json.doesNotHavePath("$.instance");
	}

	/** Spring сам отвечает 400 на неверный тип параметра; мы добавляем код и убираем текст с присланным значением. */
	@Test
	void springErrorsGetCodeAndDoNotEchoInput(CapturedOutput output) {
		// «tel» в начале: сам номер «+996…» Java читает как число, и ошибки не было бы
		var result = mvc.get().uri("/test/people/{id}", "tel" + PHONE).exchange();

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("http.400");
		assertThat(result).body().asString().doesNotContain(PHONE);
		assertThat(output.getAll()).doesNotContain(PHONE);
	}

	/** Текст исключения (в жизни — ошибка базы со строкой таблицы) не уходит ни клиенту, ни в лог. */
	@Test
	void unexpectedErrorGives500WithoutDetails(CapturedOutput output) {
		var result = mvc.get().uri("/test/boom").exchange();

		assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("internal");
		assertThat(result).body().asString().doesNotContain(PHONE);
		assertThat(output.getAll()).doesNotContain(PHONE)
			// Но найти ошибку по логу можно: класс и место в коде есть
			.contains("Необработанная ошибка: java.lang.IllegalStateException at kg.kismet.ApiErrorsTests$TestController.boom");
	}

	record Person(@NotBlank String name, @Size(max = 5) String phone) {
	}

	@RestController
	static class TestController {

		@PostMapping("/test/people")
		void create(@Valid @RequestBody Person person) {
		}

		@GetMapping("/test/people/{id}")
		void find(@PathVariable long id) {
		}

		@GetMapping("/test/conflict")
		void conflict() {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "invite.used");
		}

		@GetMapping("/test/boom")
		void boom() {
			throw new IllegalStateException("duplicate key: Key (phone)=(" + PHONE + ") already exists");
		}

	}

}
