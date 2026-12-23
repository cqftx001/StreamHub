/**
 * Like persistence (flow ③): batched consumer of {@code interaction.like}, the compensation job for
 * failed sends, and the Redis-vs-MySQL reconciliation job.
 */
package com.streamhub.worker.like;
