package kg.kismet.identity.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

@Repository
public class UserRepository {

	public record UserRow(long id, Role role, String phoneSealed, String passwordHash, boolean mustChangePassword,
			Sex managesSex, String totpSealed, boolean totpConfirmed, boolean active) {
	}

	private static final String COLUMNS = """
			id, role, phone_sealed, password_hash, must_change_password, manages_sex, totp_sealed,
			totp_confirmed, status""";

	private final JdbcClient jdbc;

	UserRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Контекст шифрования телефона. Без номера аккаунта: он неизвестен до вставки строки,
	 * а переставить телефон в чужую строку мешает уникальный отпечаток.
	 */
	public static String phoneContext() {
		return "users.phone";
	}

	static String totpContext(long userId) {
		return "users.totp:" + userId;
	}

	long insert(Role role, String phoneSealed, byte[] phoneIndex, String passwordHash, Sex managesSex,
			OffsetDateTime now) {
		return jdbc.sql("""
				insert into users (role, phone_sealed, phone_index, password_hash, manages_sex, created_at)
				values (:role, :sealed, :index, :hash, :sex, :now) returning id""")
			.param("role", role.name())
			.param("sealed", phoneSealed)
			.param("index", phoneIndex)
			.param("hash", passwordHash)
			.param("sex", managesSex == null ? null : managesSex.name())
			.param("now", now)
			.query(Long.class)
			.single();
	}

	public Optional<UserRow> findByPhoneIndex(byte[] phoneIndex) {
		return jdbc.sql("select " + COLUMNS + " from users where phone_index = :index")
			.param("index", phoneIndex)
			.query(UserRepository::row)
			.optional();
	}

	/** Зашифрованный телефон и его отпечаток — как они лежат в базе. */
	record StoredPhone(String sealed, byte[] index) {
	}

	/** Телефон любого живого аккаунта: по нему при старте проверяются ключи шифрования ({@link KeyCheck}). */
	Optional<StoredPhone> anyStoredPhone() {
		return jdbc.sql("select phone_sealed, phone_index from users where phone_sealed <> '' order by id limit 1")
			.query((rs, row) -> new StoredPhone(rs.getString("phone_sealed"), rs.getBytes("phone_index")))
			.optional();
	}

	public Optional<UserRow> findById(long id) {
		return jdbc.sql("select " + COLUMNS + " from users where id = :id").param("id", id).query(UserRepository::row).optional();
	}

	List<UserRow> findStaff() {
		return jdbc.sql("select " + COLUMNS + " from users where role in ('MANAGER', 'CHIEF_MANAGER') order by id")
			.query(UserRepository::row)
			.list();
	}

	public Set<Long> findStaffIds(Collection<Long> ids) {
		return Set.copyOf(jdbc.sql("select id from users where id in (:ids) and role in ('MANAGER', 'CHIEF_MANAGER')")
			.param("ids", ids)
			.query(Long.class)
			.list());
	}

	boolean chiefExists() {
		return jdbc.sql("select exists(select 1 from users where role = 'CHIEF_MANAGER')").query(Boolean.class).single();
	}

	void setPassword(long id, String passwordHash, boolean mustChange) {
		jdbc.sql("update users set password_hash = :hash, must_change_password = :must where id = :id")
			.param("id", id)
			.param("hash", passwordHash)
			.param("must", mustChange)
			.update();
	}

	void setTotp(long id, String sealed, boolean confirmed) {
		jdbc.sql("update users set totp_sealed = :sealed, totp_confirmed = :confirmed where id = :id")
			.param("id", id)
			.param("sealed", sealed)
			.param("confirmed", confirmed)
			.update();
	}

	/** Стирает телефон и пароль: войти в такой аккаунт нельзя, а номер телефона снова свободен. */
	void anonymize(long id, byte[] freshIndex) {
		jdbc.sql("""
				update users set phone_sealed = '', phone_index = :index, password_hash = '', totp_sealed = null,
				    totp_confirmed = false, status = 'DELETED'
				where id = :id""").param("id", id).param("index", freshIndex).update();
	}

	/** Когда аккаунт создан. */
	public Optional<OffsetDateTime> createdAt(long id) {
		return jdbc.sql("select created_at from users where id = :id").param("id", id).query(OffsetDateTime.class).optional();
	}

	/** Удалённый аккаунт остаётся удалённым: ни закрыть, ни открыть его нельзя. */
	public void setStatus(long id, String status) {
		jdbc.sql("update users set status = :status where id = :id and status <> 'DELETED'")
			.param("id", id)
			.param("status", status)
			.update();
	}

	private static UserRow row(ResultSet rs, int n) throws SQLException {
		var sex = rs.getString("manages_sex");
		return new UserRow(rs.getLong("id"), Role.valueOf(rs.getString("role")), rs.getString("phone_sealed"),
				rs.getString("password_hash"), rs.getBoolean("must_change_password"), sex == null ? null : Sex.valueOf(sex),
				rs.getString("totp_sealed"), rs.getBoolean("totp_confirmed"), "ACTIVE".equals(rs.getString("status")));
	}

}
