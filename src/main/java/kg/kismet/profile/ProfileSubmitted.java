package kg.kismet.profile;

import kg.kismet.shared.Sex;

/** Анкета отправлена на проверку менеджеру. */
public record ProfileSubmitted(long profileId, Sex sex) {
}
