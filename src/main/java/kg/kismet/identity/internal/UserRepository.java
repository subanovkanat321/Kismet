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

	/**
	 * @param emailSealed зашифрованная почта — логин. Пусто у удалённого аккаунта и у аккаунта, созданного
	 * до входа по почте
	 * @param phoneSealed зашифрованный телефон. Пусто у менеджера и у удалённого аккаунта
	 */
	public record UserRow(long id, Role role, String emailSealed, String phoneSealed, String passwordHash,
			boolean mustChangePassword, Sex managesSex, boolean active) {
	}

	private static final String COLUMNS = """
			id, role, email_sealed, phone_sealed, password_hash, must_change_password, manages_sex, status""";

	/** Имя ограничения «один адрес почты — один аккаунт» в базе (V19): по нему отличаем занятую почту от занятого телефона. */
	static final String EMAIL_UNIQUE = "users_email_index_key";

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

	/** То же для почты. */
	static String emailContext() {
		return "users.email";
	}

	long insert(Role role, String emailSealed, byte[] emailIndex, String phoneSealed, byte[] phoneIndex,
			String passwordHash, Sex managesSex, OffsetDateTime now) {
		return jdbc.sql("""
				insert into users (role, email_sealed, email_index, phone_sealed, phone_index, password_hash, manages_sex, created_at)
				values (:role, :email, :emailIndex, :phone, :phoneIndex, :hash, :sex, :now) returning id""")
			.param("role", role.name())
			.param("email", emailSealed)
			.param("emailIndex", emailIndex)
			.param("phone", phoneSealed)
			.param("phoneIndex", phoneIndex)
			.param("hash", passwordHash)
			.param("sex", managesSex == null ? null : managesSex.name())
			.param("now", now)
			.query(Long.class)
			.single();
	}

	public Optional<UserRow> findByEmailIndex(byte[] emailIndex) {
		return jdbc.sql("select " + COLUMNS + " from users where email_index = :index")
			.param("index", emailIndex)
			.query(UserRepository::row)
			.optional();
	}

	public Optional<UserRow> findByPhoneIndex(byte[] phoneIndex) {
		return jdbc.sql("select " + COLUMNS + " from users where phone_index = :index")
			.param("index", phoneIndex)
			.query(UserRepository::row)
			.optional();
	}

	/** Какие из этих отпечатков телефона принадлежат аккаунтам. */
	List<byte[]> phoneIndexesAmong(Collection<byte[]> phoneIndexes) {
		return jdbc.sql("select phone_index from users where phone_index in (:indexes)")
			.param("indexes", phoneIndexes)
			.query((rs, row) -> rs.getBytes(1))
			.list();
	}

	/** Зашифрованное значение и его отпечаток — как они лежат в базе. */
	record Stored(String sealed, byte[] index) {
	}

	/** Почта любого живого аккаунта: по ней при старте проверяются ключи шифрования ({@link KeyCheck}). */
	Optional<Stored> anyStoredEmail() {
		return jdbc.sql("select email_sealed, email_index from users where email_sealed is not null order by id limit 1")
			.query((rs, row) -> new Stored(rs.getString("email_sealed"), rs.getBytes("email_index")))
			.optional();
	}

	/** Телефон любого живого аккаунта — на случай базы, где почты ещё ни у кого нет. */
	Optional<Stored> anyStoredPhone() {
		return jdbc.sql("select phone_sealed, phone_index from users where phone_sealed is not null order by id limit 1")
			.query((rs, row) -> new Stored(rs.getString("phone_sealed"), rs.getBytes("phone_index")))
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

	/** Главные менеджеры, которые не удалены: обычно один. Первым идёт тот, у кого есть почта. */
	List<UserRow> findChiefs() {
		return jdbc.sql("select " + COLUMNS + """
				 from users where role = 'CHIEF_MANAGER' and status <> 'DELETED'
				order by email_sealed is null, id""").query(UserRepository::row).list();
	}

	/** Задать почту аккаунту, у которого её ещё нет (главный менеджер, созданный до входа по почте). */
	void setEmail(long id, String emailSealed, byte[] emailIndex) {
		jdbc.sql("update users set email_sealed = :email, email_index = :index where id = :id and email_sealed is null")
			.param("id", id)
			.param("email", emailSealed)
			.param("index", emailIndex)
			.update();
	}

	void setPassword(long id, String passwordHash, boolean mustChange) {
		jdbc.sql("update users set password_hash = :hash, must_change_password = :must where id = :id")
			.param("id", id)
			.param("hash", passwordHash)
			.param("must", mustChange)
			.update();
	}

	/** Стирает почту, телефон и пароль: войти в такой аккаунт нельзя, а адрес и номер снова свободны. */
	void anonymize(long id) {
		jdbc.sql("""
				update users set email_sealed = null, email_index = null, phone_sealed = null, phone_index = null,
				    password_hash = '', status = 'DELETED'
				where id = :id""").param("id", id).update();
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
		return new UserRow(rs.getLong("id"), Role.valueOf(rs.getString("role")), rs.getString("email_sealed"),
				rs.getString("phone_sealed"), rs.getString("password_hash"), rs.getBoolean("must_change_password"),
				sex == null ? null : Sex.valueOf(sex), "ACTIVE".equals(rs.getString("status")));
	}

}
