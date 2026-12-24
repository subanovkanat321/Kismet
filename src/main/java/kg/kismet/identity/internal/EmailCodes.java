package kg.kismet.identity.internal;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.Executor;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

import kg.kismet.mail.MailNotSent;
import kg.kismet.mail.Mailer;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;

/**
 * Коды из писем: шесть цифр, которые доказывают, что почта — этого человека. Нужны дважды:
 * при регистрации и при смене забытого пароля.
 * <p>
 * Правила. Код действует {@link #VALID_FOR}; ввести его можно {@link #MAX_ATTEMPTS} раз — потом
 * нужен новый (иначе шесть цифр подбирались бы перебором). Новое письмо на тот же адрес — не раньше
 * чем через {@link #PAUSE} и не больше {@link #MAX_PER_HOUR} в час: иначе чужой ящик можно было бы
 * завалить нашими письмами. Новый код отменяет прежний.
 * <p>
 * В базе нет ни адресов, ни кодов — только отпечатки (HMAC с ключом из окружения). Шесть цифр по
 * обычному хешу подбираются мгновенно; без ключа отпечаток не подобрать и по копии базы.
 */
@Component
public class EmailCodes {

	/** Зачем код. У каждого назначения свой код: код регистрации не сменит пароль. */
	public enum Kind {

		REGISTRATION, PASSWORD_RESET

	}

	static final Duration VALID_FOR = Duration.ofMinutes(15);

	static final int MAX_ATTEMPTS = 5;

	static final Duration PAUSE = Duration.ofSeconds(60);

	static final int MAX_PER_HOUR = 5;

	private static final Duration HOUR = Duration.ofHours(1);

	private static final SecureRandom RANDOM = new SecureRandom();

	/**
	 * Код проверен и ждёт, когда его погасят ({@link #spend}). Гасится он в транзакции того действия,
	 * которое подтверждал: не создался аккаунт — код остаётся действующим.
	 */
	public record Proof(byte[] key, byte[] codeHash) {
	}

	private final JdbcClient jdbc;

	private final DataProtection protection;

	private final Mailer mailer;

	private final Clock clock;

	private final Executor background;

	/** Название сервиса — для темы и текста письма. */
	private final String brand;

	/** Отдельная транзакция: потраченная попытка сохраняется, даже когда действие вокруг откатилось. */
	private final TransactionTemplate ownTransaction;

	EmailCodes(JdbcClient jdbc, DataProtection protection, Mailer mailer, Clock clock,
			@Qualifier("applicationTaskExecutor") Executor background, PlatformTransactionManager transactions,
			@Value("${kismet.brand}") String brand) {
		this.brand = brand;
		this.jdbc = jdbc;
		this.protection = protection;
		this.mailer = mailer;
		this.clock = clock;
		this.background = background;
		this.ownTransaction = new TransactionTemplate(transactions);
		this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/**
	 * Отправить код и дождаться, пока почтовый сервер примет письмо. Не ушло — код не считается
	 * выданным, человек может попросить ещё раз сразу.
	 *
	 * @throws ErrorResponseException 429 {@code email.too_many} — слишком часто; 503 {@code mail.unavailable} —
	 * письмо не ушло
	 */
	public void send(Kind kind, EmailAddress email, String language) {
		var issued = issue(kind, email);
		try {
			deliver(kind, email, language, issued);
		}
		catch (MailNotSent e) {
			throw ApiProblem.exception(HttpStatus.SERVICE_UNAVAILABLE, "mail.unavailable");
		}
	}

	/**
	 * То же, но письмо уходит в фоне, а ответ не зависит от того, уходит ли оно вообще
	 * ({@code deliver == false} — адреса на сайте нет). Так по времени ответа нельзя узнать,
	 * зарегистрирован ли адрес: отправка письма занимает заметные доли секунды.
	 */
	void sendLater(Kind kind, EmailAddress email, String language, boolean deliver) {
		var issued = issue(kind, email);
		if (deliver) {
			background.execute(() -> {
				try {
					deliver(kind, email, language, issued);
				}
				catch (MailNotSent e) {
					// Уже записано в лог отправителем; человек попросит код ещё раз
				}
			});
		}
	}

	/**
	 * Выданный, но ещё не отправленный код.
	 *
	 * @param before код из прошлого письма, который этот код заменил; {@code null} — заменять было нечего
	 */
	private record Issued(byte[] key, byte[] codeHash, String code, Before before) {
	}

	/** Код из прошлого письма — как он лежал в базе до нового. */
	private record Before(byte[] codeHash, int attempts, OffsetDateTime expiresAt) {
	}

	/** Записать новый код, если правила частоты позволяют. Одна команда: два запроса сразу не выдадут два кода. */
	private Issued issue(Kind kind, EmailAddress email) {
		var key = key(kind, email);
		var code = "%06d".formatted(RANDOM.nextInt(1_000_000));
		var hash = hash(key, code);
		var now = OffsetDateTime.now(clock);
		// Той же командой читаем код из прошлого письма: если новое письмо не уйдёт, прошлый код вернётся
		var written = jdbc.sql("""
				with before as (select code_hash, attempts, expires_at from email_codes where key = :key)
				insert into email_codes as c (key, code_hash, attempts, sends, window_start, sent_at, expires_at)
				values (:key, :hash, 0, 1, :now, :now, :expires)
				on conflict (key) do update set
				    code_hash = excluded.code_hash, attempts = 0, sent_at = :now, expires_at = :expires,
				    sends = case when c.window_start <= :hourAgo then 1 else c.sends + 1 end,
				    window_start = case when c.window_start <= :hourAgo then :now else c.window_start end
				where c.sent_at <= :pauseAgo and (c.window_start <= :hourAgo or c.sends < :max)
				returning (select code_hash from before), (select attempts from before), (select expires_at from before)""")
			.param("key", key)
			.param("hash", hash)
			.param("now", now)
			.param("expires", now.plus(VALID_FOR))
			.param("hourAgo", now.minus(HOUR))
			.param("pauseAgo", now.minus(PAUSE))
			.param("max", MAX_PER_HOUR)
			.query((rs, n) -> {
				var expiresAt = rs.getObject(3, OffsetDateTime.class);
				boolean alive = expiresAt != null && expiresAt.isAfter(now);
				return new Issued(key, hash, code, alive ? new Before(rs.getBytes(1), rs.getInt(2), expiresAt) : null);
			})
			.optional();
		return written.orElseThrow(() -> tooMany(waitFor(key, now)));
	}

	/** Сколько ждать до следующего письма на этот адрес. */
	private Duration waitFor(byte[] key, OffsetDateTime now) {
		return jdbc.sql("select sent_at, window_start, sends from email_codes where key = :key")
			.param("key", key)
			.query((rs, n) -> {
				var afterPause = rs.getObject(1, OffsetDateTime.class).plus(PAUSE);
				var afterHour = rs.getInt(3) >= MAX_PER_HOUR ? rs.getObject(2, OffsetDateTime.class).plus(HOUR) : afterPause;
				return Duration.between(now, afterHour.isAfter(afterPause) ? afterHour : afterPause);
			})
			.optional()
			.filter(wait -> !wait.isNegative())
			.orElse(Duration.ZERO);
	}

	private void deliver(Kind kind, EmailAddress email, String language, Issued issued) {
		var letter = CodeLetters.of(brand, kind, language, issued.code());
		try {
			mailer.send(email, letter.subject(), letter.text());
		}
		catch (MailNotSent e) {
			// Письмо не ушло. Паузу и счёт писем возвращаем — человек может попросить снова. Новый код
			// гасим; а если у человека на руках письмо с прошлым кодом, тот продолжает действовать
			var now = OffsetDateTime.now(clock);
			var before = issued.before();
			jdbc.sql("""
					update email_codes set code_hash = :codeHash, attempts = :attempts, expires_at = :expires,
					    sent_at = :pauseAgo, sends = greatest(sends - 1, 0)
					where key = :key and code_hash = :hash""")
				.param("codeHash", before == null ? issued.codeHash() : before.codeHash())
				.param("attempts", before == null ? 0 : before.attempts())
				.param("expires", before == null ? now : before.expiresAt())
				.param("pauseAgo", now.minus(PAUSE))
				.param("key", issued.key())
				.param("hash", issued.codeHash())
				.update();
			throw e;
		}
	}

	/**
	 * Проверить код. Попытка тратится заранее и одной командой: десять запросов в одну секунду не
	 * проверят десять кодов вместо пяти. И в своей транзакции: вызывающий может откатить своё действие,
	 * но потраченная попытка останется потраченной.
	 *
	 * @return пусто — код не тот, просрочен, исчерпал попытки или не выдавался
	 */
	public Optional<Proof> check(Kind kind, EmailAddress email, String code) {
		var key = key(kind, email);
		var stored = ownTransaction.execute(tx -> jdbc.sql("""
				update email_codes set attempts = attempts + 1
				where key = :key and expires_at > :now and attempts < :max returning code_hash""")
			.param("key", key)
			.param("now", OffsetDateTime.now(clock))
			.param("max", MAX_ATTEMPTS)
			.query(byte[].class)
			.optional()
			.orElse(null));
		// Код из письма часто копируют с пробелом; всё, кроме цифр, отбрасываем
		var digits = String.valueOf(code).replaceAll("\\D", "");
		// Сверяем и тогда, когда кода нет: ответ занимает одно и то же время
		boolean matches = MessageDigest.isEqual(hash(key, digits), stored == null ? hash(key, "нет кода") : stored);
		return stored != null && matches ? Optional.of(new Proof(key, stored)) : Optional.empty();
	}

	/**
	 * Погасить проверенный код — в транзакции вызывающего. Из двух запросов с одним верным кодом
	 * строку удалит один; второй получит {@code false} и должен отказать.
	 */
	boolean spend(Proof proof) {
		return jdbc.sql("delete from email_codes where key = :key and code_hash = :hash")
			.param("key", proof.key())
			.param("hash", proof.codeHash())
			.update() == 1;
	}

	/** Раз в час: убрать коды, которые давно истекли и чей час учёта писем прошёл. */
	@Scheduled(fixedDelay = 3_600_000, initialDelay = 150_000)
	void forget() {
		var hourAgo = OffsetDateTime.now(clock).minus(HOUR);
		jdbc.sql("delete from email_codes where expires_at < :hourAgo and window_start < :hourAgo")
			.param("hourAgo", hourAgo)
			.update();
	}

	private byte[] key(Kind kind, EmailAddress email) {
		return protection.index("email-code:" + kind + ":" + email.value());
	}

	private byte[] hash(byte[] key, String code) {
		return protection.index("code:" + Base64.getEncoder().encodeToString(key) + ":" + code);
	}

	static ErrorResponseException tooMany(Duration wait) {
		var problem = ApiProblem.of(HttpStatus.TOO_MANY_REQUESTS, "email.too_many");
		if (wait != null) {
			problem.setProperty("retryAfterSeconds", wait.toSeconds() + 1);
		}
		return new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, problem, null);
	}

}
