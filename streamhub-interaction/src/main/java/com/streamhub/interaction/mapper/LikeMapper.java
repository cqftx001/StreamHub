package com.streamhub.interaction.mapper;

import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.port.VideoCounters;
import com.streamhub.interaction.entity.LikedUser;
import com.streamhub.interaction.entity.LikedVideo;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface LikeMapper {
    record Shard(long videoId, int index) {
    }

    @Select("""
            <script>
            SELECT video_id, shard, user_id FROM interaction_like_record
            WHERE status = 1 AND (video_id, shard) IN
            <foreach collection="missing" item="s" open="(" separator="," close=")">
                (#{s.videoId}, #{s.index})
            </foreach>
            </script>
            """)
    List<LikedUser> likedUsers(Collection<Shard> missing);

    @Select("""
            <script>
            SELECT video_id, like_count, comment_count, favorite_count, play_count
            FROM interaction_video_counter WHERE video_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<VideoCounters> counters(Collection<Long> ids);

    @Insert("""
            INSERT INTO interaction_like_compensation (event_id,video_id,user_id,delta,occurred_at)
            VALUES (#{eventId},#{videoId},#{userId},#{delta},#{occurredAt})
            ON DUPLICATE KEY UPDATE event_id = event_id
            """)
    void compensate(LikeChanged event);

    /** Persisted likes of one user, newest first; {@code beforeAt == null} starts at the newest. */
    @Select("""
            <script>
            SELECT video_id, event_at AS liked_at FROM interaction_like_record
            WHERE user_id = #{user} AND status = 1
            <if test="beforeAt != null">
              AND (event_at &lt; #{beforeAt} OR (event_at = #{beforeAt} AND video_id &lt; #{beforeVideo}))
            </if>
            ORDER BY event_at DESC, video_id DESC LIMIT #{limit}
            </script>
            """)
    List<LikedVideo> likedVideos(long user, LocalDateTime beforeAt, long beforeVideo, int limit);
}
