package kg.kismet.consent;

/** Человек отозвал согласие. Модули, которые хранят данные по этой цели, должны их стереть. */
public record ConsentWithdrawn(long userId, Purpose purpose) {
}
