package com.streamhub.video.mapper;

import com.streamhub.video.entity.VideoMetadata;
import org.apache.ibatis.annotations.Select;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface VideoDetailMapper {
    @Select("SELECT id FROM video_info WHERE id > #{after} ORDER BY id LIMIT 1000")
    List<Long> idsAfter(long after);

    // Keep pending uploads distinguishable from missing rows. A negative cache entry must never
    // hide an upload when the independent transcoder changes its status to PUBLISHED.
    @Select("""
            <script>
            SELECT v.id, v.author_id, v.title,
                   IF(v.status = 'PUBLISHED' AND f.md5 IS NOT NULL, v.published_at, NULL) AS published_at,
                   f.playback_key, f.cover_key, COALESCE(f.duration_seconds, 0) AS duration_seconds
            FROM video_info v LEFT JOIN video_media_file f ON v.md5 = f.md5 AND v.size_bytes = f.size_bytes
            WHERE v.status != 'DELETED' AND v.id IN
            <foreach item="id" collection="ids" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<VideoMetadata> details(Collection<Long> ids);

    @Select("""
            <script>
            SELECT v.id, v.author_id, v.title, v.published_at, f.playback_key, f.cover_key, f.duration_seconds
            FROM video_info v JOIN video_media_file f ON v.md5 = f.md5 AND v.size_bytes = f.size_bytes
            WHERE v.author_id = #{author} AND v.status = 'PUBLISHED'
            <if test="before != null">
              AND (v.published_at &lt; #{before} OR (v.published_at = #{before} AND v.id &lt; #{id}))
            </if>
            ORDER BY v.published_at DESC, v.id DESC LIMIT #{limit}
            </script>
            """)
    List<VideoMetadata> byAuthor(long author, Instant before, long id, int limit);
}
