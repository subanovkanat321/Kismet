package kg.kismet.pairing.internal;

/** Закрытие пары — одно место, где закрываются имя, фото и телефон и рассылаются сообщения. */
public interface PairCloser {

	void close(PairRepository.Pair pair, Long actorId, String reason);

	/**
	 * Анкета выходит из знакомств (сватовство, закрытие аккаунта): её живые пары закрываются,
	 * ждущие интересы — свои и к ней — снимаются, чтобы никто не ждал ответа зря.
	 */
	void withdraw(long profileId, Long actorId, String reason);

}
