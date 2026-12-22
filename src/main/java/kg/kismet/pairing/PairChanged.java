package kg.kismet.pairing;

/**
 * В паре что-то произошло, о чём нужно сообщить обоим.
 *
 * @param what CREATED — взаимный интерес; PAUSED — пауза; INTRODUCED — телефоны переданы; CLOSED — пара закрыта
 */
public record PairChanged(long pairId, long maleProfileId, long femaleProfileId, String what) {
}
