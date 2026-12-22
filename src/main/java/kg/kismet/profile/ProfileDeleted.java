package kg.kismet.profile;

/**
 * Анкета удалена. Модули, которые хранят данные по номеру анкеты (ответы теста, фото),
 * стирают их в той же транзакции: обработчик — обычный синхронный {@code @EventListener}.
 */
public record ProfileDeleted(long profileId) {
}
