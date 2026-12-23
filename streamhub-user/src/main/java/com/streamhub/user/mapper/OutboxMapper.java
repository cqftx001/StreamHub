package com.streamhub.user.mapper;

import com.streamhub.user.entity.OutboxEvent;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface OutboxMapper {
    @Insert("""
            INSERT INTO user_event_outbox (topic, partition_key, event_type, payload)
            VALUES (#{topic}, #{key}, #{type}, #{payload})
            """)
    void enqueue(String topic, String key, String type, String payload);

    // A failed follow must stay ahead of a later unfollow even during backoff.
    @Select("""
            SELECT e.id, e.topic, e.event_type, e.payload FROM user_event_outbox e
            WHERE e.retry_at <= CURRENT_TIMESTAMP(3)
              AND NOT EXISTS (
                SELECT 1 FROM user_event_outbox older
                WHERE older.topic = e.topic AND older.partition_key = e.partition_key AND older.id < e.id
              )
            ORDER BY e.retry_at, e.id LIMIT 100
            """)
    List<OutboxEvent> due();

    // Commit this lease before network I/O. Another instance can recover abandoned rows.
    @Update("""
            UPDATE user_event_outbox SET retry_at = CURRENT_TIMESTAMP(3) + INTERVAL 4 MINUTE
            WHERE id = #{id} AND retry_at <= CURRENT_TIMESTAMP(3)
            """)
    int claim(long id);

    @Update("UPDATE user_event_outbox SET retry_at = CURRENT_TIMESTAMP(3) + INTERVAL 10 SECOND WHERE id = #{id}")
    void retry(long id);

    @Delete("DELETE FROM user_event_outbox WHERE id = #{id}")
    void acknowledge(long id);
}
