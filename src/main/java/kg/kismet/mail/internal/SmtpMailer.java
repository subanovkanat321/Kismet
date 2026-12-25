package kg.kismet.mail.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import kg.kismet.mail.MailNotSent;
import kg.kismet.mail.Mailer;
import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.Failures;

/**
 * Письма через почтовый сервер (SMTP). Адрес сервера, логин и пароль — только из окружения
 * ({@code KISMET_SMTP_*}); сроки ожидания ответа заданы в application.yaml: отправка идёт прямо
 * в запросе человека, и зависший почтовый сервер не должен держать запрос дольше нескольких секунд.
 * <p>
 * Без почты нельзя ни зарегистрироваться, ни сменить забытый пароль. Поэтому на сервере
 * ({@code kismet.mail.required}) приложение без неё не запускается и называет настройку.
 * На ноутбуке запускается, но каждая отправка заканчивается {@link MailNotSent}.
 */
@Component
class SmtpMailer implements Mailer {

	private static final Logger log = LoggerFactory.getLogger(SmtpMailer.class);

	private final JavaMailSender sender;

	private final String from;

	SmtpMailer(ObjectProvider<JavaMailSender> sender, @Value("${spring.mail.host:}") String host,
			@Value("${kismet.mail.from}") String from, @Value("${kismet.mail.required}") boolean required) {
		boolean configured = !host.isBlank() && !from.isBlank();
		if (required && !configured) {
			throw new IllegalStateException(
					"Почта не настроена: нужны KISMET_SMTP_HOST (адрес почтового сервера) и KISMET_MAIL_FROM (от кого письма)");
		}
		// Адрес сервера задан пустой строкой — Spring всё равно создаёт отправителя, но писать ему некуда
		this.sender = configured ? sender.getIfAvailable() : null;
		this.from = from;
		if (this.sender == null) {
			log.warn("Почта не настроена: письма не отправляются, регистрация и смена пароля не работают");
		}
	}

	@Override
	public boolean ready() {
		return sender != null;
	}

	@Override
	public void send(EmailAddress to, String subject, String text) {
		if (sender == null) {
			throw new MailNotSent("почта не настроена");
		}
		var message = new SimpleMailMessage();
		message.setFrom(from);
		message.setTo(to.value());
		message.setSubject(subject);
		message.setText(text);
		try {
			sender.send(message);
		}
		catch (MailException e) {
			// Текст ошибки почтового сервера в лог не пишем: в нём бывает адрес получателя
			log.warn("Письмо не отправлено: {}", Failures.describe(e));
			throw new MailNotSent("почтовый сервер не принял письмо");
		}
	}

}
