package kg.kismet.shared;

import java.io.Serializable;
import java.security.Principal;

/**
 * Кто вошёл. Лежит в сессии; контроллеры получают его через {@code @AuthenticationPrincipal}.
 * Здесь только номер аккаунта и роль: телефона и имени в сессии нет.
 *
 * @param managesSex у менеджера — анкеты какого пола он ведёт; у остальных {@code null}
 */
public record CurrentUser(long id, Role role, Sex managesSex) implements Principal, Serializable {

	/** Номер аккаунта: по нему Spring Session находит все входы человека. */
	@Override
	public String getName() {
		return Long.toString(id);
	}

}
