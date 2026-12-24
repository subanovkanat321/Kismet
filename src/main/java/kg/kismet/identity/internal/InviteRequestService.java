package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/**
 * Заявка на приглашение: человек, у которого нет кода, оставляет имя и телефон, менеджер того же
 * пола перезванивает и выдаёт код — или отклоняет заявку.
 * <p>
 * Форма открыта всем, поэтому защищена со всех сторон: с одного номера — одна открытая заявка,
 * всего открытых — не больше {@code kismet.invite-requests.max-open}, частоту с одного адреса
 * ограничивает nginx. Ответ на повторную заявку тот же, что на первую, а на номер, который уже
 * зарегистрирован, — тот же, что на новый: по форме нельзя узнать, есть ли человек на сайте.
 */
@Service
class InviteRequestService {

	private static final Logger log = LoggerFactory.getLogger(InviteRequestService.class);

	/** Имя: буквы любого алфавита, между ними — пробел, дефис или апостроф. Ни цифр, ни ссылок. */
	private static final Pattern NAME = Pattern.compile("\\p{L}+(?:[ '’\\-]\\p{L}+){0,3}");

	private static final int NAME_MIN = 2;

	private static final int NAME_MAX = 40;

	/**
	 * @param registered этот номер уже есть на сайте: человеку, скорее всего, нужна помощь со входом,
	 * а не новый код
	 */
	record Item(long id, Sex sex, String name, String phone, boolean invited, OffsetDateTime createdAt,
			OffsetDateTime handledAt, String code, OffsetDateTime codeExpiresAt, boolean registered) {
	}

	private final InviteRequestRepository requests;

	private final InviteRepository invites;

	private final UserRepository users;

	private final DataProtection protection;

	private final AuditLog audit;

	private final Clock clock;

	private final TransactionTemplate transactions;

	private final Duration inviteValidFor;

	private final Duration keepFor;

	private final int maxOpen;

	InviteRequestService(InviteRequestRepository requests, InviteRepository invites, UserRepository users,
			DataProtection protection, AuditLog audit, Clock clock, TransactionTemplate transactions,
			@Value("${kismet.invites.valid-for}") Duration inviteValidFor,
			@Value("${kismet.invite-requests.keep-for}") Duration keepFor,
			@Value("${kismet.invite-requests.max-open}") int maxOpen) {
		this.requests = requests;
		this.invites = invites;
		this.users = users;
		this.protection = protection;
		this.audit = audit;
		this.clock = clock;
		this.transactions = transactions;
		this.inviteValidFor = inviteValidFor;
		this.keepFor = keepFor;
		this.maxOpen = maxOpen;
	}

	/**
	 * @param trap поле, которого человек на странице не видит. Его заполняют только программы,
	 * рассылающие мусор по всем формам подряд: такую «заявку» принимаем на словах и не сохраняем
	 */
	void submit(String rawName, String rawPhone, Sex sex, boolean consent, String trap) {
		var name = name(rawName);
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		if (!consent) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		}
		if (trap != null && !trap.isBlank()) {
			return;
		}
		// Очередь не резиновая: тысячи мусорных заявок закрыли бы настоящие и заняли бы базу
		if (requests.countOpen() >= maxOpen) {
			throw ApiProblem.exception(HttpStatus.SERVICE_UNAVAILABLE, "invite_request.later");
		}
		requests.insert(sex, protection.seal(name, nameContext()), protection.seal(phone.value(), phoneContext()),
				index(phone), OffsetDateTime.now(clock));
	}

	List<Item> queue(CurrentUser manager) {
		var rows = requests.queue(scope(manager), manager.id());
		var phones = rows.stream().map(row -> protection.open(row.phoneSealed(), phoneContext())).toList();
		var registered = registered(phones);
		return java.util.stream.IntStream.range(0, rows.size()).mapToObj(n -> {
			var row = rows.get(n);
			return new Item(row.id(), row.sex(), protection.open(row.nameSealed(), nameContext()), phones.get(n),
					row.invited(), row.createdAt(), row.handledAt(), row.inviteCode(), row.inviteExpiresAt(),
					registered.contains(hex(protection.index(phones.get(n)))));
		}).toList();
	}

	/** Менеджер поговорил с человеком и выдаёт ему код приглашения. */
	InviteRepository.Invite invite(CurrentUser manager, long id) {
		var now = OffsetDateTime.now(clock);
		var expires = now.plus(inviteValidFor);
		// Код, отметка в заявке и запись в журнале — одной транзакцией: если заявку уже обработал
		// другой менеджер, лишний код не остаётся
		var code = transactions.execute(tx -> {
			var created = invites.create(manager.id(), now, expires);
			if (!requests.markInvited(id, scope(manager), manager.id(), created, now)) {
				throw gone();
			}
			audit.record(manager.id(), "invite_request.invited", "invite_request", id);
			return created;
		});
		return new InviteRepository.Invite(code, now, expires, false);
	}

	void decline(CurrentUser manager, long id) {
		transactions.executeWithoutResult(tx -> {
			if (!requests.markDeclined(id, scope(manager), manager.id(), OffsetDateTime.now(clock))) {
				throw gone();
			}
			audit.record(manager.id(), "invite_request.declined", "invite_request", id);
		});
	}

	/** Раз в час: заявки старше срока хранения удаляются целиком, что бы с ними ни было. */
	@Scheduled(fixedDelay = 3_600_000, initialDelay = 180_000)
	void forget() {
		int deleted = requests.deleteOlderThan(OffsetDateTime.now(clock).minus(keepFor));
		if (deleted > 0) {
			log.info("Заявки на приглашение: стёрто по сроку {}", deleted);
		}
	}

	/** Менеджер ведёт заявки своего пола, главный менеджер — все. */
	private static Sex scope(CurrentUser manager) {
		return manager.role() == Role.CHIEF_MANAGER ? null : manager.managesSex();
	}

	private static String name(String raw) {
		var name = String.valueOf(raw).strip().replaceAll("\\s+", " ");
		if (name.length() < NAME_MIN || name.length() > NAME_MAX || !NAME.matcher(name).matches()) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "name.invalid");
		}
		return name;
	}

	/** Какие из этих номеров уже принадлежат аккаунтам: один запрос на всю очередь. */
	private Set<String> registered(List<String> phones) {
		if (phones.isEmpty()) {
			return Set.of();
		}
		return users.phoneIndexesAmong(phones.stream().map(protection::index).toList())
			.stream()
			.map(InviteRequestService::hex)
			.collect(Collectors.toSet());
	}

	private static String hex(byte[] bytes) {
		return HexFormat.of().formatHex(bytes);
	}

	private byte[] index(PhoneNumber phone) {
		return protection.index("invite-request:" + phone.value());
	}

	static String nameContext() {
		return "invite_requests.name";
	}

	static String phoneContext() {
		return "invite_requests.phone";
	}

	private static RuntimeException gone() {
		return ApiProblem.exception(HttpStatus.CONFLICT, "invite_request.gone");
	}

}
