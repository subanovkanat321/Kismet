package kg.kismet.shared;

/** Роли. Өкүл (REPRESENTATIVE) — родственник, который ведёт чужую анкету. */
public enum Role {

	PARTICIPANT, REPRESENTATIVE, MANAGER, CHIEF_MANAGER;

	/** Сотрудник сервиса: входит через панель менеджера, в два шага. */
	public boolean isStaff() {
		return this == MANAGER || this == CHIEF_MANAGER;
	}

}
