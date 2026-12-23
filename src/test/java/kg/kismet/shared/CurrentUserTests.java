package kg.kismet.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Правило «менеджер ведёт анкеты одного пола, главный — любые» — одно на весь код. */
class CurrentUserTests {

	@Test
	void chiefManagesEveryProfileEvenWithoutSex() {
		var chief = new CurrentUser(1, Role.CHIEF_MANAGER, null);

		assertThat(chief.manages(Sex.MALE)).isTrue();
		assertThat(chief.manages(Sex.FEMALE)).isTrue();
		assertThat(chief.manages(null)).isTrue();
	}

	@Test
	void managerManagesOnlyOwnSexAndNeverUnknown() {
		var womenManager = new CurrentUser(2, Role.MANAGER, Sex.FEMALE);

		assertThat(womenManager.manages(Sex.FEMALE)).isTrue();
		assertThat(womenManager.manages(Sex.MALE)).isFalse();
		assertThat(womenManager.manages(null)).isFalse();
	}

	/** Менеджер без пола — ошибка в данных. Он не становится «главным»: не видит никого. */
	@Test
	void managerWithoutSexManagesNobody() {
		var broken = new CurrentUser(3, Role.MANAGER, null);

		assertThat(broken.manages(Sex.MALE)).isFalse();
		assertThat(broken.manages(Sex.FEMALE)).isFalse();
		assertThat(broken.manages(null)).isFalse();
	}

	@Test
	void participantsManageNobody() {
		assertThat(new CurrentUser(4, Role.PARTICIPANT, null).manages(Sex.MALE)).isFalse();
		assertThat(new CurrentUser(5, Role.REPRESENTATIVE, null).manages(null)).isFalse();
	}

}
