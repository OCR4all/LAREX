package de.uniwue.zpd.dachs.larex.backend;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	private static final PostgreSQLContainer<?> POSTGRES =
			new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.7-alpine"))
					.withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=500");

	@Bean(destroyMethod = "")
	@ServiceConnection
	PostgreSQLContainer<?> postgresContainer() {
		return POSTGRES;
	}

}
