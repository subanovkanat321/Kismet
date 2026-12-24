package kg.kismet.profile.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.profile.Children;
import kg.kismet.profile.Education;
import kg.kismet.profile.FutureLiving;
import kg.kismet.profile.Language;
import kg.kismet.profile.PreferredLanguage;
import kg.kismet.profile.LifeValue;
import kg.kismet.profile.MaritalStatus;
import kg.kismet.profile.OwnMeans;
import kg.kismet.profile.PartnerMeans;
import kg.kismet.profile.ProfileDraft;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles.Summary;
import kg.kismet.profile.ReadyToMarry;
import kg.kismet.profile.Region;
import kg.kismet.profile.ReligionLevel;
import kg.kismet.profile.WorkField;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.Sex;
import kg.kismet.shared.SqlArray;

@Repository
public class ProfileRepository {

	/** Служебные сведения об анкете для её владельца. */
	record Meta(long id, ProfileStatus status, String returnReason, boolean hidden, boolean claimed,
			OffsetDateTime claimExpiresAt) {
	}

	private static final String SUMMARY = "id, owner_user_id, representative_user_id, status, sex, hidden";

	private final JdbcClient jdbc;

	private final DataProtection protection;

	ProfileRepository(JdbcClient jdbc, DataProtection protection) {
		this.jdbc = jdbc;
		this.protection = protection;
	}

	long insertOwn(long ownerUserId, OffsetDateTime now) {
		return jdbc.sql("insert into profiles (owner_user_id, created_at) values (:owner, :now) returning id")
			.param("owner", ownerUserId)
			.param("now", now)
			.query(Long.class)
			.single();
	}

	long insertForRelative(long representativeUserId, String phoneSealed, byte[] phoneIndex, OffsetDateTime now,
			OffsetDateTime claimExpiresAt) {
		return jdbc.sql("""
				insert into profiles (representative_user_id, owner_phone_sealed, owner_phone_index, created_at, claim_expires_at)
				values (:rep, :sealed, :index, :now, :expires) returning id""")
			.param("rep", representativeUserId)
			.param("sealed", phoneSealed)
			.param("index", phoneIndex)
			.param("now", now)
			.param("expires", claimExpiresAt)
			.query(Long.class)
			.single();
	}

	public Optional<Summary> findSummary(long id) {
		return jdbc.sql("select " + SUMMARY + " from profiles where id = :id").param("id", id).query(ProfileRepository::summary).optional();
	}

	/** Сводки сразу нескольких анкет, по номеру анкеты. Один запрос на любой по длине список. */
	public Map<Long, Summary> findSummaries(Collection<Long> ids) {
		return jdbc.sql("select " + SUMMARY + " from profiles where id = any(cast(:ids as bigint[]))")
			.param("ids", SqlArray.of(ids))
			.query(ProfileRepository::summary)
			.list()
			.stream()
			.collect(Collectors.toMap(Summary::id, summary -> summary));
	}

	public Optional<Summary> findByOwner(long userId) {
		return jdbc.sql("select " + SUMMARY + " from profiles where owner_user_id = :user")
			.param("user", userId)
			.query(ProfileRepository::summary)
			.optional();
	}

	/** Номер анкеты по номеру её владельца. */
	public Map<Long, Long> findIdsByOwners(Collection<Long> userIds) {
		var ids = new HashMap<Long, Long>();
		jdbc.sql("select owner_user_id, id from profiles where owner_user_id in (:users)")
			.param("users", userIds)
			.query((rs, n) -> ids.put(rs.getLong(1), rs.getLong(2)))
			.list();
		return ids;
	}

	/**
	 * Статус анкеты; её строка блокируется до конца транзакции. «for no key update» — та же блокировка,
	 * что берёт обычный UPDATE: смена статуса и вторая такая же операция ждут, а вставка строк,
	 * которые на анкету ссылаются (ответы, фото), — нет.
	 */
	public Optional<ProfileStatus> lockStatus(long id) {
		return jdbc.sql("select status from profiles where id = :id for no key update")
			.param("id", id)
			.query((rs, n) -> ProfileStatus.valueOf(rs.getString(1)))
			.optional();
	}

	List<Summary> findByRepresentative(long userId) {
		return jdbc.sql("select " + SUMMARY + " from profiles where representative_user_id = :user order by id")
			.param("user", userId)
			.query(ProfileRepository::summary)
			.list();
	}

	Optional<Meta> findMeta(long id) {
		return jdbc.sql("select id, status, return_reason, hidden, owner_user_id is not null, claim_expires_at from profiles where id = :id")
			.param("id", id)
			.query((rs, n) -> new Meta(rs.getLong(1), ProfileStatus.valueOf(rs.getString(2)), rs.getString(3),
					rs.getBoolean(4), rs.getBoolean(5), rs.getObject(6, OffsetDateTime.class)))
			.optional();
	}

	public Optional<ProfileDraft> findDraft(long id) {
		return jdbc.sql("select * from profiles where id = :id").param("id", id).query(this::draft).optional();
	}

	void saveDraft(long id, ProfileDraft d) {
		jdbc.sql("""
				update profiles set name = :name, sex = :sex, birth_date = :birthDate, height_cm = :height, weight_kg = :weight,
				    region = :region, district = :district, birth_region = :birthRegion, education = :education, school = :school,
				    work_field = :workField, occupation = :occupation, languages = cast(:languages as text[]),
				    preferred_language = :preferredLanguage,
				    marital_status = :marital, children = :children, ready_to_marry = :ready, future_living = :future,
				    top_values = cast(:topValues as text[]), own_means = :ownMeans, partner_means = :partnerMeans,
				    partner_age_from = :ageFrom, partner_age_to = :ageTo, partner_marital = cast(:partnerMarital as text[]),
				    partner_with_children = :withChildren, partner_religion_sealed = :religion,
				    partner_regions = cast(:partnerRegions as text[]), about = :about, health_sealed = :health
				where id = :id""")
			.param("id", id)
			.param("name", d.name())
			.param("sex", name(d.sex()))
			.param("birthDate", d.birthDate())
			.param("height", d.heightCm())
			.param("weight", d.weightKg())
			.param("region", name(d.region()))
			.param("district", d.district())
			.param("birthRegion", name(d.birthRegion()))
			.param("education", name(d.education()))
			.param("school", d.school())
			.param("workField", name(d.workField()))
			.param("occupation", d.occupation())
			.param("languages", array(d.languages()))
			.param("preferredLanguage", name(d.preferredLanguage()))
			.param("marital", name(d.maritalStatus()))
			.param("children", name(d.children()))
			.param("ready", name(d.readyToMarry()))
			.param("future", name(d.futureLiving()))
			.param("topValues", array(d.topValues()))
			.param("ownMeans", name(d.ownMeans()))
			.param("partnerMeans", name(d.partnerMeans()))
			.param("ageFrom", d.partnerAgeFrom())
			.param("ageTo", d.partnerAgeTo())
			.param("partnerMarital", array(d.partnerMarital()))
			.param("withChildren", d.partnerWithChildren())
			.param("religion", d.partnerReligionLevels() == null ? null
					: protection.seal(array(d.partnerReligionLevels()), religionContext(id)))
			.param("partnerRegions", array(d.partnerRegions()))
			.param("about", d.about())
			.param("health", d.healthNote() == null || d.healthNote().isBlank() ? null
					: protection.seal(d.healthNote(), healthContext(id)))
			.update();
	}

	/** Меняет статус, только если он сейчас один из ожидаемых: два одновременных запроса не пройдут оба. */
	boolean changeStatus(long id, Collection<ProfileStatus> from, ProfileStatus to, String returnReason,
			OffsetDateTime now) {
		return jdbc.sql("""
				update profiles set status = :to, return_reason = :reason,
				    submitted_at = case when :to = 'SUBMITTED' then :now else submitted_at end,
				    approved_at = case when :to = 'APPROVED' then :now else approved_at end
				where id = :id and status = any(cast(:from as text[]))""")
			.param("id", id)
			.param("to", to.name())
			.param("reason", returnReason)
			.param("now", now)
			.param("from", array(from))
			.update() == 1;
	}

	public void setHiddenBySystem(long id, boolean hidden) {
		setHidden(id, hidden);
	}

	void setHidden(long id, boolean hidden) {
		jdbc.sql("update profiles set hidden = :hidden where id = :id").param("id", id).param("hidden", hidden).update();
	}

	void clearHealth(long ownerUserId) {
		jdbc.sql("update profiles set health_sealed = null where owner_user_id = :user").param("user", ownerUserId).update();
	}

	void clearPartnerReligion(long ownerUserId) {
		jdbc.sql("update profiles set partner_religion_sealed = null where owner_user_id = :user")
			.param("user", ownerUserId)
			.update();
	}

	// --- анкета родственника

	record Claim(long profileId, String ownerPhoneSealed, OffsetDateTime expiresAt) {
	}

	/** Тот же телефон указан ещё в одной анкете от родственника. */
	boolean phoneInOtherClaim(long profileId) {
		return jdbc.sql("""
				select exists(select 1 from profiles mine join profiles other
				    on other.owner_phone_index = mine.owner_phone_index and other.id <> mine.id
				    where mine.id = :id)""").param("id", profileId).query(Boolean.class).single();
	}

	Optional<Claim> findUnclaimed(long profileId) {
		return jdbc.sql("select id, owner_phone_sealed, claim_expires_at from profiles where id = :id and owner_user_id is null")
			.param("id", profileId)
			.query(ProfileRepository::claim)
			.optional();
	}

	/** Новая ссылка: прежняя перестаёт работать, счёт писем с кодом начинается заново. */
	void setClaimToken(long profileId, byte[] tokenHash) {
		jdbc.sql("update profiles set claim_token_hash = :hash, claim_codes_sent = 0 where id = :id and owner_user_id is null")
			.param("id", profileId)
			.param("hash", tokenHash)
			.update();
	}

	/** Сколько раз по одной ссылке можно попросить код на почту. */
	static final int MAX_CLAIM_CODES = 10;

	/**
	 * По ссылке просят ещё один код на почту. Счёт и проверка — одной командой: десять запросов сразу
	 * не отправят двадцать писем.
	 *
	 * @return {@code false} — письма по этой ссылке кончились
	 */
	boolean countClaimCode(long profileId) {
		return jdbc.sql("""
				update profiles set claim_codes_sent = claim_codes_sent + 1
				where id = :id and owner_user_id is null and claim_codes_sent < :max""")
			.param("id", profileId)
			.param("max", MAX_CLAIM_CODES)
			.update() == 1;
	}

	/** Письмо не ушло: в счёт оно не идёт. */
	void uncountClaimCode(long profileId) {
		jdbc.sql("update profiles set claim_codes_sent = claim_codes_sent - 1 where id = :id and claim_codes_sent > 0")
			.param("id", profileId)
			.update();
	}

	Optional<Claim> findByClaimToken(byte[] tokenHash, OffsetDateTime now) {
		return jdbc.sql("""
				select id, owner_phone_sealed, claim_expires_at from profiles
				where claim_token_hash = :hash and owner_user_id is null and claim_expires_at > :now""")
			.param("hash", tokenHash)
			.param("now", now)
			.query(ProfileRepository::claim)
			.optional();
	}

	/** Человек принял анкету: она становится его, ссылка и копия телефона больше не нужны. */
	boolean claim(long profileId, long ownerUserId) {
		return jdbc.sql("""
				update profiles set owner_user_id = :owner, claim_token_hash = null, claim_expires_at = null,
				    owner_phone_sealed = null, owner_phone_index = null
				where id = :id and owner_user_id is null""").param("id", profileId).param("owner", ownerUserId).update() == 1;
	}

	public List<Long> findApprovedVisible(Sex sex) {
		return jdbc.sql("select id from profiles where status = 'APPROVED' and not hidden and sex = :sex order by id")
			.param("sex", sex.name())
			.query(Long.class)
			.list();
	}

	public Map<Sex, Integer> countApproved() {
		var counts = new java.util.EnumMap<Sex, Integer>(Sex.class);
		counts.put(Sex.MALE, 0);
		counts.put(Sex.FEMALE, 0);
		jdbc.sql("select sex, count(*) from profiles where status = 'APPROVED' group by sex")
			.query((rs, n) -> counts.put(Sex.valueOf(rs.getString(1)), rs.getInt(2)))
			.list();
		return counts;
	}

	/**
	 * Числа для показателей. «Ждёт проверки дольше срока» считается от того же срока, что и очередь
	 * менеджера ({@link ReviewService#REVIEW_PERIOD}), и по часам приложения, а не базы.
	 */
	public Map<String, Integer> stats(OffsetDateTime now) {
		var stats = new java.util.LinkedHashMap<String, Integer>();
		jdbc.sql("""
				select count(*), count(*) filter (where submitted_at is not null),
				       count(*) filter (where status = 'APPROVED'),
				       count(*) filter (where status = 'APPROVED' and sex = 'MALE'),
				       count(*) filter (where status = 'APPROVED' and sex = 'FEMALE'),
				       count(*) filter (where status = 'SUBMITTED' and submitted_at < :deadline)
				from profiles""")
			.param("deadline", now.minus(ReviewService.REVIEW_PERIOD))
			.query((rs, n) -> {
				stats.put("profiles", rs.getInt(1));
				stats.put("submitted", rs.getInt(2));
				stats.put("approved", rs.getInt(3));
				stats.put("approvedMen", rs.getInt(4));
				stats.put("approvedWomen", rs.getInt(5));
				stats.put("reviewsOverdue", rs.getInt(6));
				return 0;
			})
			.single();
		return stats;
	}

	/** Строка очереди менеджера. */
	record Queued(long id, Sex sex, OffsetDateTime at) {
	}

	/** Анкеты на проверке, старые первыми. {@code sex == null} — обоих полов (главный менеджер). */
	List<Queued> findSubmitted(Sex sex) {
		return jdbc.sql("""
				select id, sex, submitted_at from profiles
				where status = 'SUBMITTED' and (cast(:sex as text) is null or sex = :sex) order by submitted_at""")
			.param("sex", sex == null ? null : sex.name())
			.query((rs, n) -> new Queued(rs.getLong(1), Sex.valueOf(rs.getString(2)),
					rs.getObject(3, OffsetDateTime.class)))
			.list();
	}

	/** Анкеты от родственников, которым ещё нужно отправить ссылку или дождаться ответа. */
	List<Queued> findAwaitingClaim(Sex sex) {
		return jdbc.sql("""
				select id, sex, claim_expires_at from profiles
				where owner_user_id is null and (cast(:sex as text) is null or sex is null or sex = :sex)
				order by claim_expires_at""")
			.param("sex", sex == null ? null : sex.name())
			.query((rs, n) -> new Queued(rs.getLong(1), rs.getString(2) == null ? null : Sex.valueOf(rs.getString(2)),
					rs.getObject(3, OffsetDateTime.class)))
			.list();
	}

	List<Long> findExpiredClaims(OffsetDateTime now) {
		return jdbc.sql("select id from profiles where owner_user_id is null and claim_expires_at <= :now")
			.param("now", now)
			.query(Long.class)
			.list();
	}

	Optional<OffsetDateTime> createdAt(long profileId) {
		return jdbc.sql("select created_at from profiles where id = :id").param("id", profileId).query(OffsetDateTime.class).optional();
	}

	/** Есть ли анкета с этим номером, созданная именно в этот момент (а не новая с тем же номером). */
	boolean existsCreatedAt(long profileId, OffsetDateTime createdAt) {
		return jdbc.sql("select count(*) from profiles where id = :id and created_at = :at")
			.param("id", profileId)
			.param("at", createdAt)
			.query(Integer.class)
			.single() > 0;
	}

	void detachRepresentative(long userId) {
		jdbc.sql("update profiles set representative_user_id = null where representative_user_id = :user")
			.param("user", userId)
			.update();
	}

	boolean delete(long profileId) {
		return jdbc.sql("delete from profiles where id = :id").param("id", profileId).update() == 1;
	}

	static String phoneContext() {
		return "profiles.owner_phone";
	}

	private static String healthContext(long id) {
		return "profiles.health:" + id;
	}

	private static String religionContext(long id) {
		return "profiles.partner_religion:" + id;
	}

	private static Summary summary(ResultSet rs, int n) throws SQLException {
		var sex = rs.getString("sex");
		return new Summary(rs.getLong("id"), (Long) rs.getObject("owner_user_id"),
				(Long) rs.getObject("representative_user_id"), ProfileStatus.valueOf(rs.getString("status")),
				sex == null ? null : Sex.valueOf(sex), rs.getBoolean("hidden"));
	}

	private static Claim claim(ResultSet rs, int n) throws SQLException {
		return new Claim(rs.getLong(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class));
	}

	private ProfileDraft draft(ResultSet rs, int n) throws SQLException {
		long id = rs.getLong("id");
		var religion = rs.getString("partner_religion_sealed");
		var health = rs.getString("health_sealed");
		return new ProfileDraft(rs.getString("name"), one(Sex.class, rs.getString("sex")),
				rs.getObject("birth_date", LocalDate.class), (Integer) rs.getObject("height_cm"),
				(Integer) rs.getObject("weight_kg"), one(Region.class, rs.getString("region")), rs.getString("district"),
				one(Region.class, rs.getString("birth_region")), one(Education.class, rs.getString("education")),
				rs.getString("school"), one(WorkField.class, rs.getString("work_field")), rs.getString("occupation"),
				many(Language.class, rs, "languages"), one(PreferredLanguage.class, rs.getString("preferred_language")),
				one(MaritalStatus.class, rs.getString("marital_status")),
				one(Children.class, rs.getString("children")), one(ReadyToMarry.class, rs.getString("ready_to_marry")),
				one(FutureLiving.class, rs.getString("future_living")), many(LifeValue.class, rs, "top_values"),
				one(OwnMeans.class, rs.getString("own_means")), one(PartnerMeans.class, rs.getString("partner_means")),
				(Integer) rs.getObject("partner_age_from"), (Integer) rs.getObject("partner_age_to"),
				many(MaritalStatus.class, rs, "partner_marital"), (Boolean) rs.getObject("partner_with_children"),
				religion == null ? null : parse(ReligionLevel.class, protection.open(religion, religionContext(id))),
				many(Region.class, rs, "partner_regions"), rs.getString("about"),
				health == null ? null : protection.open(health, healthContext(id)));
	}

	private static String name(Enum<?> value) {
		return value == null ? null : value.name();
	}

	/** Множество значений как текст массива Postgres: {A,B}. Имена перечислений — только буквы и «_». */
	private static String array(Collection<? extends Enum<?>> values) {
		return values == null ? null
				: values.stream().map(Enum::name).sorted().collect(Collectors.joining(",", "{", "}"));
	}

	private static <E extends Enum<E>> E one(Class<E> type, String value) {
		return value == null ? null : Enum.valueOf(type, value);
	}

	private static <E extends Enum<E>> Set<E> many(Class<E> type, ResultSet rs, String column) throws SQLException {
		var array = rs.getArray(column);
		if (array == null) {
			return null;
		}
		return Arrays.stream((String[]) array.getArray())
			.map(value -> Enum.valueOf(type, value))
			.collect(Collectors.toCollection(() -> EnumSet.noneOf(type)));
	}

	private static <E extends Enum<E>> Set<E> parse(Class<E> type, String text) {
		var body = text.substring(1, text.length() - 1);
		return body.isEmpty() ? EnumSet.noneOf(type)
				: Arrays.stream(body.split(","))
					.map(value -> Enum.valueOf(type, value))
					.collect(Collectors.toCollection(() -> EnumSet.noneOf(type)));
	}

}
