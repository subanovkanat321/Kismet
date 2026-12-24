package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import org.awaitility.Awaitility;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Primary;

import kg.kismet.mail.MailNotSent;
import kg.kismet.mail.Mailer;
import kg.kismet.shared.EmailAddress;

/**
 * Вместо почтового сервера в тестах: письма складываются в память, и тест читает из них код —
 * так же, как человек читает его в своём ящике.
 */
@TestComponent
@Primary
public class TestMailbox implements Mailer {

	public record Letter(String to, String subject, String text) {
	}

	private static final Pattern CODE = Pattern.compile("(?<!\\d)(\\d{6})(?!\\d)");

	private final List<Letter> letters = new CopyOnWriteArrayList<>();

	/** Сколько писем на адрес тест уже прочитал. */
	private final Map<String, Integer> read = new ConcurrentHashMap<>();

	private volatile boolean broken;

	@Override
	public void send(EmailAddress to, String subject, String text) {
		if (broken) {
			throw new MailNotSent("почтовый сервер теста не отвечает");
		}
		letters.add(new Letter(to.value(), subject, text));
	}

	/** Почтовый сервер «упал» или «поднялся». Тест, который его ронял, обязан поднять. */
	public void broken(boolean broken) {
		this.broken = broken;
	}

	/**
	 * Код из нового письма на этот адрес. Ждёт письмо, которого тест ещё не читал: часть писем уходит
	 * в фоне. Если пришло несколько, берётся последнее — действует только его код.
	 */
	public String code(String email) {
		return CODE.matcher(next(email).text()).results().map(found -> found.group(1)).findFirst().orElseThrow();
	}

	/** Новое письмо на этот адрес (см. {@link #code}). */
	public Letter next(String email) {
		var address = address(email);
		int seen = read.getOrDefault(address, 0);
		Awaitility.await()
			.atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> assertThat(to(address)).as("новое письмо на адрес из теста").hasSizeGreaterThan(seen));
		var all = to(address);
		read.put(address, all.size());
		return all.getLast();
	}

	/** Сколько всего писем ушло на этот адрес. */
	public int count(String email) {
		return to(address(email)).size();
	}

	private List<Letter> to(String address) {
		return letters.stream().filter(letter -> letter.to().equals(address)).toList();
	}

	private static String address(String email) {
		return email.strip().toLowerCase(Locale.ROOT);
	}

}
