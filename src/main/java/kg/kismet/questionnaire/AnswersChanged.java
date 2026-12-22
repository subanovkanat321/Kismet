package kg.kismet.questionnaire;

/** Человек изменил ответы теста: подбор для его анкеты нужно пересчитать. */
public record AnswersChanged(long profileId) {
}
