package kg.kismet.notify.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.notify.Notifications;
import kg.kismet.pairing.PairChanged;
import kg.kismet.pairing.PairNotice;
import kg.kismet.profile.ProfileApproved;
import kg.kismet.identity.AccountDeleted;
import kg.kismet.identity.PasswordResetByCode;
import kg.kismet.profile.ProfileReturned;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.CurrentUser;

/** Сообщения человека и правила «о чём сообщать». */
@RestController
class NotifyController {

	record Item(long id, String code, Long subject, OffsetDateTime createdAt, boolean read) {
	}

	record Unread(int unread) {
	}

	record Inbox(int unread, List<Item> items) {
	}

	/** Настройка «присылать письмо, когда в кабинете есть новости». */
	record MailSetting(boolean enabled) {
	}

	/** Без поля {@code enabled} запрос не принимается: молча выключить письма пустым запросом нельзя. */
	record MailChange(@NotNull Boolean enabled) {
	}

	private final JdbcClient jdbc;

	private final Notifications notifications;

	private final Profiles profiles;

	private final NewsMail newsMail;

	private final Clock clock;

	NotifyController(JdbcClient jdbc, Notifications notifications, Profiles profiles, NewsMail newsMail, Clock clock) {
		this.jdbc = jdbc;
		this.notifications = notifications;
		this.profiles = profiles;
		this.newsMail = newsMail;
		this.clock = clock;
	}

	@GetMapping("/api/v1/notifications")
	Inbox inbox(@AuthenticationPrincipal CurrentUser user) {
		var items = jdbc.sql("select id, code, subject, created_at, read_at is not null from notifications where user_id = :user order by id desc limit 50")
			.param("user", user.id())
			.query((rs, n) -> new Item(rs.getLong(1), rs.getString(2), (Long) rs.getObject(3),
					rs.getObject(4, OffsetDateTime.class), rs.getBoolean(5)))
			.list();
		return new Inbox(unreadOf(user), items);
	}

	/** Только число непрочитанных: значок в меню спрашивает его часто, и весь список ему не нужен. */
	@GetMapping("/api/v1/notifications/unread")
	Unread unread(@AuthenticationPrincipal CurrentUser user) {
		return new Unread(unreadOf(user));
	}

	/**
	 * Сколько непрочитанных. Раз человек об этом спросил, он на сайте и видит число у слова
	 * «Сообщения» — письмо об этих сообщениях ему уже не нужно ({@link NewsMail}).
	 */
	private int unreadOf(CurrentUser user) {
		return newsMail.unreadSeenBy(user.id());
	}

	@GetMapping("/api/v1/notifications/mail")
	MailSetting mail(@AuthenticationPrincipal CurrentUser user) {
		return new MailSetting(newsMail.enabled(user.id()));
	}

	/** Включить или выключить письма о новостях. Сообщения в кабинете приходят в любом случае. */
	@PutMapping("/api/v1/notifications/mail")
	MailSetting mail(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody MailChange body) {
		newsMail.enable(user.id(), body.enabled());
		return new MailSetting(body.enabled());
	}

	/** Всё прочитано. Прочитал — значит, и видел: отметка «видел» нужна рассылке писем ({@link NewsMail}). */
	@PostMapping("/api/v1/notifications/read")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void read(@AuthenticationPrincipal CurrentUser user) {
		jdbc.sql("""
				update notifications set read_at = :now, seen_at = coalesce(seen_at, :now)
				where user_id = :user and read_at is null""")
			.param("user", user.id())
			.param("now", OffsetDateTime.now(clock))
			.update();
	}

	@EventListener
	void on(PasswordResetByCode event) {
		notifications.send(event.userId(), "password.reset_by_code", null);
	}

	@EventListener
	void on(ProfileApproved event) {
		toOwner(event.profileId(), "profile.approved", event.profileId());
	}

	@EventListener
	void on(ProfileReturned event) {
		toOwner(event.profileId(), "profile.returned", event.profileId());
	}

	/** Обоим в паре — одно и то же сообщение; причина закрытия в нём не называется. */
	@EventListener
	void on(PairChanged event) {
		var code = "pair." + event.what().toLowerCase(Locale.ROOT);
		toOwner(event.maleProfileId(), code, event.pairId());
		toOwner(event.femaleProfileId(), code, event.pairId());
	}

	/** Одному из двоих: вопрос о сватовстве или «менеджер не дозвонился». Второй человек его не получает. */
	@EventListener
	void on(PairNotice event) {
		toOwner(event.toProfileId(), "pair." + event.what().toLowerCase(Locale.ROOT), event.pairId());
	}

	/** Аккаунт удалён — его сообщения читать больше некому, и писать о них тоже. */
	@EventListener
	void on(AccountDeleted event) {
		jdbc.sql("delete from notifications where user_id = :user").param("user", event.userId()).update();
		newsMail.forget(event.userId());
	}

	private void toOwner(long profileId, String code, long subject) {
		profiles.summary(profileId)
			.map(Profiles.Summary::ownerUserId)
			.ifPresent(owner -> notifications.send(owner, code, subject));
	}

}
