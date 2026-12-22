package kg.kismet.moderation.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.moderation.internal.Ladder.Kind;
import kg.kismet.moderation.internal.Ladder.Reason;

@Repository
class ModerationRepository {

	record Report(long id, long reporterProfileId, long targetProfileId, Reason reason, String text, String status,
			OffsetDateTime createdAt, OffsetDateTime dueAt, Boolean justified) {
	}

	record Penalty(long id, long userId, long profileId, Kind kind, String reason, OffsetDateTime createdAt,
			OffsetDateTime until, OffsetDateTime appealUntil, String appealText, String appealStatus) {
	}

	private final JdbcClient jdbc;

	ModerationRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	// ───────────── Блокировки ─────────────

	void block(long blocker, long blocked, OffsetDateTime now) {
		jdbc.sql("insert into blocks (blocker_profile_id, blocked_profile_id, created_at) values (:a, :b, :now) on conflict do nothing")
			.param("a", blocker)
			.param("b", blocked)
			.param("now", now)
			.update();
	}

	/** Все, кого заблокировала анкета, и все, кто заблокировал её. */
	Set<Long> blockedEitherWay(long profileId) {
		var ids = new HashSet<Long>();
		ids.addAll(jdbc.sql("select blocked_profile_id from blocks where blocker_profile_id = :id").param("id", profileId).query(Long.class).list());
		ids.addAll(jdbc.sql("select blocker_profile_id from blocks where blocked_profile_id = :id").param("id", profileId).query(Long.class).list());
		return ids;
	}

	// ───────────── Жалобы ─────────────

	long insertReport(long reporter, long target, Reason reason, String text, OffsetDateTime now, OffsetDateTime dueAt) {
		return jdbc.sql("""
				insert into reports (reporter_profile_id, target_profile_id, reason, text, status, created_at, due_at)
				values (:reporter, :target, :reason, :text, 'OPEN', :now, :due) returning id""")
			.param("reporter", reporter)
			.param("target", target)
			.param("reason", reason.name())
			.param("text", text)
			.param("now", now)
			.param("due", dueAt)
			.query(Long.class)
			.single();
	}

	boolean hasOpenReport(long reporter, long target) {
		return jdbc.sql("select count(*) from reports where reporter_profile_id = :reporter and target_profile_id = :target and status = 'OPEN'")
			.param("reporter", reporter)
			.param("target", target)
			.query(Integer.class)
			.single() > 0;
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

	void eraseReportTextsOf(long profileId) {
		// Текст жалобы писал сам человек — он стирается вместе с анкетой; факт жалобы остаётся до решения
		jdbc.sql("update reports set text = null where reporter_profile_id = :id").param("id", profileId).update();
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

	List<Penalty> findPenaltiesOfProfile(long profileId) {
		return jdbc.sql("select * from penalties where profile_id = :profile order by id desc").param("profile", profileId).query(ModerationRepository::penalty).list();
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

	/** Действует ли сейчас ограничение или закрытие аккаунта. */
	boolean suspended(long profileId, OffsetDateTime now) {
		return jdbc.sql("""
				select count(*) from penalties where profile_id = :profile and appeal_status is distinct from 'CANCELLED'
				  and (kind = 'BAN' or (kind = 'RESTRICTION' and until > :now))""")
			.param("profile", profileId)
			.param("now", now)
			.query(Integer.class)
			.single() > 0;
	}

	Set<Long> suspendedProfiles(OffsetDateTime now) {
		return new HashSet<>(jdbc.sql("""
				select profile_id from penalties where appeal_status is distinct from 'CANCELLED'
				  and (kind = 'BAN' or (kind = 'RESTRICTION' and until > :now))""").param("now", now).query(Long.class).list());
	}

	private static Report report(ResultSet rs, int row) throws SQLException {
		return new Report(rs.getLong("id"), rs.getLong("reporter_profile_id"), rs.getLong("target_profile_id"),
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
