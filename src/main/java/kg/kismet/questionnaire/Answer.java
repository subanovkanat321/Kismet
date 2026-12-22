package kg.kismet.questionnaire;

/** @param importance насколько важен ответ супруга: 0, 1 или 3; {@code null}, если вопрос этого не спрашивает */
public record Answer(long questionId, int value, Integer importance) {
}
