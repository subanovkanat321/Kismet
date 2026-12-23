package kg.kismet.questionnaire.internal;

import java.sql.Array;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import kg.kismet.questionnaire.Answer;
import kg.kismet.questionnaire.Question;
import kg.kismet.questionnaire.Section;
import kg.kismet.shared.DataProtection;

@Repository
public class QuestionRepository {

	private final JdbcClient jdbc;

	private final DataProtection protection;

	QuestionRepository(JdbcClient jdbc, DataProtection protection) {
		this.jdbc = jdbc;
		this.protection = protection;
	}

	public List<Question> findQuestions(boolean activeOnly) {
		var options = new HashMap<Long, List<Question.Option>>();
		jdbc.sql("select question_id, value, text_ru, text_ky from question_options order by question_id, value")
			.query((rs, n) -> options.computeIfAbsent(rs.getLong(1), id -> new ArrayList<>())
				.add(new Question.Option(rs.getInt(2), rs.getString(3), rs.getString(4))))
			.list();
		return jdbc.sql("select * from questions where active or not :activeOnly order by position, id")
			.param("activeOnly", activeOnly)
			.query((rs, n) -> {
				long id = rs.getLong("id");
				Array values = rs.getArray("depends_on_values");
				return new Question(id, Section.valueOf(rs.getString("section")),
						Question.Kind.valueOf(rs.getString("kind")), rs.getString("text_ru"), rs.getString("text_ky"),
						rs.getBoolean("asks_importance"), rs.getBoolean("ordinal"), (Long) rs.getObject("depends_on"),
						values == null ? Set.of() : Arrays.stream((Integer[]) values.getArray()).collect(Collectors.toSet()),
						rs.getInt("position"), rs.getBoolean("active"), options.getOrDefault(id, List.of()),
						(Integer) rs.getObject("neutral_value"), rs.getBoolean("skill"), rs.getBoolean("core"));
			})
			.list();
	}

	public Map<Long, Answer> findAnswers(long profileId) {
		var answers = new LinkedHashMap<Long, Answer>();
		jdbc.sql("select question_id, value, value_sealed, importance from answers where profile_id = :profile")
			.param("profile", profileId)
			.query((rs, n) -> {
				long question = rs.getLong(1);
				var sealed = rs.getString(3);
				int value = sealed == null ? rs.getInt(2) : Integer.parseInt(protection.open(sealed, context(profileId, question)));
				return answers.put(question, new Answer(question, value, (Integer) rs.getObject(4)));
			})
			.list();
		return answers;
	}

	void saveAnswer(long profileId, Question question, int value, Integer importance, OffsetDateTime now) {
		boolean sealed = question.section() == Section.RELIGION;
		jdbc.sql("""
				insert into answers (profile_id, question_id, value, value_sealed, importance, updated_at)
				values (:profile, :question, :value, :sealed, :importance, :now)
				on conflict (profile_id, question_id) do update
				set value = excluded.value, value_sealed = excluded.value_sealed, importance = excluded.importance,
				    updated_at = excluded.updated_at""")
			.param("profile", profileId)
			.param("question", question.id())
			.param("value", sealed ? null : value)
			.param("sealed", sealed ? protection.seal(Integer.toString(value), context(profileId, question.id())) : null)
			.param("importance", importance)
			.param("now", now)
			.update();
	}

	void deleteAnswers(long profileId, List<Long> questionIds) {
		if (!questionIds.isEmpty()) {
			jdbc.sql("delete from answers where profile_id = :profile and question_id in (:questions)")
				.param("profile", profileId)
				.param("questions", questionIds)
				.update();
		}
	}

	void deleteAllAnswers(long profileId) {
		jdbc.sql("delete from answers where profile_id = :profile").param("profile", profileId).update();
	}

	void deleteSectionAnswers(long profileId, Section section) {
		jdbc.sql("delete from answers where profile_id = :profile and question_id in (select id from questions where section = :section)")
			.param("profile", profileId)
			.param("section", section.name())
			.update();
	}

	public Map<Long, Integer> answerCounts() {
		var counts = new HashMap<Long, Integer>();
		jdbc.sql("select question_id, count(*) from answers group by question_id")
			.query((rs, n) -> counts.put(rs.getLong(1), rs.getInt(2)))
			.list();
		return counts;
	}

	/** То же, но только по названным вопросам: читается часть таблицы (индекс по вопросу), а не вся. */
	public Map<Long, Integer> answerCounts(Collection<Long> questionIds) {
		var counts = new HashMap<Long, Integer>();
		jdbc.sql("select question_id, count(*) from answers where question_id in (:ids) group by question_id")
			.param("ids", questionIds)
			.query((rs, n) -> counts.put(rs.getLong(1), rs.getInt(2)))
			.list();
		return counts;
	}

	/** За сколько секунд человек прошёл тест: от первого сохранённого ответа до последнего. */
	long secondsSpent(long profileId) {
		return jdbc.sql("select coalesce(extract(epoch from max(updated_at) - min(updated_at)), 0)::bigint from answers where profile_id = :profile")
			.param("profile", profileId)
			.query(Long.class)
			.single();
	}

	long insertQuestion(Question q, OffsetDateTime now) {
		long id = jdbc.sql("""
				insert into questions (section, kind, text_ru, text_ky, asks_importance, ordinal, position, created_at)
				values (:section, :kind, :ru, :ky, :importance, :ordinal,
				        (select coalesce(max(position), 0) + 1 from questions), :now) returning id""")
			.param("section", q.section().name())
			.param("kind", q.kind().name())
			.param("ru", q.textRu())
			.param("ky", q.textKy())
			.param("importance", q.asksImportance())
			.param("ordinal", q.ordinal())
			.param("now", now)
			.query(Long.class)
			.single();
		for (var option : q.options()) {
			jdbc.sql("insert into question_options (question_id, value, text_ru, text_ky) values (:id, :value, :ru, :ky)")
				.param("id", id)
				.param("value", option.value())
				.param("ru", option.textRu())
				.param("ky", option.textKy())
				.update();
		}
		return id;
	}

	boolean retire(long questionId, OffsetDateTime now) {
		return jdbc.sql("update questions set active = false, retired_at = :now where id = :id and active")
			.param("id", questionId)
			.param("now", now)
			.update() == 1;
	}

	private static String context(long profileId, long questionId) {
		return "answers:" + profileId + ":" + questionId;
	}

}
