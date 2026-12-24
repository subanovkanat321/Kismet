package kg.kismet;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

import kg.kismet.identity.internal.StaffFixture;

/**
 * Тест всего приложения через API с настоящей базой (Testcontainers). Все такие тесты делят
 * один Spring-контекст и одну базу, поэтому каждый создаёт себе новых людей ({@link TestWorld}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import({ TestcontainersConfiguration.class, TestWorld.class, StaffFixture.class, TestMailbox.class,
		FailingBackgroundWork.class, PasswordWorkProbe.class })
@SpringBootTest
@AutoConfigureMockMvc
public @interface IntegrationTest {
}
