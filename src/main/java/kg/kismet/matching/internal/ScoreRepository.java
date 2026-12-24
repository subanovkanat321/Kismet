package kg.kismet.matching.internal;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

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

	void deleteAll() {
		jdbc.sql("delete from match_scores").update();
	}

	/** Сколько строк уходит в базу одной командой. */
	private static final int BATCH = 1000;

	private static final String INSERT = """
			insert into match_scores (owner_profile_id, candidate_profile_id, percent, red_flags, rules_version, computed_at)
			select t.owner, t.candidate, t.percent, t.flags, :version, :now
			from unnest(cast(:owners as bigint[]), cast(:candidates as bigint[]), cast(:percents as int[]),
			            cast(:flags as int[])) as t(owner, candidate, percent, flags)
			""";

	/** Строка нужна списку, если в нём ещё есть место или она не хуже худшей из хранимых. */
	private static final String IF_FITS = """
			where (select count(*) from match_scores m where m.owner_profile_id = t.owner) < :kept
			   or t.percent >= (select min(m.percent) from match_scores m where m.owner_profile_id = t.owner)
			""";

	private static final String ON_CONFLICT = """
			on conflict (owner_profile_id, candidate_profile_id) do update
			set percent = excluded.percent, red_flags = excluded.red_flags, rules_version = excluded.rules_version,
			    computed_at = excluded.computed_at
			returning owner_profile_id""";

	/**
	 * Записывает строки пачками: одна команда на тысячу строк, а не команда на строку. Строки пачки
	 * передаются четырьмя массивами, база разворачивает их обратно в строки ({@code unnest}).
	 *
	 * @param onlyIfFits дописывать к хранимому: строка записывается, только если проходит в лучшие своего
	 * списка, а списки, куда что-то попало, обрезаются до {@link #kept}
	 */
	void insert(Collection<ScoreStore.Row> rows, OffsetDateTime now, boolean onlyIfFits) {
		var all = List.copyOf(rows);
		for (int from = 0; from < all.size(); from += BATCH) {
			var batch = all.subList(from, Math.min(from + BATCH, all.size()));
			var insert = jdbc.sql(INSERT + (onlyIfFits ? IF_FITS : "") + ON_CONFLICT)
				.param("owners", array(batch, ScoreStore.Row::owner))
				.param("candidates", array(batch, ScoreStore.Row::candidate))
				.param("percents", array(batch, ScoreStore.Row::percent))
				.param("flags", array(batch, ScoreStore.Row::redFlags))
				.param("version", MatchRules.VERSION)
				.param("now", now);
			var touched = (onlyIfFits ? insert.param("kept", kept) : insert).query(Long.class).list();
			if (onlyIfFits && !touched.isEmpty()) {
				prune(touched);
			}
		}
	}

	/** Массив чисел в записи PostgreSQL: {@code {1,2,3}}. */
	private static String array(List<ScoreStore.Row> rows, Function<ScoreStore.Row, Number> column) {
		return rows.stream().map(row -> column.apply(row).toString()).collect(Collectors.joining(",", "{", "}"));
	}

	/** У этих анкет остаётся не больше {@link #kept} лучших кандидатов. */
	private void prune(Collection<Long> owners) {
		jdbc.sql("""
				delete from match_scores m using (
				    select owner_profile_id, candidate_profile_id,
				           row_number() over (partition by owner_profile_id order by percent desc, candidate_profile_id) as place
				    from match_scores where owner_profile_id = any(cast(:owners as bigint[]))) ranked
				where ranked.place > :kept and m.owner_profile_id = ranked.owner_profile_id
				  and m.candidate_profile_id = ranked.candidate_profile_id""")
			.param("owners", owners.stream().distinct().map(String::valueOf).collect(Collectors.joining(",", "{", "}")))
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
