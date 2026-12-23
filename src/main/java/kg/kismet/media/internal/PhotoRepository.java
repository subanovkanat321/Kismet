package kg.kismet.media.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PhotoRepository {

	/** @param present содержимое ещё хранится (у старого селфи оно стёрто) */
	public record Row(long id, long profileId, boolean selfie, boolean present) {
	}

	private final JdbcClient jdbc;

	PhotoRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public List<Row> list(long profileId) {
		return jdbc.sql("select id, profile_id, kind = 'SELFIE', content is not null from photos where profile_id = :profile order by id")
			.param("profile", profileId)
			.query((rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getBoolean(3), rs.getBoolean(4)))
			.list();
	}

	Optional<Row> find(long id) {
		return jdbc.sql("select id, profile_id, kind = 'SELFIE', content is not null from photos where id = :id")
			.param("id", id)
			.query((rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getBoolean(3), rs.getBoolean(4)))
			.optional();
	}

	/** Пусто — фото уже удалено или его содержимое стёрто (селфи после срока хранения). */
	Optional<byte[]> content(long id) {
		return jdbc.sql("select content from photos where id = :id and content is not null")
			.param("id", id)
			.query(byte[].class)
			.optional();
	}

	long countPhotos(long profileId) {
		return jdbc.sql("select count(*) from photos where profile_id = :profile and kind = 'PHOTO'")
			.param("profile", profileId)
			.query(Long.class)
			.single();
	}

	long insert(long profileId, boolean selfie, ImageProcessor.Image image, OffsetDateTime now) {
		return jdbc.sql("""
				insert into photos (profile_id, kind, content, width, height, created_at)
				values (:profile, :kind, :content, :width, :height, :now) returning id""")
			.param("profile", profileId)
			.param("kind", selfie ? "SELFIE" : "PHOTO")
			.param("content", image.jpeg())
			.param("width", image.width())
			.param("height", image.height())
			.param("now", now)
			.query(Long.class)
			.single();
	}

	void delete(long id) {
		jdbc.sql("delete from photos where id = :id").param("id", id).update();
	}

	void deleteSelfie(long profileId) {
		jdbc.sql("delete from photos where profile_id = :profile and kind = 'SELFIE'").param("profile", profileId).update();
	}

	void deleteAll(long profileId) {
		jdbc.sql("delete from photos where profile_id = :profile").param("profile", profileId).update();
	}

	void scheduleSelfieErasure(long profileId, OffsetDateTime at) {
		jdbc.sql("update photos set delete_after = :at where profile_id = :profile and kind = 'SELFIE'")
			.param("profile", profileId)
			.param("at", at)
			.update();
	}

	/** Снять отсчёт: селфи хранится, пока анкета на проверке. */
	void keepSelfie(long profileId) {
		jdbc.sql("update photos set delete_after = null where profile_id = :profile and kind = 'SELFIE'")
			.param("profile", profileId)
			.update();
	}

	int eraseDue(OffsetDateTime now) {
		return jdbc.sql("update photos set content = null where content is not null and delete_after <= :now")
			.param("now", now)
			.update();
	}

	/** Кто смотрел фото анкеты: последние 100 просмотров. */
	List<View> views(long profileId) {
		return jdbc.sql("select viewer_user_id, max(viewed_at) from photo_views where profile_id = :profile group by viewer_user_id order by 2 desc limit 100")
			.param("profile", profileId)
			.query((rs, n) -> new View(rs.getLong(1), rs.getObject(2, OffsetDateTime.class)))
			.list();
	}

	record View(long viewerUserId, OffsetDateTime at) {
	}

	void recordView(long profileId, long photoId, long viewerUserId, OffsetDateTime now) {
		jdbc.sql("insert into photo_views (profile_id, photo_id, viewer_user_id, viewed_at) values (:profile, :photo, :viewer, :now)")
			.param("profile", profileId)
			.param("photo", photoId)
			.param("viewer", viewerUserId)
			.param("now", now)
			.update();
	}

}
