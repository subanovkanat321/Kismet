package kg.kismet.questionnaire;

/** Разделы теста. У каждого свой вес в проценте совместимости (см. модуль matching). */
public enum Section {

	RELIGION, FAMILY, CHARACTER, COMMUNICATION, LIVING, DAILY;

	/** О характере и общении человек отвечает только сам: родственник за него не может. */
	public boolean ownerOnly() {
		return this == RELIGION || this == CHARACTER || this == COMMUNICATION;
	}

}
