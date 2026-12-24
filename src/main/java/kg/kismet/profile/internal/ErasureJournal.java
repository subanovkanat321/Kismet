package kg.kismet.profile.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import kg.kismet.consent.Purpose;
import kg.kismet.shared.Failures;

/**
 * Журнал удалений — файл вне базы. В нём только номера, даты и название согласия; личных данных нет.
 *
 * <p>Зачем: резервная копия базы помнит то, что человек уже стёр, — анкету, аккаунт, данные по
 * отозванному согласию. Если базу восстановить из копии, всё это вернулось бы. При старте
 * приложение читает журнал и стирает такие данные заново (см. {@link ErasureReplay}). Файл должен
 * лежать отдельно от копий базы и не откатываться вместе с ней.
 *
 * <p>Время создания анкеты или аккаунта нужно, чтобы не стереть чужое: после восстановления номера
 * выдаются заново, и тот же номер может достаться другому человеку.
 *
 * <p>Строки файла (поля через «;»):
 * <pre>
 * 17;2027-01-10T12:00:00+06:00;…                              анкета № 17 удалена
 * account;5;2027-01-10T12:00:00+06:00;…                       аккаунт 5 удалён
 * consent;5;2027-01-10T12:00:00+06:00;RELIGION;…              аккаунт 5 отозвал согласие
 * </pre>
 * Последнее поле у первых двух строк — когда строка записана: программа его не читает, оно для
 * человека, который разбирает журнал. У отзыва согласия последнее поле — когда согласие отозвано,
 * и программа его читает: согласие, данное позже, заново не отзывается.
 */
@Component
class ErasureJournal {

	private static final Logger log = LoggerFactory.getLogger(ErasureJournal.class);

	private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

	sealed interface Entry {

		/** @param writtenAt когда строка пишется в файл — по часам приложения, как все времена в проекте */
		String line(OffsetDateTime writtenAt);

	}

	record ProfileErased(long profileId, OffsetDateTime createdAt) implements Entry {

		@Override
		public String line(OffsetDateTime writtenAt) {
			return profileId + ";" + TIME.format(createdAt) + ";" + TIME.format(writtenAt);
		}

	}

	record AccountErased(long userId, OffsetDateTime createdAt) implements Entry {

		@Override
		public String line(OffsetDateTime writtenAt) {
			return "account;" + userId + ";" + TIME.format(createdAt) + ";" + TIME.format(writtenAt);
		}

	}

	/** @param withdrawnAt когда отозвано: согласие, данное позже, заново не отзывается */
	record ConsentWithdrawal(long userId, OffsetDateTime userCreatedAt, Purpose purpose,
			OffsetDateTime withdrawnAt) implements Entry {

		@Override
		public String line(OffsetDateTime writtenAt) {
			return "consent;" + userId + ";" + TIME.format(userCreatedAt) + ";" + purpose.name() + ";"
					+ TIME.format(withdrawnAt);
		}

	}

	/** {@code null} — журнал выключен (путь не задан). */
	private final Path file;

	private final Clock clock;

	ErasureJournal(@Value("${kismet.erasure-journal:}") String path, Clock clock) {
		this.file = path.isBlank() ? null : Path.of(path);
		this.clock = clock;
	}

	/** Файл журнала; {@code null} — журнал выключен. */
	Path file() {
		return file;
	}

	/**
	 * Записать удаление, когда транзакция успешно завершится. Раньше нельзя: если удаление
	 * откатится, запись в журнале стёрла бы живые данные при следующем старте.
	 */
	void recordAfterCommit(Entry entry) {
		if (file == null) {
			return;
		}
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					append(entry);
				}
			});
		}
		else {
			append(entry);
		}
	}

	private synchronized void append(Entry entry) {
		try {
			if (file.getParent() != null) {
				Files.createDirectories(file.getParent());
			}
			Files.writeString(file, entry.line(OffsetDateTime.now(clock)) + "\n", StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException e) {
			// Человеку в удалении не отказываем; но без записи данные могут вернуться после восстановления копии
			log.error("Удаление не записано в журнал удалений: {}: {}", entry.getClass().getSimpleName(), Failures.describe(e));
		}
	}

	/** Записи в том порядке, в каком всё происходило. */
	synchronized List<Entry> read() {
		if (file == null || !Files.exists(file)) {
			return List.of();
		}
		var entries = new ArrayList<Entry>();
		try {
			for (var line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				if (line.isBlank()) {
					continue;
				}
				try {
					entries.add(parse(line.split(";")));
				}
				catch (IllegalArgumentException | DateTimeParseException | ArrayIndexOutOfBoundsException e) {
					log.warn("В журнале удалений строка не разобрана и пропущена");
				}
			}
		}
		catch (IOException e) {
			log.error("Журнал удалений не прочитан: {}", Failures.describe(e));
		}
		return entries;
	}

	private static Entry parse(String[] parts) {
		return switch (parts[0]) {
			case "account" -> new AccountErased(Long.parseLong(parts[1]), OffsetDateTime.parse(parts[2]));
			case "consent" -> new ConsentWithdrawal(Long.parseLong(parts[1]), OffsetDateTime.parse(parts[2]),
					Purpose.valueOf(parts[3]), OffsetDateTime.parse(parts[4]));
			// Первые строки журнала писались без слова в начале: это удаления анкет
			default -> new ProfileErased(Long.parseLong(parts[0]), OffsetDateTime.parse(parts[1]));
		};
	}

}
