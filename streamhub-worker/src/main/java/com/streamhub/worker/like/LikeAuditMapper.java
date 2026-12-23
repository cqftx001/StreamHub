package com.streamhub.worker.like;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface LikeAuditMapper {
    @Select("""
            SELECT video_id FROM interaction_video_counter
            WHERE like_updated_at >= NOW(6) - INTERVAL 7 DAY AND video_id > #{after}
            ORDER BY video_id LIMIT 500
            """)
    List<Long> recent(long after);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM interaction_like_compensation WHERE video_id=#{video})
                OR EXISTS(SELECT 1 FROM interaction_video_counter
                          WHERE video_id=#{video} AND like_updated_at >= NOW(6) - INTERVAL #{seconds} SECOND)
            """)
    boolean busy(long video, long seconds);

    @Select("""
            SELECT user_id FROM interaction_like_record
            WHERE video_id=#{video} AND status=1 FOR UPDATE
            """)
    List<Long> lockActive(long video);

    @Insert("""
            INSERT INTO interaction_video_counter(video_id, like_count)
            SELECT #{video}, actual.total FROM
              (SELECT COUNT(*) AS total FROM interaction_like_record WHERE video_id=#{video} AND status=1) actual
            ON DUPLICATE KEY UPDATE like_count = actual.total
            """)
    void correct(long video);
}
