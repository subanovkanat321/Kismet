package kg.kismet.identity;

/**
 * Человек удалил аккаунт. Модули, которые хранят данные по номеру аккаунта, стирают их
 * в той же транзакции: обработчик — обычный синхронный {@code @EventListener}.
 */
public record AccountDeleted(long userId) {
}
