package com.streamhub.transcoder.mapper;

import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.event.VideoUploaded;
import com.streamhub.transcoder.entity.Media;
import com.streamhub.transcoder.entity.SourceVideo;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface TranscodeMapper {
    @Update("""
            UPDATE video_info SET lease_token = #{token}, lease_until = CURRENT_TIMESTAMP(3) + INTERVAL 45 MINUTE
            WHERE id = #{event.videoId} AND author_id = #{event.authorId} AND status = 'TRANSCODING'
              AND event_id = #{event.eventId} AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))
            """)
    int claim(VideoUploaded event, String token);

    @Select("SELECT id, author_id, object_key, md5, size_bytes FROM video_info WHERE id = #{id}")
    SourceVideo source(long id);

    @Select("""
            SELECT playback_key, cover_key, duration_seconds FROM video_media_file
            WHERE md5 = #{md5} AND size_bytes = #{sizeBytes} AND object_key = #{objectKey}
            """)
    Media reusable(SourceVideo video);

    @Insert("""
            INSERT INTO video_media_file (md5, size_bytes, object_key, playback_key, cover_key, duration_seconds)
            VALUES (#{source.md5}, #{source.sizeBytes}, #{source.objectKey}, #{media.playbackKey},
                    #{media.coverKey}, #{media.durationSeconds})
            ON DUPLICATE KEY UPDATE md5 = md5
            """)
    void register(SourceVideo source, Media media);

    @Update("""
            UPDATE video_info SET lease_token = NULL, lease_until = NULL
            WHERE id = #{id} AND lease_token = #{token}
            """)
    void release(long id, String token);

    @Update("""
            UPDATE video_info v JOIN video_media_file f ON f.md5 = v.md5 AND f.size_bytes = v.size_bytes
            SET v.status = 'PUBLISHED', v.published_at = #{event.occurredAt}, v.event_id = #{event.eventId},
                v.object_key = f.object_key, v.next_dispatch_at = CURRENT_TIMESTAMP(3) + INTERVAL 1 MINUTE,
                v.lease_token = NULL, v.lease_until = NULL
            WHERE v.id = #{event.videoId} AND v.lease_token = #{token} AND v.status = 'TRANSCODING'
            """)
    int publish(VideoPublished event, String token);

    @Update("""
            UPDATE video_info SET status = 'FAILED', next_dispatch_at = NULL
            WHERE id = #{videoId} AND status = 'TRANSCODING' AND event_id = #{eventId}
              AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))
            """)
    int fail(VideoUploaded event);

    @Select("""
            SELECT event_id, id, author_id, published_at FROM video_info
            WHERE status = 'PUBLISHED' AND next_dispatch_at <= CURRENT_TIMESTAMP(3)
            ORDER BY next_dispatch_at LIMIT 100
            """)
    List<VideoPublished> pending();

    @Update("""
            UPDATE video_info SET next_dispatch_at = CURRENT_TIMESTAMP(3) + INTERVAL 1 MINUTE
            WHERE id = #{videoId} AND event_id = #{eventId} AND next_dispatch_at <= CURRENT_TIMESTAMP(3)
            """)
    int defer(VideoPublished event);

    @Update("UPDATE video_info SET next_dispatch_at = NULL WHERE id = #{videoId} AND event_id = #{eventId}")
    void confirmed(VideoPublished event);
}
