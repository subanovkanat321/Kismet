package kg.kismet.moderation.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.moderation.internal.Ladder.Kind;
import kg.kismet.moderation.internal.Ladder.Reason;
import kg.kismet.shared.SqlArray;

/**
 * Блокировки, жалобы и меры хранятся по аккаунту (user_id), а не по номеру анкеты: человек может
 * удалить анкету и завести новую, а блокировка и история мер должны остаться с ним.
 * Номера анкет в жалобе — только чтобы менеджер видел, о какой анкете шла речь.
 */
@Repository
class ModerationRepository {

	/** @param reporterUserId,targetUserId пусто только у старых жалоб на анкеты, удалённые до перехода на аккаунты */
	record Report(long id, long reporterProfileId, long targetProfileId, Long reporterUserId, Long targetUserId,
			Reason reason, String text, String status, OffsetDateTime createdAt, OffsetDateTime dueAt, Boolean justified) {
	}

	record Penalty(long id, long userId, long profileId, Kind kind, String reason, OffsetDateTime createdAt,
			OffsetDateTime until, OffsetDateTime appealUntil, String appealText, String appealStatus) {
	}

	private final JdbcClient jdbc;

	ModerationRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	// ───────────── Блокировки ─────────────

	void block(long blockerUserId, long blockedUserId, OffsetDateTime now) {
		jdbc.sql("insert into blocks (blocker_user_id, blocked_user_id, created_at) values (:a, :b, :now) on conflict do nothing")
			.param("a", blockerUserId)
			.param("b", blockedUserId)
			.param("now", now)
			.update();
	}

	/** Аккаунты всех, кого заблокировал человек, и всех, кто заблокировал его. */
	Set<Long> blockedEitherWay(long userId) {
		return new HashSet<>(jdbc.sql("""
				select blocked_user_id from blocks where blocker_user_id = :user
				union
				select blocker_user_id from blocks where blocked_user_id = :user""").param("user", userId).query(Long.class).list());
	}

	void forgetBlocksOf(long userId) {
		jdbc.sql("delete from blocks where blocker_user_id = :user or blocked_user_id = :user").param("user", userId).update();
	}

	// ───────────── Жалобы ─────────────

	/** @throws org.springframework.dao.DuplicateKeyException открытая жалоба этого человека на этого уже есть */
	long insertReport(long reporterProfile, long targetProfile, long reporterUser, long targetUser, Reason reason, String text,
			OffsetDateTime now, OffsetDateTime dueAt) {
		return jdbc.sql("""
				insert into reports (reporter_profile_id, target_profile_id, reporter_user_id, target_user_id, reason, text,
				    status, created_at, due_at)
				values (:reporterProfile, :targetProfile, :reporterUser, :targetUser, :reason, :text, 'OPEN', :now, :due)
				returning id""")
			.param("reporterProfile", reporterProfile)
			.param("targetProfile", targetProfile)
			.param("reporterUser", reporterUser)
			.param("targetUser", targetUser)
			.param("reason", reason.name())
			.param("text", text)
			.param("now", now)
			.param("due", dueAt)
			.query(Long.class)
			.single();
	}

	boolean hasOpenReport(long reporterUser, long targetUser) {
		return jdbc.sql("""
				select exists(select 1 from reports
				    where reporter_user_id = :reporter and target_user_id = :target and status = 'OPEN')""")
			.param("reporter", reporterUser)
			.param("target", targetUser)
			.query(Boolean.class)
			.single();
	}

	List<Report> findOpenReports() {
		return jdbc.sql("select * from reports where status = 'OPEN' order by due_at").query(ModerationRepository::report).list();
	}

	Optional<Report> findReport(long id) {
		return jdbc.sql("select * from reports where id = :id").param("id", id).query(ModerationRepository::report).optional();
	}

	boolean resolveReport(long id, long managerId, boolean justified, String note, OffsetDateTime now) {
		return jdbc.sql("""
				update reports set status = 'RESOLVED', resolved_at = :now, resolved_by = :manager, justified = :justified, note = :note
				where id = :id and status = 'OPEN'""")
			.param("id", id)
			.param("manager", managerId)
			.param("justified", justified)
			.param("note", note)
			.param("now", now)
			.update() == 1;
	}

	/** Текст жалобы писал сам человек — он стирается вместе с его анкетой; факт жалобы остаётся до решения. */
	void eraseTextsWrittenBy(long profileId) {
		jdbc.sql("update reports set text = null where reporter_profile_id = :id and text is not null")
			.param("id", profileId)
			.update();
	}

	/**
	 * Что писали об удалённой анкете: текст жалобы и заметка менеджера. Решённые жалобы чистятся
	 * сразу; открытую менеджер ещё должен прочитать — она чистится при решении ({@link #eraseTextOf}).
	 */
	void eraseResolvedAbout(long profileId) {
		jdbc.sql("""
				update reports set text = null, note = null
				where target_profile_id = :id and status = 'RESOLVED' and (text is not null or note is not null)""")
			.param("id", profileId)
			.update();
	}

	void eraseTextOf(long reportId) {
		jdbc.sql("update reports set text = null, note = null where id = :id").param("id", reportId).update();
	}

	// ───────────── Меры ─────────────

	long insertPenalty(long userId, long profileId, Kind kind, String reason, Long reportId, long managerId,
			OffsetDateTime now, OffsetDateTime until, OffsetDateTime appealUntil) {
		return jdbc.sql("""
				insert into penalties (user_id, profile_id, kind, reason, report_id, created_by, created_at, until, appeal_until)
				values (:user, :profile, :kind, :reason, :report, :manager, :now, :until, :appeal) returning id""")
			.param("user", userId)
			.param("profile", profileId)
			.param("kind", kind.name())
			.param("reason", reason)
			.param("report", reportId)
			.param("manager", managerId)
			.param("now", now)
			.param("until", until)
			.param("appeal", appealUntil)
			.query(Long.class)
			.single();
	}

	/** Меры за ту же причину, не отменённые по обжалованию. */
	int countPenalties(long userId, Reason reason) {
		return jdbc.sql("select count(*) from penalties where user_id = :user and reason = :reason and appeal_status is distinct from 'CANCELLED'")
			.param("user", userId)
			.param("reason", reason.name())
			.query(Integer.class)
			.single();
	}

	List<Penalty> findPenaltiesOfUser(long userId) {
		return jdbc.sql("select * from penalties where user_id = :user order by id desc").param("user", userId).query(ModerationRepository::penalty).list();
	}

	/** Меры нескольких людей одним запросом; у каждого человека — от новых к старым. */
	List<Penalty> findPenaltiesOfUsers(Collection<Long> userIds) {
		if (userIds.isEmpty()) {
			return List.of();
		}
		return jdbc.sql("select * from penalties where user_id = any(cast(:users as bigint[])) order by id desc")
			.param("users", SqlArray.of(userIds))
			.query(ModerationRepository::penalty)
			.list();
	}

	List<Penalty> findAppeals() {
		return jdbc.sql("select * from penalties where appeal_status = 'PENDING' order by appeal_at").query(ModerationRepository::penalty).list();
	}

	Optional<Penalty> findPenalty(long id) {
		return jdbc.sql("select * from penalties where id = :id").param("id", id).query(ModerationRepository::penalty).optional();
	}

	boolean appeal(long id, String text, OffsetDateTime now) {
		return jdbc.sql("""
				update penalties set appeal_text = :text, appeal_at = :now, appeal_status = 'PENDING'
				where id = :id and appeal_status is null and appeal_until >= :now""")
			.param("id", id)
			.param("text", text)
			.param("now", now)
			.update() == 1;
	}

	boolean decideAppeal(long id, boolean cancel) {
		return jdbc.sql("update penalties set appeal_status = :status where id = :id and appeal_status = 'PENDING'")
			.param("id", id)
			.param("status", cancel ? "CANCELLED" : "UPHELD")
			.update() == 1;
	}

	/** Есть ли у человека закрытие аккаунта, не отменённое по обжалованию. */
	boolean hasActiveBan(long userId) {
		return jdbc.sql("""
				select exists(select 1 from penalties
				    where user_id = :user and kind = 'BAN' and appeal_status is distinct from 'CANCELLED')""")
			.param("user", userId)
			.query(Boolean.class)
			.single();
	}

	/** Действует ли сейчас ограничение или закрытие аккаунта. */
	boolean suspended(long userId, OffsetDateTime now) {
		return jdbc.sql("""
				select exists(select 1 from penalties where user_id = :user and appeal_status is distinct from 'CANCELLED'
				  and (kind = 'BAN' or (kind = 'RESTRICTION' and until > :now)))""")
			.param("user", userId)
			.param("now", now)
			.query(Boolean.class)
			.single();
	}

	/** У кого из этих людей сейчас действует ограничение или закрыт аккаунт. */
	Set<Long> suspendedAmong(Collection<Long> userIds, OffsetDateTime now) {
		if (userIds.isEmpty()) {
			return Set.of();
		}
		return new HashSet<>(jdbc.sql("""
				select user_id from penalties
				where user_id = any(cast(:users as bigint[])) and appeal_status is distinct from 'CANCELLED'
				  and (kind = 'BAN' or (kind = 'RESTRICTION' and until > :now))""")
			.param("users", SqlArray.of(userIds))
			.param("now", now)
			.query(Long.class)
			.list());
	}

	/**
	 * Текст обжалования писал сам человек. Вместе с анкетой стирается текст уже решённых обжалований;
	 * ждущее решения главный менеджер ещё должен прочитать — оно чистится при решении.
	 */
	void eraseDecidedAppealTextsOf(long userId) {
		jdbc.sql("""
				update penalties set appeal_text = null
				where user_id = :user and appeal_text is not null and appeal_status <> 'PENDING'""")
			.param("user", userId)
			.update();
	}

	void eraseAppealTextOf(long penaltyId) {
		jdbc.sql("update penalties set appeal_text = null where id = :id").param("id", penaltyId).update();
	}

	private static Report report(ResultSet rs, int row) throws SQLException {
		return new Report(rs.getLong("id"), rs.getLong("reporter_profile_id"), rs.getLong("target_profile_id"),
				(Long) rs.getObject("reporter_user_id"), (Long) rs.getObject("target_user_id"),
				Reason.valueOf(rs.getString("reason")), rs.getString("text"), rs.getString("status"),
				rs.getObject("created_at", OffsetDateTime.class), rs.getObject("due_at", OffsetDateTime.class),
				(Boolean) rs.getObject("justified"));
	}

	private static Penalty penalty(ResultSet rs, int row) throws SQLException {
		return new Penalty(rs.getLong("id"), rs.getLong("user_id"), rs.getLong("profile_id"), Kind.valueOf(rs.getString("kind")),
				rs.getString("reason"), rs.getObject("created_at", OffsetDateTime.class), rs.getObject("until", OffsetDateTime.class),
				rs.getObject("appeal_until", OffsetDateTime.class), rs.getString("appeal_text"), rs.getString("appeal_status"));
	}

}
