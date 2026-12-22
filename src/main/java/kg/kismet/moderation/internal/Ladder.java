package kg.kismet.moderation.internal;

/**
 * Лестница мер из ТЗ (раздел 8). Чистая функция: по причине и числу прежних мер за то же —
 * какая мера следующая. Меру всё равно подтверждает человек (менеджер), а не программа.
 */
final class Ladder {

	enum Reason {

		CONTACT, PRESSURE, FAKE, HID_MARRIAGE, MONEY, OTHER

	}

	enum Kind {

		WARNING, RESTRICTION, BAN

	}

	private Ladder() {
	}

	/**
	 * @param previous сколько мер за эту же причину человек уже получил (отменённые по обжалованию не считаются)
	 */
	static Kind next(Reason reason, int previous) {
		return switch (reason) {
			// Контакты в анкете: предупреждение → 3 дня → закрытие аккаунта
			case CONTACT -> previous == 0 ? Kind.WARNING : previous == 1 ? Kind.RESTRICTION : Kind.BAN;
			// Давление: 3 дня → закрытие
			case PRESSURE -> previous == 0 ? Kind.RESTRICTION : Kind.BAN;
			// Чужие данные, скрытый брак, просьба денег: закрытие сразу
			case FAKE, HID_MARRIAGE, MONEY -> Kind.BAN;
			// Прочее: менеджер начинает с предупреждения
			case OTHER -> previous == 0 ? Kind.WARNING : Kind.RESTRICTION;
		};
	}

}
