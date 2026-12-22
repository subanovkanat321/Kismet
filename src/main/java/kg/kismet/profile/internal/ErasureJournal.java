package kg.kismet.profile.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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

/**
 * Журнал удалений — файл вне базы. В нём только номер анкеты и время её создания, личных данных нет.
 *
 * <p>Зачем: резервная копия базы помнит анкету, которую человек уже удалил. Если базу восстановить
 * из копии, анкета вернулась бы. При старте приложение читает журнал и стирает такие анкеты заново
 * (см. {@link ErasureReplay}). Файл должен лежать отдельно от копий базы и не откатываться вместе с ней.
 *
 * <p>Время создания нужно, чтобы не стереть чужую анкету: после восстановления номера выдаются
 * заново, и тот же номер может достаться другому человеку.
 */
@Component
class ErasureJournal {

	private static final Logger log = LoggerFactory.getLogger(ErasureJournal.class);

	record Entry(long profileId, OffsetDateTime createdAt) {
	}

	/** {@code null} — журнал выключен (путь не задан). */
	private final Path file;

	ErasureJournal(@Value("${kismet.erasure-journal:}") String path) {
		this.file = path.isBlank() ? null : Path.of(path);
	}

	/**
	 * Записать удаление, когда транзакция успешно завершится. Раньше нельзя: если удаление
	 * откатится, запись в журнале стёрла бы живую анкету при следующем старте.
	 */
	void recordAfterCommit(long profileId, OffsetDateTime createdAt) {
		if (file == null) {
			return;
		}
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					append(profileId, createdAt);
				}
			});
		}
		else {
			append(profileId, createdAt);
		}
	}

	private synchronized void append(long profileId, OffsetDateTime createdAt) {
		var line = profileId + ";" + DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(createdAt) + ";"
				+ DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.now()) + "\n";
		try {
			if (file.getParent() != null) {
				Files.createDirectories(file.getParent());
			}
			Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException e) {
			// Человеку в удалении не отказываем; но без записи анкета может вернуться после восстановления копии
			log.error("Удаление анкеты {} не записано в журнал удалений", profileId, e);
		}
	}

	synchronized List<Entry> read() {
		if (file == null || !Files.exists(file)) {
			return List.of();
		}
		var entries = new ArrayList<Entry>();
		try {
			for (var line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				var parts = line.split(";");
				if (parts.length < 2) {
					continue;
				}
				try {
					entries.add(new Entry(Long.parseLong(parts[0]), OffsetDateTime.parse(parts[1])));
				}
				catch (NumberFormatException | DateTimeParseException e) {
					log.warn("В журнале удалений строка не разобрана и пропущена");
				}
			}
		}
		catch (IOException e) {
			log.error("Журнал удалений не прочитан", e);
		}
		return entries;
	}

}
