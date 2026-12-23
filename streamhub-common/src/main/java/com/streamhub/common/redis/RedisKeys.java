package com.streamhub.common.redis;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * The only place that builds Redis keys.
 *
 * <p>Redis Cluster rule: a Lua script or multi-key command may only touch keys in one slot. Only the
 * like shards need a hash tag ({@code like:{videoId:shard}}); every other key here is used with
 * single-key commands, so it carries no braces and spreads over the cluster by its whole name.
 */
public final class RedisKeys {

    /**
     * Number of like shards per video. Fixed up front: changing it moves users to other
     * shards, so it needs a data migration.
     */
    public static final int LIKE_SHARDS = 16;

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private RedisKeys() {
    }

    // ---- auth ----

    /** String {@code accountId:jti}: the access token that is current for a session. */
    public static String authSession(long sessionId) {
        return "auth:session:" + sessionId;
    }

    /** Failed-login counter per e-mail; the e-mail is passed already hashed (SHA-256 hex). */
    public static String loginFailByEmail(String emailSha256) {
        return "auth:login-fail:email:" + emailSha256;
    }

    /** Failed-login counter per client IP. */
    public static String loginFailByIp(String clientIp) {
        return "auth:login-fail:ip:" + clientIp;
    }

    // ---- feed (flow ①) ----

    /** ZSet of video ids pushed to a user's following feed, score = publish time. */
    public static String inbox(long userId) {
        return "inbox:" + userId;
    }

    /** ZSet of an author's own videos, score = publish time. Read by pull mode and the profile page. */
    public static String outbox(long authorId) {
        return "outbox:" + authorId;
    }

    /** Set of the PULL-mode authors a user follows. */
    public static String pullFollow(long userId) {
        return "pull_follow:" + userId;
    }

    /** String {@code PUSH} or {@code PULL}: cached fan-out mode of an author. */
    public static String fanoutMode(long authorId) {
        return "fanout_mode:" + authorId;
    }

    /**
     * String tombstone of a deleted video, with a TTL. Lets the fan-out drop a publish event that arrives
     * after the delete (the two topics are consumed independently).
     */
    public static String feedDeleted(long videoId) {
        return "feed:deleted:" + videoId;
    }

    // ---- recommend (flow ②) ----

    /** Bloom filter of the videos already served to a user on one day (impression dedup). */
    public static String exposure(long userId, LocalDate day) {
        return "exp:" + userId + ":" + DAY.format(day);
    }

    /** ZSet hot ranking, score = hot score. */
    public static String hotRank() {
        return "rank:hot";
    }

    /** ZSet of videos published in the last 48 hours, score = publish time. */
    public static String newPool() {
        return "pool:new";
    }

    // ---- likes (flow ③) ----

    /**
     * The shard a user's like of any video lives in. The user id is mixed first: snowflake ids end in a
     * per-millisecond sequence that is usually 0 at low traffic, so {@code userId % 16} would put almost
     * every user in shard 0.
     */
    public static int likeShard(long userId) {
        return (int) Long.remainderUnsigned(mix(userId), LIKE_SHARDS);
    }

    /**
     * Set of user ids who like {@code videoId} and fall in {@code shard}. The braces are a real hash tag:
     * a Lua script that touches only this key is cluster-safe, and the 16 shards of one video land in
     * different slots, so a hot video is spread across nodes.
     */
    public static String likeSet(long videoId, int shard) {
        if (shard < 0 || shard >= LIKE_SHARDS) {
            throw new IllegalArgumentException("shard out of range: " + shard);
        }
        return "like:{" + videoId + ":" + shard + "}";
    }

    /** The shard key holding {@code userId}'s like of {@code videoId}. */
    public static String likeSetFor(long videoId, long userId) {
        return likeSet(videoId, likeShard(userId));
    }

    /** All shard keys of a video; the like count is the sum of their SCARD (read with a pipeline). */
    public static List<String> likeSets(long videoId) {
        List<String> keys = new ArrayList<>(LIKE_SHARDS);
        for (int shard = 0; shard < LIKE_SHARDS; shard++) {
            keys.add(likeSet(videoId, shard));
        }
        return keys;
    }

    // ---- video (flow ④) ----

    /** Cached video detail. */
    public static String videoDetail(long videoId) {
        return "video:" + videoId;
    }

    /** Bloom filter of existing video ids (cache penetration guard). */
    public static String videoBloom() {
        return "bf:video";
    }

    // ---- rate limiting ----

    /** ZSet sliding window for one API and one user. */
    public static String rateLimit(String api, long userId) {
        return "rl:" + api + ":" + userId;
    }

    /** SplitMix64 finalizer: spreads sequential or low-entropy ids evenly. */
    private static long mix(long value) {
        long z = value + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
