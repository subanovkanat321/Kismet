package kg.kismet.identity.internal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration(proxyBeanMethods = false)
class IdentityConfiguration {

	/**
	 * Хеши вида {@code {bcrypt}$2a$10$...}: префикс говорит, каким алгоритмом считан хеш.
	 * Когда bcrypt устареет, новые пароли пойдут новым алгоритмом, а старые продолжат работать.
	 */
	@Bean
	PasswordEncoder passwordEncoder() {
		return PasswordEncoderFactories.createDelegatingPasswordEncoder();
	}

}
