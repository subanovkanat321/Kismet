package kg.kismet.pairing;

import java.util.List;

import org.springframework.stereotype.Service;

import kg.kismet.pairing.internal.PairRepository;

/** Для других модулей: есть ли между двумя анкетами живая пара. */
@Service
public class Pairs {

	private final PairRepository repository;

	Pairs(PairRepository repository) {
		this.repository = repository;
	}

	public boolean openBetween(long profileA, long profileB) {
		return repository.findBetween(profileA, profileB).filter(pair -> pair.stage().open()).isPresent();
	}

	/** Анкеты, с которыми у этой анкеты была или есть пара. */
	public List<Long> partnersOf(long profileId) {
		return repository.findOf(profileId).stream().map(pair -> pair.other(profileId)).toList();
	}

}
