package com.streamhub.common.redis;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RedisKeysTest {

    @Test
    void likeShardKeysUseTheWholeShardAsHashTag() {
        assertThat(RedisKeys.likeSet(42, 7)).isEqualTo("like:{42:7}");
        assertThat(hashTag(RedisKeys.likeSet(42, 7))).isEqualTo("42:7");
        assertThatThrownBy(() -> RedisKeys.likeSet(42, RedisKeys.LIKE_SHARDS))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shardsOfOneVideoSpreadOverManySlots() {
        List<String> keys = RedisKeys.likeSets(1_234_567_890_123L);
        assertThat(keys).hasSize(RedisKeys.LIKE_SHARDS).doesNotHaveDuplicates();
        Set<Integer> slots = new HashSet<>();
        keys.forEach(key -> slots.add(slot(key)));
        // 16 tags hashed into 16384 slots: collisions are possible but must be rare.
        assertThat(slots.size()).isGreaterThanOrEqualTo(14);
    }

    @Test
    void userAlwaysMapsToTheSameShard() {
        long userId = 1_870_000_000_000_000_001L;
        assertThat(RedisKeys.likeSetFor(9, userId)).isEqualTo(RedisKeys.likeSet(9, RedisKeys.likeShard(userId)));
        assertThat(RedisKeys.likeShard(userId)).isEqualTo(RedisKeys.likeShard(userId));
    }

    @Test
    void snowflakeIdsWithZeroSequenceStillSpreadEvenly() {
        // Low-traffic snowflake ids: timestamp << 22, worker id 1, sequence 0. Plain "id % 16" maps
        // all of them to the same shard.
        int[] counts = new int[RedisKeys.LIKE_SHARDS];
        int users = 16_000;
        for (int i = 0; i < users; i++) {
            long snowflake = ((1_700_000_000_000L + i * 7L) << 22) | (1L << 12);
            counts[RedisKeys.likeShard(snowflake)]++;
        }
        for (int count : counts) {
            assertThat(count).isBetween(800, 1200);
        }
    }

    @Test
    void otherKeysHaveNoHashTag() {
        assertThat(RedisKeys.inbox(5)).isEqualTo("inbox:5");
        assertThat(RedisKeys.outbox(5)).isEqualTo("outbox:5");
        assertThat(RedisKeys.feedDeleted(5)).isEqualTo("feed:deleted:5");
        assertThat(RedisKeys.exposure(5, LocalDate.of(2026, 12, 20))).isEqualTo("exp:5:20261220");
        assertThat(RedisKeys.authSession(77)).isEqualTo("auth:session:77");
        assertThat(RedisKeys.rateLimit("like", 5)).isEqualTo("rl:like:5");
        for (String key : List.of(RedisKeys.inbox(5), RedisKeys.pullFollow(5), RedisKeys.fanoutMode(5), RedisKeys.feedDeleted(5),
                RedisKeys.hotRank(), RedisKeys.newPool(), RedisKeys.videoDetail(5), RedisKeys.videoBloom())) {
            assertThat(key).doesNotContain("{").doesNotContain("}");
        }
    }

    /** Redis Cluster key slot: CRC16 (XMODEM) of the hash tag, or of the whole key, mod 16384. */
    static int slot(String key) {
        String tag = hashTag(key);
        byte[] bytes = (tag != null ? tag : key).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int crc = 0;
        for (byte b : bytes) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
            }
        }
        return (crc & 0xFFFF) % 16384;
    }

    private static String hashTag(String key) {
        int open = key.indexOf('{');
        if (open < 0) {
            return null;
        }
        int close = key.indexOf('}', open + 1);
        return close > open + 1 ? key.substring(open + 1, close) : null;
    }
}
