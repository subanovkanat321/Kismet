package kg.kismet.profile;

import kg.kismet.shared.Sex;

/** Менеджер одобрил анкету: она участвует в подборе. */
public record ProfileApproved(long profileId, Sex sex) {
}
