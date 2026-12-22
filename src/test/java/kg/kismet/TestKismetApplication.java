package kg.kismet;

import org.springframework.boot.SpringApplication;

public class TestKismetApplication {

	public static void main(String[] args) {
		SpringApplication.from(KismetApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
