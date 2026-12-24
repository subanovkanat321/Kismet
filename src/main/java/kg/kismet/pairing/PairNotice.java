package kg.kismet.pairing;

/**
 * В паре есть сообщение для одного из двоих — второй его не получает.
 *
 * @param toProfileId анкета человека, которому сообщение
 * @param what ENGAGED_ASKED — второй человек отметил, что они договорились о сватовстве или никахе;
 * HELP_UNREACHED — менеджер не смог дозвониться по просьбе о помощи
 */
public record PairNotice(long pairId, long toProfileId, String what) {
}
