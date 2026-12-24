package kg.kismet.identity;

/**
 * Пароль участника сменён по коду из письма. Модуль notify показывает об этом сообщение
 * в кабинете: если пароль сменил не сам человек, он это увидит.
 */
public record PasswordResetByCode(long userId) {
}
