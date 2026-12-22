package kg.kismet.shared;

public enum Sex {

	MALE, FEMALE;

	public Sex opposite() {
		return this == MALE ? FEMALE : MALE;
	}

}
