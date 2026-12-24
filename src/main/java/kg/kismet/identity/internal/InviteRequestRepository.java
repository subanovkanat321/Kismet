package kg.kismet.identity.internal;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.shared.Sex;

/** Заявки на приглашение — как они лежат в базе: имя и телефон зашифрованы. */
@Repository
class InviteRequestRepository {

	/**
	 * @param inviteCode код, выданный по заявке; пусто, пока заявка ждёт звонка
	 * @param inviteExpiresAt до какого времени код действует
	 */
	record Row(long id, Sex sex, String nameSealed, String phoneSealed, boolean invited, OffsetDateTime createdAt,
			OffsetDateTime handledAt, String inviteCode, OffsetDateTime inviteExpiresAt) {
	}

	private final JdbcClient jdbc;

	InviteRequestRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	int countOpen() {
		return jdbc.sql("select count(*) from invite_requests where status = 'NEW'").query(Integer.class).single();
	}

	/**
	 * Новая заявка. С одного номера открытая заявка одна: вторую база не примет, и это не ошибка —
	 * человек просто уже в очереди.
	 */
	void insert(Sex sex, String nameSealed, String phoneSealed, byte[] phoneIndex, OffsetDateTime now) {
		jdbc.sql("""
				insert into invite_requests (sex, name_sealed, phone_sealed, phone_index, created_at)
				values (:sex, :name, :phone, :index, :now)
				on conflict (phone_index) where status = 'NEW' do nothing""")
			.param("sex", sex.name())
			.param("name", nameSealed)
			.param("phone", phoneSealed)
			.param("index", phoneIndex)
			.param("now", now)
			.update();
	}

	/**
	 * Очередь менеджера: сначала заявки, которые ждут звонка (старые выше), затем те, по которым он
	 * уже выдал код, — номер ещё нужен, чтобы этот код человеку отправить.
	 *
	 * @param sex заявки какого пола ведёт менеджер; {@code null} — главный менеджер, видит все
	 */
	List<Row> queue(Sex sex, long managerId) {
		var mine = sex == null ? "" : " and r.sex = :sex";
		var own = sex == null ? "" : " and r.handled_by = :me";
		var query = jdbc.sql("""
				select r.id, r.sex, r.name_sealed, r.phone_sealed, r.status, r.created_at, r.handled_at, r.invite_code, i.expires_at
				from invite_requests r left join invites i on i.code = r.invite_code
				where (r.status = 'NEW'%s) or (r.status = 'INVITED'%s)
				order by r.status = 'NEW' desc, case when r.status = 'NEW' then r.created_at end,
				    r.handled_at desc
				limit 200""".formatted(mine, own));
		if (sex != null) {
			query = query.param("sex", sex.name()).param("me", managerId);
		}
		return query
			.query((rs, n) -> new Row(rs.getLong(1), Sex.valueOf(rs.getString(2)), rs.getString(3), rs.getString(4),
					"INVITED".equals(rs.getString(5)), rs.getObject(6, OffsetDateTime.class),
					rs.getObject(7, OffsetDateTime.class), rs.getString(8), rs.getObject(9, OffsetDateTime.class)))
			.list();
	}

	/**
	 * Менеджер выдал код. Проверка «заявка ещё ждёт» и запись — одной командой: из двух менеджеров,
	 * нажавших одновременно, код выдаст один.
	 *
	 * @return {@code false} — заявку уже обработали, её нет или она не этого менеджера
	 */
	boolean markInvited(long id, Sex sex, long managerId, String inviteCode, OffsetDateTime now) {
		var mine = sex == null ? "" : " and sex = :sex";
		var update = jdbc.sql("""
				update invite_requests set status = 'INVITED', handled_by = :by, handled_at = :now, invite_code = :code
				where id = :id and status = 'NEW'""" + mine)
			.param("id", id)
			.param("by", managerId)
			.param("now", now)
			.param("code", inviteCode);
		return (sex == null ? update : update.param("sex", sex.name())).update() == 1;
	}

	/** Менеджер отклонил заявку: имя и телефон стираются сразу, остаётся только запись «была и отклонена». */
	boolean markDeclined(long id, Sex sex, long managerId, OffsetDateTime now) {
		var mine = sex == null ? "" : " and sex = :sex";
		var update = jdbc.sql("""
				update invite_requests set status = 'DECLINED', handled_by = :by, handled_at = :now,
				    name_sealed = null, phone_sealed = null, phone_index = null
				where id = :id and status = 'NEW'""" + mine)
			.param("id", id)
			.param("by", managerId)
			.param("now", now);
		return (sex == null ? update : update.param("sex", sex.name())).update() == 1;
	}

	/** Человек зарегистрировался по коду из заявки: она больше не нужна. */
	void deleteByInvite(String inviteCode) {
		jdbc.sql("delete from invite_requests where invite_code = :code").param("code", inviteCode).update();
	}

	int deleteOlderThan(OffsetDateTime before) {
		return jdbc.sql("delete from invite_requests where created_at < :before").param("before", before).update();
	}

}
