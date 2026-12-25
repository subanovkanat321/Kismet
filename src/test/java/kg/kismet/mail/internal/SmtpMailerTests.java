package kg.kismet.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import kg.kismet.mail.MailNotSent;
import kg.kismet.shared.EmailAddress;

/**
 * Настроена почта или нет. От этого зависит, пробует ли сервер писать сам (письмо «В кабинете
 * есть новости»): на ноутбуке без почты он не должен ни пытаться, ни записывать попытки.
 * Сама отправка здесь не проверяется: для неё нужен почтовый сервер.
 */
class SmtpMailerTests {

	private static final String FROM = "robot@kismet.test";

	/** Отправитель, которого Spring создаёт всегда, даже когда адрес почтового сервера пуст. */
	private static ObjectProvider<JavaMailSender> senders() {
		return new StaticListableBeanFactory(Map.of("mailSender", new JavaMailSenderImpl()))
			.getBeanProvider(JavaMailSender.class);
	}

	@Test
	void withoutServerAddressMailIsNotReadyAndEverySendFails() {
		var mailer = new SmtpMailer(senders(), "", FROM, false);

		assertThat(mailer.ready()).isFalse();
		assertThatThrownBy(() -> mailer.send(EmailAddress.parse("anna@example.kg").orElseThrow(), "Тема", "Текст"))
			.isInstanceOf(MailNotSent.class);
	}

	@Test
	void withoutSenderAddressMailIsNotReady() {
		assertThat(new SmtpMailer(senders(), "mail.kismet.test", " ", false).ready()).isFalse();
	}

	@Test
	void withServerAndSenderAddressMailIsReady() {
		assertThat(new SmtpMailer(senders(), "mail.kismet.test", FROM, false).ready()).isTrue();
	}

	@Test
	void onServerMissingMailStopsTheStartAndNamesTheSettings() {
		assertThatThrownBy(() -> new SmtpMailer(senders(), "", FROM, true)).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("KISMET_SMTP_HOST")
			.hasMessageContaining("KISMET_MAIL_FROM");
	}

}
