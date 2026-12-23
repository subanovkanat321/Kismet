package kg.kismet.consent;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;

/** Согласия человека. Другие модули спрашивают здесь, можно ли хранить данные по цели. */
@Service
public class Consents {

	private final JdbcClient jdbc;

	private final Clock clock;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	Consents(JdbcClient jdbc, Clock clock, AuditLog audit, ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.audit = audit;
		this.events = events;
	}

	/** Текст согласия в действующей (последней) версии. */
	public record Text(Purpose purpose, int version, String textRu, String textKy) {
	}

	/** Действующее согласие человека. */
	public record Given(Purpose purpose, int version, OffsetDateTime givenAt) {
	}

	public List<Text> currentTexts() {
		return jdbc.sql("""
				select t.purpose, t.version, t.text_ru, t.text_ky from consent_texts t
				where t.version = (select max(version) from consent_texts where purpose = t.purpose)
				order by t.purpose""")
			.query((rs, n) -> new Text(Purpose.valueOf(rs.getString(1)), rs.getInt(2), rs.getString(3), rs.getString(4)))
			.list();
	}

	public List<Given> of(long userId) {
		return jdbc.sql("select purpose, version, given_at from consents where user_id = :user and withdrawn_at is null order by purpose")
			.param("user", userId)
			.query((rs, n) -> new Given(Purpose.valueOf(rs.getString(1)), rs.getInt(2),
					rs.getObject(3, OffsetDateTime.class)))
			.list();
	}

	public boolean has(long userId, Purpose purpose) {
		return granted(userId).contains(purpose);
	}

	public Set<Purpose> granted(long userId) {
		return of(userId).stream().map(Given::purpose).collect(Collectors.toSet());
	}

	/** Даёт согласие на действующие версии текстов. Повторное согласие на ту же цель ничего не меняет. */
	@Transactional
	public void give(long userId, Collection<Purpose> purposes) {
		for (var purpose : Set.copyOf(purposes)) {
			var added = jdbc.sql("""
					insert into consents (user_id, purpose, version, given_at)
					select :user, :purpose, max(version), :now from consent_texts where purpose = :purpose
					on conflict (user_id, purpose) where withdrawn_at is null do nothing""")
				.param("user", userId)
				.param("purpose", purpose.name())
				.param("now", OffsetDateTime.now(clock))
				.update();
			if (added > 0) {
				audit.record(userId, "consent.given", "consent." + purpose, userId);
			}
		}
	}

	/**
	 * Отозвать согласие заново: оно было отозвано, но вернулось с резервной копией базы (журнал
	 * удалений). Согласие, данное после записанного отзыва, не трогается: человек дал его снова.
	 *
	 * @return {@code true} — согласие вернулось и отозвано заново
	 */
	@Transactional
	public boolean withdrawAgain(long userId, Purpose purpose, OffsetDateTime withdrawnAt) {
		boolean returned = jdbc.sql("""
				select exists(select 1 from consents
				    where user_id = :user and purpose = :purpose and withdrawn_at is null and given_at < :at)""")
			.param("user", userId)
			.param("purpose", purpose.name())
			.param("at", withdrawnAt)
			.query(Boolean.class)
			.single();
		if (returned) {
			withdraw(userId, purpose);
		}
		return returned;
	}

	/** Отзывает согласие и сообщает модулям, чтобы стёрли данные по этой цели. */
	@Transactional
	public void withdraw(long userId, Purpose purpose) {
		var withdrawn = jdbc.sql("update consents set withdrawn_at = :now where user_id = :user and purpose = :purpose and withdrawn_at is null")
			.param("user", userId)
			.param("purpose", purpose.name())
			.param("now", OffsetDateTime.now(clock))
			.update();
		if (withdrawn > 0) {
			audit.record(userId, "consent.withdrawn", "consent." + purpose, userId);
			events.publishEvent(new ConsentWithdrawn(userId, purpose));
		}
	}

}
