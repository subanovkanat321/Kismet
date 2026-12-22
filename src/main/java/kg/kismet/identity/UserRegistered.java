package kg.kismet.identity;

import kg.kismet.shared.Role;

/** Создан новый аккаунт участника или родственника. */
public record UserRegistered(long userId, Role role) {
}
