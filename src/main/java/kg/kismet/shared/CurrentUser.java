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

	/**
	 * Вправе ли этот сотрудник работать с анкетой такого пола. Правило сервиса одно на весь код:
	 * менеджер ведёт анкеты одного пола, главный менеджер — любые.
	 * <p>
	 * Главного узнаём по роли, а не по «пол не задан»: менеджер, у которого пол почему-то пуст,
	 * не должен видеть всех. Участникам ответ всегда «нет».
	 *
	 * @param profileSex пол анкеты; {@code null} — пол неизвестен (ещё не указан или анкеты нет):
	 * с такой работает только главный менеджер
	 */
	public boolean manages(Sex profileSex) {
		return role == Role.CHIEF_MANAGER || (role == Role.MANAGER && profileSex != null && profileSex == managesSex);
	}

	/** Номер аккаунта: по нему Spring Session находит все входы человека. */
	@Override
	public String getName() {
		return Long.toString(id);
	}

}
