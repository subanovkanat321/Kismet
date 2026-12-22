package kg.kismet.moderation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kg.kismet.moderation.internal.Ladder.Kind;
import kg.kismet.moderation.internal.Ladder.Reason;

/** Лестница мер из ТЗ, раздел 8. */
class LadderTests {

	@Test
	void contactsWarningThenThreeDaysThenBan() {
		assertThat(Ladder.next(Reason.CONTACT, 0)).isEqualTo(Kind.WARNING);
		assertThat(Ladder.next(Reason.CONTACT, 1)).isEqualTo(Kind.RESTRICTION);
		assertThat(Ladder.next(Reason.CONTACT, 2)).isEqualTo(Kind.BAN);
		assertThat(Ladder.next(Reason.CONTACT, 5)).isEqualTo(Kind.BAN);
	}

	@Test
	void pressureThreeDaysThenBan() {
		assertThat(Ladder.next(Reason.PRESSURE, 0)).isEqualTo(Kind.RESTRICTION);
		assertThat(Ladder.next(Reason.PRESSURE, 1)).isEqualTo(Kind.BAN);
	}

	@Test
	void fakeHiddenMarriageAndMoneyBanAtOnce() {
		assertThat(Ladder.next(Reason.FAKE, 0)).isEqualTo(Kind.BAN);
		assertThat(Ladder.next(Reason.HID_MARRIAGE, 0)).isEqualTo(Kind.BAN);
		assertThat(Ladder.next(Reason.MONEY, 0)).isEqualTo(Kind.BAN);
	}

}
