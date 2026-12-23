package com.streamhub.feed.service;

import com.streamhub.feed.config.RecallProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/** Each pool has its own bounded workers and no backlog. Saturation degrades just that pool. */
@Component
class RecallPools {
    private final HotRanking ranking;
    private final FollowingFeedService following;
    private final long budgetNanos;
    private final ThreadPoolExecutor requests;
    private final Pool hot;
    private final Pool followed;
    private final Pool fresh;

    RecallPools(HotRanking ranking, FollowingFeedService following, RecallProperties config) {
        this.ranking = ranking;
        this.following = following;
        budgetNanos = Math.max(config.hot().timeout().toNanos(),
                Math.max(config.following().timeout().toNanos(), config.fresh().timeout().toNanos()));
        requests = executor("requests", config.threads() * 3);
        hot = new Pool("hot", config.threads(), config.hot());
        followed = new Pool("following", config.threads(), config.following());
        fresh = new Pool("fresh", config.threads(), config.fresh());
    }

    private static ThreadPoolExecutor executor(String name, int threads) {
        var executor = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
                Thread.ofPlatform().daemon().name("recall-" + name + "-", 0).factory());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    // Keep all external I/O off the caller, including exposure, video metadata and snapshot filtering.
    // Leave a small part of the overall budget for the local response and scheduling overhead.
    <T> T bounded(LongFunction<T> work, Supplier<T> local) {
        long deadline = System.nanoTime() + budgetNanos - Math.min(budgetNanos / 5, TimeUnit.MILLISECONDS.toNanos(10));
        Future<T> task;
        try {
            task = requests.submit(() -> work.apply(deadline));
        } catch (RejectedExecutionException full) {
            return local.get();
        }
        try {
            return task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException unavailable) {
            // A stuck client must not delay the response or prevent other requests using the snapshot.
        }
        task.cancel(true);
        return local.get();
    }

    record Candidates(List<Long> hot, List<Long> following, List<Long> fresh) {}

    Candidates recall(long user, int size, DailyExposure.Session exposure, long deadline) {
        int hotCount = Math.max(size, 3 * Math.ceilDiv(size * 6, 10));
        int followCount = 3 * Math.ceilDiv(size * 3, 10);
        int freshCount = 3 * Math.ceilDiv(size, 10);
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException();
        }
        // Reserve time to filter, assemble and claim the selected page after the slowest pool yields.
        long limit = remaining - Math.min(remaining / 4, TimeUnit.MILLISECONDS.toNanos(10));
        var popular = hot.submit(limit, () -> unexposedHot(hotCount, exposure, false));
        var personal = followed.submit(limit, () -> following.page(user, null, followCount).items().stream()
                .map(item -> Long.valueOf(item.videoId())).toList());
        var recent = fresh.submit(limit, () -> ranking.fresh(freshCount));
        var ids = popular.join();
        return new Candidates(ids.isEmpty() ? unexposedHot(hotCount, exposure, true) : ids, personal.join(), recent.join());
    }

    // An active viewer can exhaust the first 3x block. Walk deeper within the same deadline,
    // bounding work by the 1000 entries in the ranking, including on snapshot fallback.
    private List<Long> unexposedHot(int count, DailyExposure.Session exposure, boolean cached) {
        List<Long> result = new ArrayList<>();
        List<Long> snapshot = cached ? ranking.cached() : List.of();
        int limit = cached ? snapshot.size() : 1000;
        int offset = 0;
        int chunk = count;
        while (offset < limit && result.size() < count && !Thread.currentThread().isInterrupted()) {
            int length = Math.min(chunk, limit - offset);
            var block = cached ? snapshot.subList(offset, offset + length) : ranking.hot(offset, length);
            var seen = exposure.seen(block);
            block.stream().filter(id -> !seen.contains(id)).limit(count - result.size()).forEach(result::add);
            if (block.size() < length) {
                break;
            }
            offset += length;
            chunk = Math.min(chunk * 2, 128);
        }
        return result;
    }

    @PreDestroy
    void close() {
        requests.shutdownNow();
        hot.workers.shutdownNow();
        followed.workers.shutdownNow();
        fresh.workers.shutdownNow();
    }

    private static final class Pool {
        private final RecallProperties.Pool config;
        private final ThreadPoolExecutor workers;

        Pool(String name, int threads, RecallProperties.Pool config) {
            this.config = config;
            workers = executor(name, threads);
        }

        CompletableFuture<List<Long>> submit(long limit, Supplier<List<Long>> recall) {
            // orTimeout alone does not interrupt a sleeping task. Cancel it to release this pool's worker.
            var result = new CompletableFuture<List<Long>>();
            try {
                var task = workers.submit(() -> {
                    try {
                        Thread.sleep(config.delay());
                        if (config.fail()) {
                            throw new IllegalStateException("Injected recall failure");
                        }
                        result.complete(recall.get());
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        result.completeExceptionally(interrupted);
                    } catch (RuntimeException failure) {
                        result.completeExceptionally(failure);
                    }
                });
                return result.orTimeout(Math.min(limit, config.timeout().toNanos()), TimeUnit.NANOSECONDS)
                        .exceptionally(failure -> {
                            task.cancel(true);
                            return List.of();
                        });
            } catch (RejectedExecutionException saturated) {
                return CompletableFuture.completedFuture(List.of());
            }
        }
    }
}
