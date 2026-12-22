package kg.kismet.profile;

/** Изменились данные или видимость одобренной анкеты: подбор для неё нужно пересчитать. */
public record ProfileChanged(long profileId) {
}
