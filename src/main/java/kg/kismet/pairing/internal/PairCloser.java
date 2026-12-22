package kg.kismet.pairing.internal;

/** Закрытие пары — одно место, где закрываются имя, фото и телефон и рассылаются сообщения. */
public interface PairCloser {

	void close(PairRepository.Pair pair, Long actorId, String reason);

}
