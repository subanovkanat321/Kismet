package kg.kismet.pairing;

/**
 * В паре что-то произошло, о чём нужно сообщить обоим.
 *
 * @param what CREATED — взаимный интерес; INTRODUCED — телефоны открыты; ENGAGED — оба отметили
 * сватовство или никах; CLOSED — пара закрыта
 */
public record PairChanged(long pairId, long maleProfileId, long femaleProfileId, String what) {
}
