package kg.kismet.mail;

/**
 * Письмо не ушло. В тексте только причина в общих словах: адреса получателя в нём нет,
 * исключение может попасть в лог.
 */
public class MailNotSent extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public MailNotSent(String reason) {
		super(reason);
	}

}
