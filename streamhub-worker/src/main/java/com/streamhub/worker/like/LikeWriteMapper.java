package com.streamhub.worker.like;

import com.streamhub.common.event.LikeChanged;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface LikeWriteMapper {
    @Select("""
            SELECT COUNT(*) = 3 FROM information_schema.tables WHERE table_schema = DATABASE()
              AND table_name IN ('interaction_like_record','interaction_video_counter','interaction_like_compensation')
            """)
    boolean ready();

    // Establish inactive rows under a write lock. With Connector/J's default CLIENT_FOUND_ROWS,
    // an insert and a duplicate no-op both report 1. After seeding, only a real flip reports 2.
    @Insert("""
            <script>
            INSERT INTO interaction_like_record (video_id,user_id,shard,status,event_at) VALUES
            <foreach collection="changes" item="c" separator=",">
                (#{c.videoId},#{c.userId},#{c.shard},0,'1970-01-01')
            </foreach>
            ON DUPLICATE KEY UPDATE video_id = video_id
            </script>
            """)
    void seed(List<LikeWriteService.Change> changes);

    @Insert("""
            INSERT INTO interaction_like_record (video_id,user_id,shard,status,event_at)
            VALUES (#{videoId},#{userId},#{shard},#{status},#{at})
            ON DUPLICATE KEY UPDATE status = IF(event_at < #{at}, #{status}, status)
            """)
    int apply(LikeWriteService.Change change);

    // Moving the timestamp is not a status change. Keep it out of the affected-row calculation.
    @Insert("""
            <script>
            INSERT INTO interaction_like_record (video_id,user_id,shard,status,event_at) VALUES
            <foreach collection="changes" item="c" separator=",">
                (#{c.videoId},#{c.userId},#{c.shard},#{c.status},#{c.at})
            </foreach> AS incoming
            ON DUPLICATE KEY UPDATE event_at = GREATEST(interaction_like_record.event_at, incoming.event_at)
            </script>
            """)
    void advance(List<LikeWriteService.Change> changes);

    @Insert("""
            INSERT INTO interaction_video_counter (video_id, like_count) VALUES (#{video}, GREATEST(0, #{delta}))
            ON DUPLICATE KEY UPDATE like_count = GREATEST(0, like_count + #{delta}), like_updated_at = NOW(6)
            """)
    void increment(long video, long delta);

    @Select("""
            SELECT event_id,video_id,user_id,delta,occurred_at FROM interaction_like_compensation
            WHERE next_attempt_at <= NOW(6) ORDER BY next_attempt_at,event_id LIMIT 200
            """)
    List<LikeChanged> pending();

    @Update("""
            UPDATE interaction_like_compensation SET next_attempt_at = NOW(6) + INTERVAL 1 MINUTE
            WHERE event_id = #{id} AND next_attempt_at <= NOW(6)
            """)
    int claim(String id);

    @Delete("DELETE FROM interaction_like_compensation WHERE event_id = #{id}")
    void confirm(String id);
}
