package com.streamhub.api;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * Real MySQL, Redis and Kafka for integration tests (Docker required). Import it with
 * {@code @Import(TestInfrastructure.class)}; Spring reuses one set of containers for every test class
 * that shares the same context configuration.
 *
 * <p>Redis runs as a single node here: code under test must only issue single-key commands (or Lua on
 * one hash-tagged key), so it behaves the same as on the cluster. Cluster-specific checks are run
 * manually against the docker compose stack.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    @Bean
    @ServiceConnection
    MySQLContainer mysql() {
        return new MySQLContainer("mysql:8.4").withDatabaseName("streamhub");
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.1.0");
    }
}
