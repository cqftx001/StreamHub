package com.streamhub.video.mapper;

import com.streamhub.common.event.VideoDeleted;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface VideoEditMapper {
    @Update("""
            UPDATE video_info SET title = #{title}
            WHERE id = #{id} AND author_id = #{author} AND status = 'PUBLISHED'
            """)
    int rename(long id, long author, String title);

    @Update("""
            UPDATE video_info SET status = 'DELETED', deleted_at = #{occurredAt}, event_id = #{eventId},
                next_dispatch_at = CURRENT_TIMESTAMP(3) + INTERVAL 1 MINUTE
            WHERE id = #{videoId} AND author_id = #{authorId} AND status = 'PUBLISHED'
            """)
    int delete(VideoDeleted event);

    @Select("""
            SELECT event_id, id, author_id, deleted_at FROM video_info
            WHERE status = 'DELETED' AND next_dispatch_at <= CURRENT_TIMESTAMP(3)
            ORDER BY next_dispatch_at LIMIT 100
            """)
    List<VideoDeleted> pending();

    @Update("""
            UPDATE video_info SET next_dispatch_at = CURRENT_TIMESTAMP(3) + INTERVAL 1 MINUTE
            WHERE id = #{videoId} AND status = 'DELETED' AND event_id = #{eventId}
              AND next_dispatch_at <= CURRENT_TIMESTAMP(3)
            """)
    int defer(VideoDeleted event);

    @Update("""
            UPDATE video_info SET next_dispatch_at = NULL
            WHERE id = #{videoId} AND status = 'DELETED' AND event_id = #{eventId}
            """)
    void confirmed(VideoDeleted event);
}
