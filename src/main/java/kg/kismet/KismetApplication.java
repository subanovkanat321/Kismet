package kg.kismet;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class KismetApplication {

	public static void main(String[] args) {
		SpringApplication.run(KismetApplication.class, args);
	}

}
