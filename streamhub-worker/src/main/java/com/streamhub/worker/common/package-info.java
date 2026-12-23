/**
 * Worker-wide infrastructure shared by the feed, like and heat packages (e.g. scheduling, DLQ handling).
 * Kafka serialization, retries and dead-lettering already come from streamhub-common
 * ({@code KafkaMessagingAutoConfiguration}); do not configure them again here.
 */
package com.streamhub.worker.common;
