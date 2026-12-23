package kg.kismet.profile;

/**
 * Правило другого модуля: можно ли человеку самому вернуть скрытую анкету в подбор.
 * Пример — модуль pairing: пока пара в стадии «сватовство или никах», анкета остаётся скрытой.
 */
public interface ReturnRule {

	/** @return {@code true} — анкету сейчас нельзя вернуть в подбор */
	boolean keepsHidden(long profileId);

}
