package kg.kismet.pairing;

public enum PairStage {

	/** Взаимный интерес: имя и фото открыты, каждый сам решает, обмениваться ли телефонами. */
	MUTUAL,
	/** Человек сообщил, что на него давят (или это услышал менеджер): дело у главного менеджера, телефоны не открываются. */
	ESCALATED,
	/** Оба согласились: телефоны открыты. */
	INTRODUCED,
	/** Сватовство или никах: обе анкеты закрыты. */
	ENGAGED,
	/** Пара закрыта: имя, фото и телефон снова закрыты. */
	CLOSED;

	/** Пока пара жива, двое видят имя и фото друг друга. */
	public boolean open() {
		return this == MUTUAL || this == ESCALATED || this == INTRODUCED;
	}

	/** Телефон виден только после двух согласий. */
	public boolean phonesShared() {
		return this == INTRODUCED;
	}

}
