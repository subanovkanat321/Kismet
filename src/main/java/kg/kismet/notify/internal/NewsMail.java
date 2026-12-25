package kg.kismet.notify.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import kg.kismet.identity.Accounts;
import kg.kismet.mail.MailNotSent;
import kg.kismet.mail.Mailer;

/**
 * Письмо «В кабинете есть новости». О взаимном интересе, открытых телефонах, решении менеджера
 * человек узнаёт из сообщения в кабинете; если он туда не заходит, пара закроется по сроку, а он
 * так и не узнает, что его ждали. Письмо зовёт на сайт — и только: кто и что, в нём не сказано.
 * <p>
 * У каждого сообщения две отметки. {@code seen_at} — человек о сообщении знает: увидел на сайте,
 * что оно есть (значок у слова «Сообщения»), или сам его вызвал своим действием.
 * {@code settled_at} — вопрос о письме закрыт: письмо ушло или писать было некому. Пока обе пусты,
 * человеку пора написать. Правила — в запросе {@link #claimNext}:
 * <ul>
 * <li>письмо уходит, когда сообщение пролежало без отметок {@code kismet.news-mail.after}
 * (полчаса): человек, который сейчас на сайте, успевает увидеть его сам;</li>
 * <li>о сообщении, о котором уже написали, второй раз не пишут;</li>
 * <li>пока человек не был на сайте после письма, следующее уйдёт не раньше чем через
 * {@code kismet.news-mail.every} (сутки);</li>
 * <li>письма можно выключить в настройках;</li>
 * <li>почта не приняла письмо — этому человеку напишут через час, а проход на этом кончается:
 * чаще всего не отвечает сам почтовый сервер. В следующих проходах такой человек идёт последним.</li>
 * </ul>
 * Письмо отправляет задача по расписанию, а не само действие, породившее сообщение: взаимный
 * интерес не должен ждать почтовый сервер и тем более не должен сорваться из-за него. Всё
 * состояние — в базе (отметки у сообщений и таблица {@code news_mail}), перезапуск ничего не теряет.
 */
@Component
class NewsMail {

	/** Почта не приняла письмо — следующая попытка этому человеку не раньше чем через час. */
	static final Duration RETRY_AFTER = Duration.ofHours(1);

	/** Сколько людей за один проход. Проход идёт каждые несколько минут, так что это ещё и потолок скорости. */
	static final int BATCH = 50;

	private static final Logger log = LoggerFactory.getLogger(NewsMail.class);

	private final JdbcClient jdbc;

	private final Accounts accounts;

	private final Mailer mailer;

	private final Clock clock;

	private final String brand;

	private final String siteUrl;

	private final Duration after;

	private final Duration every;

	NewsMail(JdbcClient jdbc, Accounts accounts, Mailer mailer, Clock clock, @Value("${kismet.brand}") String brand,
			@Value("${kismet.site-url}") String siteUrl, @Value("${kismet.news-mail.after}") Duration after,
			@Value("${kismet.news-mail.every}") Duration every) {
		this.jdbc = jdbc;
		this.accounts = accounts;
		this.mailer = mailer;
		this.clock = clock;
		this.brand = brand;
		this.siteUrl = siteUrl;
		this.after = after;
		this.every = every;
	}

	/**
	 * Сколько у человека непрочитанных сообщений. Раз он об этом спросил, он на сайте и видит это
	 * число у слова «Сообщения»: письмо об этих сообщениях ему уже не нужно.
	 * <p>
	 * Счёт и отметка — один запрос, и видят они одни и те же строки: отмечены ровно те сообщения,
	 * которые сосчитаны. Сообщение, появившееся мгновением позже, в число не вошло и отметку
	 * не получило — о нём напишут.
	 */
	int unreadSeenBy(long userId) {
		return jdbc.sql("""
				with seen as (
				    update notifications set seen_at = :now
				    where user_id = :user and read_at is null and seen_at is null
				)
				select count(*) from notifications where user_id = :user and read_at is null""")
			.param("user", userId)
			.param("now", OffsetDateTime.now(clock))
			.query(Integer.class)
			.single();
	}

	/** Включены ли письма. Пока человек ничего не менял — включены. */
	boolean enabled(long userId) {
		return jdbc.sql("select enabled from news_mail where user_id = :user")
			.param("user", userId)
			.query(Boolean.class)
			.optional()
			.orElse(true);
	}

	void enable(long userId, boolean enabled) {
		jdbc.sql("""
				insert into news_mail (user_id, enabled) values (:user, :enabled)
				on conflict (user_id) do update set enabled = :enabled""")
			.param("user", userId)
			.param("enabled", enabled)
			.update();
	}

	/** Аккаунт удалён: писать некому. */
	void forget(long userId) {
		jdbc.sql("delete from news_mail where user_id = :user").param("user", userId).update();
	}

	/**
	 * Раз в несколько минут: написать тем, кому пора. Транзакции здесь нет нарочно: соединение
	 * с базой не должно ждать почтовый сервер.
	 * <p>
	 * Людей берём по одному, и каждого — заново из базы прямо перед его письмом: кто успел увидеть
	 * сообщение на сайте, пока уходили письма другим, письма уже не получит.
	 *
	 * @return скольким людям письмо ушло или оказалось не нужно
	 */
	@Scheduled(fixedDelayString = "${kismet.news-mail.check-every}",
			initialDelayString = "${kismet.news-mail.check-every}")
	int deliver() {
		// На ноутбуке почты обычно нет: не пытаемся и попыток не записываем
		if (!mailer.ready()) {
			return 0;
		}
		int done = 0;
		while (done < BATCH) {
			var now = OffsetDateTime.now(clock);
			var next = claimNext(now);
			if (next.isEmpty()) {
				break;
			}
			long userId = next.get();
			var mailbox = accounts.participantMailbox(userId);
			if (mailbox.isEmpty()) {
				// Писать некому: аккаунт закрыт или удалён, либо это сотрудник (кабинета участника, куда
				// зовёт письмо, у него нет). К этим сообщениям больше не возвращаемся, но письмом это
				// не считаем: откроют аккаунт снова — о новом сообщении напишут через полчаса
				nobodyToWrite(userId, now);
				done++;
				continue;
			}
			var letter = NewsLetters.of(brand, siteUrl, mailbox.get().language());
			try {
				mailer.send(mailbox.get().email(), letter.subject(), letter.text());
			}
			catch (MailNotSent e) {
				// Чаще всего не отвечает сам почтовый сервер, и остальным письмам сейчас тоже не уйти.
				// Этому человеку напишем через час, остальным — в следующий проход
				log.warn("Письмо о новостях не отправлено: {}. Остальные письма — в следующий проход", e.getMessage());
				return done;
			}
			sent(userId, now);
			done++;
		}
		return done;
	}

	/**
	 * Найти следующего, кому пора написать, и занять его под письмо — одним запросом: между «пора»
	 * и «занят» нет зазора, в который человек успел бы увидеть сообщение или его занял бы другой проход.
	 * <p>
	 * Отметка о попытке ставится до отправки. Если приложение упадёт посреди отправки, письмо
	 * не уйдёт второй раз сразу же — только через час. Если приложение запущено в двух экземплярах,
	 * второй не возьмёт человека, которого занял первый или которому первый только что написал:
	 * строку {@code news_mail} он увидит уже изменённой и отступит.
	 *
	 * @return кому писать; пусто — писать некому или человека только что занял другой проход
	 */
	private Optional<Long> claimNext(OffsetDateTime now) {
		return jdbc.sql("""
				with next as (
				    select n.user_id, max(m.sent_at) as sent_at
				    from notifications n
				    left join news_mail m on m.user_id = n.user_id
				    -- человек о сообщении не знает, и о нём ещё не писали
				    where n.read_at is null
				      and n.seen_at is null
				      and n.settled_at is null
				      -- и оно пролежало достаточно: человек на сайте успел бы увидеть его сам
				      and n.created_at <= :ripe
				      and coalesce(m.enabled, true)
				      -- после прошлого письма человек на сайте не был — не чаще раза в сутки.
				      -- Был — значит, с тех пор у какого-то его сообщения появилась отметка «видел»
				      and (m.sent_at is null or m.sent_at <= :pause
				          or exists (select 1 from notifications s
				                     where s.user_id = n.user_id and s.seen_at > m.sent_at))
				      and (m.tried_at is null or m.tried_at <= :retry)
				    group by n.user_id
				    -- тот, чья прошлая попытка не удалась, — в конце очереди: проход обрывается на первой
				    -- неудаче, и один ящик, который больше не принимает письма, не должен задерживать остальных
				    order by (max(m.tried_at) is not null), min(n.created_at), n.user_id
				    limit 1
				)
				insert into news_mail (user_id, sent_at, tried_at)
				select user_id, sent_at, :now from next
				on conflict (user_id) do update set tried_at = excluded.tried_at
				-- строка могла измениться, пока шёл запрос: человек выключил письма, его занял другой
				-- проход или другой проход ему уже написал (тогда время письма уже не то, что мы видели)
				where news_mail.enabled
				  and (news_mail.tried_at is null or news_mail.tried_at <= :retry)
				  and news_mail.sent_at is not distinct from excluded.sent_at
				returning user_id""")
			.param("now", now)
			.param("ripe", now.minus(after))
			.param("pause", now.minus(every))
			.param("retry", now.minus(RETRY_AFTER))
			.query(Long.class)
			.optional();
	}

	/**
	 * Письмо ушло: обо всех сообщениях, что лежали в эту минуту, человеку сказано. Время письма
	 * и отметки у сообщений — один запрос: либо записано всё, либо ничего.
	 */
	private void sent(long userId, OffsetDateTime now) {
		jdbc.sql("""
				with letter as (
				    update news_mail set sent_at = :now, tried_at = null where user_id = :user
				)
				update notifications set settled_at = :now
				where user_id = :user and read_at is null and seen_at is null and settled_at is null
				  and created_at <= :now""")
			.param("user", userId)
			.param("now", now)
			.update();
	}

	/**
	 * Писать некому: к этим сообщениям больше не возвращаемся, человек свободен. Времени письма
	 * не трогаем — письма не было, и суточная пауза с этой минуты не начинается.
	 */
	private void nobodyToWrite(long userId, OffsetDateTime now) {
		jdbc.sql("""
				with released as (
				    update news_mail set tried_at = null where user_id = :user
				)
				update notifications set settled_at = :now
				where user_id = :user and read_at is null and seen_at is null and settled_at is null
				  and created_at <= :now""")
			.param("user", userId)
			.param("now", now)
			.update();
	}

}
