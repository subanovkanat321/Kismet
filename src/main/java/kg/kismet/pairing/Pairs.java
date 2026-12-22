package kg.kismet.pairing;

import java.util.List;

import org.springframework.stereotype.Service;

import kg.kismet.pairing.internal.PairRepository;

/** Для других модулей: есть ли между двумя анкетами живая пара. */
@Service
public class Pairs {

	private final PairRepository repository;

	private final kg.kismet.pairing.internal.PairCloser pairing;

	Pairs(PairRepository repository, kg.kismet.pairing.internal.PairCloser pairing) {
		this.pairing = pairing;
		this.repository = repository;
	}

	public boolean openBetween(long profileA, long profileB) {
		return repository.findBetween(profileA, profileB).filter(pair -> pair.stage().open()).isPresent();
	}

	/** Закрыть все живые пары анкеты (блокировка, закрытие аккаунта). Второй стороне причина не называется. */
	public void closeAllOf(long profileId, Long actorId, String reason) {
		repository.findOf(profileId).stream().filter(pair -> pair.stage().open()).forEach(pair -> pairing.close(pair, actorId, reason));
	}

	public void closeBetween(long profileA, long profileB, Long actorId, String reason) {
		repository.findBetween(profileA, profileB).filter(pair -> pair.stage().open()).ifPresent(pair -> pairing.close(pair, actorId, reason));
	}

	/** Сколько пар дошло до каждой стадии — для показателей. */
	public java.util.Map<String, Integer> stats() {
		return repository.stats();
	}

	/** Анкеты, с которыми у этой анкеты была или есть пара. */
	public List<Long> partnersOf(long profileId) {
		return repository.findOf(profileId).stream().map(pair -> pair.other(profileId)).toList();
	}

}
