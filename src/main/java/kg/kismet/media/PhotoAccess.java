package kg.kismet.media;

import kg.kismet.shared.CurrentUser;

/**
 * Кто из участников вправе видеть фото чужой анкеты. Модуль media сам этого не знает:
 * правило («только после взаимного интереса») живёт в модуле pairing, который и реализует
 * этот интерфейс. Право вычисляется при каждом показе из текущего состояния пары.
 */
public interface PhotoAccess {

	boolean maySeePhotos(CurrentUser viewer, long profileId);

}
