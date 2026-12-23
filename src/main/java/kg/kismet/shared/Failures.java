package kg.kismet.shared;

import java.sql.SQLException;

/**
 * Как записать ошибку в лог и не выдать личные данные.
 * <p>
 * Текст исключения в лог не пишем: в тексте ошибки базы бывает целая строка таблицы
 * («Key (phone)=(+996…) already exists»). Пишем только то, по чему находят место поломки:
 * цепочку «класс ошибки ← класс причины», первую строку нашего кода в стеке каждой из них
 * и код ошибки базы (SQLSTATE) — в нём нет данных, только вид ошибки.
 */
public final class Failures {

	private Failures() {
	}

	public static String describe(Throwable ex) {
		var text = new StringBuilder();
		for (Throwable cause = ex; cause != null && text.length() < 500; cause = cause.getCause()) {
			text.append(text.isEmpty() ? "" : " <- ").append(cause.getClass().getName());
			if (cause instanceof SQLException sql && sql.getSQLState() != null) {
				text.append(" [SQLSTATE ").append(sql.getSQLState()).append(']');
			}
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
