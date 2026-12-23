package com.streamhub.video.mapper;

import com.streamhub.video.entity.Video;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface VideoMapper {
    String COLUMNS = "id, author_id, title, md5, size_bytes, object_key, upload_id, status, event_id, created_at";

    @Select("SELECT object_key FROM video_media_file WHERE md5 = #{md5} AND size_bytes = #{size}")
    String reusable(String md5, long size);

    @Insert("""
            INSERT INTO video_info (id, author_id, title, md5, size_bytes, object_key, upload_id,
                                    status, event_id, created_at, next_dispatch_at)
            VALUES (#{id}, #{authorId}, #{title}, #{md5}, #{sizeBytes}, #{objectKey}, #{uploadId},
                    #{status}, #{eventId}, #{createdAt},
                    IF(#{status} = 'TRANSCODING', CURRENT_TIMESTAMP(3) + INTERVAL 5 MINUTE, NULL))
            """)
    void insert(Video video);

    @Select("SELECT " + COLUMNS + " FROM video_info WHERE id = #{id} AND author_id = #{author} AND status != 'DELETED'")
    Video owned(long id, long author);

    @Update("""
            UPDATE video_info SET status = 'TRANSCODING', next_dispatch_at = CURRENT_TIMESTAMP(3) + INTERVAL 5 MINUTE
            WHERE id = #{id} AND status = 'UPLOADING'
            """)
    int begin(long id);

    @Select("SELECT " + COLUMNS + " " + """
             FROM video_info WHERE status = 'TRANSCODING' AND next_dispatch_at <= CURRENT_TIMESTAMP(3)
             AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))
             ORDER BY next_dispatch_at LIMIT 100
            """)
    List<Video> stalled();

    @Update("""
            UPDATE video_info SET next_dispatch_at = CURRENT_TIMESTAMP(3) + INTERVAL 5 MINUTE
            WHERE id = #{id} AND status = 'TRANSCODING' AND next_dispatch_at <= CURRENT_TIMESTAMP(3)
              AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(3))
            """)
    int defer(long id);
}
