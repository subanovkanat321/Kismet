package kg.kismet.identity;

/**
 * Пароль сменён по одноразовому коду от менеджера. Модуль notify показывает об этом сообщение
 * в кабинете: если пароль сменил не сам человек, он это увидит.
 */
public record PasswordResetByCode(long userId) {
}
