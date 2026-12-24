package kg.kismet.identity.internal;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import kg.kismet.shared.CurrentUser;

/** Вход и выход: что лежит в сессии и как закрыть все входы человека. */
@Component
public class Sessions {

	private final SecurityContextRepository repository = new HttpSessionSecurityContextRepository();

	private final JdbcClient jdbc;

	private final Devices devices;

	Sessions(JdbcClient jdbc, Devices devices) {
		this.jdbc = jdbc;
		this.devices = devices;
	}

	/** Вход. Браузер запоминается: дальше чужие ошибки пароля ему вход не задерживают. */
	public void open(CurrentUser user, HttpServletRequest request, HttpServletResponse response) {
		// Новый номер сессии при входе: номер, подсунутый до входа (session fixation), перестаёт работать
		if (request.getSession(false) != null) {
			request.changeSessionId();
		}
		var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name()));
		var context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, authorities));
		SecurityContextHolder.setContext(context);
		repository.saveContext(context, request, response);
		devices.remember(user.id(), request, response);
	}

	/** Закрывает входы человека на других устройствах (смена пароля), текущий остаётся. */
	void closeOthers(long userId, String currentSessionId) {
		jdbc.sql("delete from spring_session where principal_name = :name and session_id <> :current")
			.param("name", Long.toString(userId))
			.param("current", currentSessionId)
			.update();
	}

	/** Закрывает все входы человека на всех устройствах (блокировка). */
	public void closeAll(long userId) {
		jdbc.sql("delete from spring_session where principal_name = :name").param("name", Long.toString(userId)).update();
	}

}
