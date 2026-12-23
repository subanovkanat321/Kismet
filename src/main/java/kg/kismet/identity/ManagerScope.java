package kg.kismet.identity;

import kg.kismet.shared.CurrentUser;

/**
 * Вправе ли менеджер работать с аккаунтом участника. Правило («менеджер ведёт анкеты одного
 * пола») знает модуль profile — он и реализует интерфейс. Главному менеджеру правило не нужно.
 */
public interface ManagerScope {

	boolean covers(CurrentUser manager, long userId);

}
