package kg.kismet.mail;

import kg.kismet.shared.EmailAddress;

/**
 * Отправка одного письма простым текстом. Отдельный интерфейс — чтобы тесты подставляли вместо
 * почтового сервера ящик в памяти и читали из него письма.
 */
public interface Mailer {

	/**
	 * Возвращается, когда почтовый сервер принял письмо.
	 *
	 * @throws MailNotSent письмо не ушло: почта не настроена или сервер не ответил
	 */
	void send(EmailAddress to, String subject, String text);

}
