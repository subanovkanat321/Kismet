package kg.kismet.matching.internal;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ScoreRepository {

	record Scored(long candidateId, int percent) {
	}

	private final JdbcClient jdbc;

	/** Сколько лучших кандидатов хранится у каждой анкеты. Не меньше, чем показывается сразу. */
	private final int kept;

	ScoreRepository(JdbcClient jdbc, @Value("${kismet.matching.kept-per-profile:50}") int kept) {
		this.jdbc = jdbc;
		this.kept = Math.max(kept, kg.kismet.matching.Matching.SHOWN + 1);
	}

	int kept() {
		return kept;
	}

	int countFor(long owner) {
		return jdbc.sql("select count(*) from match_scores where owner_profile_id = :owner")
			.param("owner", owner)
			.query(Integer.class)
			.single();
	}

	void deleteAllOf(long profileId) {
		jdbc.sql("delete from match_scores where owner_profile_id = :id or candidate_profile_id = :id")
			.param("id", profileId)
			.update();
	}

	void save(long owner, long candidate, int percent, int redFlags, OffsetDateTime now) {
		jdbc.sql("""
				insert into match_scores (owner_profile_id, candidate_profile_id, percent, red_flags, rules_version, computed_at)
				values (:owner, :candidate, :percent, :flags, :version, :now)
				on conflict (owner_profile_id, candidate_profile_id) do update
				set percent = excluded.percent, red_flags = excluded.red_flags, rules_version = excluded.rules_version,
				    computed_at = excluded.computed_at""")
			.param("owner", owner)
			.param("candidate", candidate)
			.param("percent", percent)
			.param("flags", redFlags)
			.param("version", MatchRules.VERSION)
			.param("now", now)
			.update();
	}

	/** У каждой анкеты остаётся не больше {@link #kept} лучших кандидатов. */
	void prune() {
		jdbc.sql("""
				delete from match_scores m using (
				    select owner_profile_id, candidate_profile_id,
				           row_number() over (partition by owner_profile_id order by percent desc, candidate_profile_id) as place
				    from match_scores) ranked
				where ranked.place > :kept and m.owner_profile_id = ranked.owner_profile_id
				  and m.candidate_profile_id = ranked.candidate_profile_id""")
			.param("kept", kept)
			.update();
	}

	/** Кандидаты анкеты, лучшие первыми. */
	List<Scored> listFor(long owner) {
		return jdbc.sql("select candidate_profile_id, percent from match_scores where owner_profile_id = :owner order by percent desc, candidate_profile_id")
			.param("owner", owner)
			.query((rs, n) -> new Scored(rs.getLong(1), rs.getInt(2)))
			.list();
	}

}
