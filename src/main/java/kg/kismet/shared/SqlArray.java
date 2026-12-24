package kg.kismet.shared;

import java.util.Collection;
import java.util.stream.Collectors;

/**
 * Список чисел одним параметром запроса, в записи массива PostgreSQL: {@code {1,2,3}}.
 * В запросе: {@code where id = any(cast(:ids as bigint[]))}.
 * <p>
 * Зачем не {@code in (:ids)}: такой список превращается в отдельный параметр на каждое число, а в
 * одном запросе PostgreSQL принимает не больше 65 535 параметров. Массив — всегда один параметр,
 * сколько бы чисел в нём ни было.
 */
public final class SqlArray {

	private SqlArray() {
	}

	public static String of(Collection<? extends Number> numbers) {
		return numbers.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
	}

}
