package kg.kismet.pairing;

public enum PairStage {

	/** Взаимный интерес: имя и фото открыты, менеджеры звонят обоим. */
	CALLING,
	/** Не дозвонились три раза: пауза 7 дней. */
	PAUSED,
	/** Менеджер заметил давление или страх: дело у главного менеджера, телефон не передаётся. */
	ESCALATED,
	/** Оба согласились: телефоны переданы. */
	INTRODUCED,
	/** Сватовство или никах: обе анкеты закрыты. */
	ENGAGED,
	/** Пара закрыта: имя, фото и телефон снова закрыты. */
	CLOSED;

	/** Пока пара жива, двое видят имя и фото друг друга. */
	public boolean open() {
		return this == CALLING || this == PAUSED || this == ESCALATED || this == INTRODUCED;
	}

	/** Телефон виден только после двух согласий. */
	public boolean phonesShared() {
		return this == INTRODUCED;
	}

}
