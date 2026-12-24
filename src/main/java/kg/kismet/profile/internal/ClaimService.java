package kg.kismet.profile.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Collection;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.Purpose;
import kg.kismet.identity.Accounts;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Sex;

/**
 * Анкета, начатая родственником, пока её не принял сам человек.
 * <p>
 * Ссылку человеку отправляет менеджер со своего рабочего телефона (WhatsApp) — родственник её
 * не видит. В базе хранится только хеш ссылки: по копии базы принять чужую анкету нельзя.
 * Не принял за 14 дней — анкета удаляется целиком.
 * <p>
 * Принимая анкету, человек получает аккаунт: называет свою почту (она станет логином), подтверждает
 * её кодом из письма и задаёт пароль. Телефон берётся из анкеты — его указал родственник.
 */
@Service
class ClaimService {

	private static final SecureRandom RANDOM = new SecureRandom();

	private final ProfileRepository repository;

	private final ProfileService profiles;

	private final Accounts accounts;

	private final DataProtection protection;

	private final AuditLog audit;

	private final Clock clock;

	private final TransactionTemplate transactions;

	ClaimService(ProfileRepository repository, ProfileService profiles, Accounts accounts, DataProtection protection,
			AuditLog audit, Clock clock, TransactionTemplate transactions) {
		this.transactions = transactions;
		this.repository = repository;
		this.profiles = profiles;
		this.accounts = accounts;
		this.protection = protection;
		this.audit = audit;
		this.clock = clock;
	}

	/**
	 * Ссылка и телефон, на который её отправить.
	 *
	 * @param phoneKnown человек с этим номером уже зарегистрирован, или его анкету начал ещё один
	 * родственник. Родственнику сайт этого не говорит; менеджеру стоит сначала позвонить и уточнить
	 */
	record Link(String path, String phone, OffsetDateTime expiresAt, boolean phoneKnown) {
	}

	record Info(long profileNumber, OffsetDateTime expiresAt) {
	}

	/** Менеджер получает новую ссылку (старая перестаёт работать) и телефон человека. Пишется в журнал. */
	@Transactional
	Link issueLink(CurrentUser manager, long profileId) {
		var claim = repository.findUnclaimed(profileId)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"));
		var summary = repository.findSummary(profileId).orElseThrow();
		if (!canManage(manager, summary.sex())) {
			// Тот же ответ, что и «такой анкеты нет»: менеджеру другого пола незачем знать, что она существует
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found");
		}
		var bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		repository.setClaimToken(profileId, hash(token));
		audit.record(manager.id(), "claim.link_issued", "profile", profileId);
		var phone = protection.open(claim.ownerPhoneSealed(), ProfileRepository.phoneContext());
		boolean known = accounts.phoneRegistered(new PhoneNumber(phone)) || repository.phoneInOtherClaim(profileId);
		return new Link("/claim/" + token, phone, claim.expiresAt(), known);
	}

	java.util.List<ProfileRepository.Queued> awaiting(CurrentUser manager) {
		return repository.findAwaitingClaim(manager.managesSex());
	}

	Info info(String token) {
		var claim = find(token);
		return new Info(claim.profileId(), claim.expiresAt());
	}

	/**
	 * Человек по ссылке просит код на почту, которая станет его логином. Намеренно без транзакции:
	 * письмо уходит прямо здесь, и соединение с базой в это время держать незачем.
	 * <p>
	 * Каждая просьба считается ({@link ProfileRepository#MAX_CLAIM_CODES} на одну ссылку) — и та, на
	 * которую ответ «почта занята»: иначе по одной ссылке можно было бы и рассылать письма кому угодно,
	 * и проверять, какие адреса зарегистрированы.
	 *
	 * @param language язык письма: {@code ky} или {@code ru}
	 */
	void sendCode(String token, String rawEmail, String language) {
		var claim = find(token);
		var email = parse(rawEmail);
		if (!repository.countClaimCode(claim.profileId())) {
			throw ApiProblem.exception(HttpStatus.TOO_MANY_REQUESTS, "email.too_many");
		}
		if (accounts.emailRegistered(email)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "email.taken");
		}
		try {
			accounts.sendEmailCode(email, language);
		}
		catch (RuntimeException e) {
			// Письмо не ушло (слишком часто или почта не работает) — в счёт оно не идёт
			repository.uncountClaimCode(claim.profileId());
			throw e;
		}
	}

	/**
	 * Человек принимает анкету: получает свой аккаунт (почта и пароль), анкета становится его.
	 * <p>
	 * Код из письма проверяется до транзакции: проверка тратит попытку в своей, отдельной транзакции,
	 * и вторая, открытая вокруг, держала бы ради этого лишнее соединение с базой. Аккаунт, анкета и
	 * запись в журнале — одной транзакцией; вход открывается, только когда она записана.
	 */
	void accept(String token, String rawEmail, String emailCode, String password, Collection<Purpose> consents,
			HttpServletRequest request, HttpServletResponse response) {
		var claim = find(token);
		var confirmed = accounts.confirmEmail(parse(rawEmail), emailCode)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid"));
		var phone = new PhoneNumber(protection.open(claim.ownerPhoneSealed(), ProfileRepository.phoneContext()));
		var user = transactions.execute(tx -> {
			var created = accounts.createParticipant(confirmed, phone, password, consents);
			// Пока шла проверка, анкету мог принять другой запрос или её срок вышел: тогда всё откатывается
			if (!repository.claim(claim.profileId(), created.id())) {
				throw ApiProblem.exception(HttpStatus.CONFLICT, "claim.invalid");
			}
			audit.record(created.id(), "claim.accepted", "profile", claim.profileId());
			return created;
		});
		accounts.signIn(user, request, response);
	}

	/** Человек отказывается: анкета удаляется сразу. */
	@Transactional
	void decline(String token) {
		profiles.delete(null, find(token).profileId(), "claim.declined");
	}

	/** Раз в минуту: удалить анкеты, которые человек не принял за 14 дней. */
	@Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
	@Transactional
	void deleteExpired() {
		for (long profileId : repository.findExpiredClaims(OffsetDateTime.now(clock))) {
			profiles.delete(null, profileId, "claim.expired");
		}
	}

	/**
	 * Обычное правило ({@link CurrentUser#manages}) с одной оговоркой: родственник мог ещё не указать пол,
	 * и тогда ссылку отправляет любой менеджер — как и показывает очередь (findAwaitingClaim). Иначе
	 * такие анкеты ждали бы одного главного менеджера.
	 */
	static boolean canManage(CurrentUser manager, Sex profileSex) {
		return profileSex == null ? manager.role().isStaff() : manager.manages(profileSex);
	}

	private static EmailAddress parse(String rawEmail) {
		return EmailAddress.parse(rawEmail)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "email.invalid"));
	}

	private ProfileRepository.Claim find(String token) {
		return repository.findByClaimToken(hash(token), OffsetDateTime.now(clock))
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "claim.invalid"));
	}

	private static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
