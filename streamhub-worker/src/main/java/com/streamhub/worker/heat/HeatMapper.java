package com.streamhub.worker.heat;

import com.streamhub.common.port.VideoCounters;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Mapper
interface HeatMapper {
    @Select("""
            SELECT COUNT(*) = 2 FROM information_schema.tables WHERE table_schema = DATABASE()
              AND table_name IN ('video_info', 'interaction_video_counter')
            """)
    boolean ready();

    // interaction V5002 adds count_updated_at; the API may not have migrated yet.
    @Select("""
            SELECT COUNT(*) = 1 FROM information_schema.columns WHERE table_schema = DATABASE()
              AND table_name = 'interaction_video_counter' AND column_name = 'count_updated_at'
            """)
    boolean countScanReady();

    record CountChange(long videoId, LocalDateTime changedAt) {}

    /**
     * Videos whose comment or favorite counts changed and whose hot score is not refreshed yet
     * ({@code count_updated_at} is set by the API and cleared here once the score is written), in video id
     * order within {@code (afterVideo, upperVideo]}.
     */
    @Select("""
            SELECT video_id, count_updated_at AS changed_at FROM interaction_video_counter
            WHERE count_updated_at IS NOT NULL AND video_id > #{afterVideo} AND video_id <= #{upperVideo}
            ORDER BY video_id LIMIT #{limit}
            """)
    List<CountChange> pendingCounts(long afterVideo, long upperVideo, int limit);

    /** The largest pending video id when a scan starts; rows above it wait for the next scan. */
    @Select("SELECT MAX(video_id) FROM interaction_video_counter WHERE count_updated_at IS NOT NULL")
    Long maxPendingVideo();

    /** Clears only rows not changed again since they were read, so a concurrent change stays pending. */
    @Update("""
            <script>
            UPDATE interaction_video_counter SET count_updated_at = NULL
            WHERE (video_id, count_updated_at) IN
            <foreach collection="done" item="c" open="(" separator="," close=")">(#{c.videoId}, #{c.changedAt})</foreach>
            </script>
            """)
    int markRefreshed(List<CountChange> done);

    @Select("SELECT GET_LOCK(CONCAT(DATABASE(), '.feed_heat'), 10)")
    Integer lockRanking();

    @Select("SELECT RELEASE_LOCK(CONCAT(DATABASE(), '.feed_heat'))")
    Integer unlockRanking();

    @Select("""
            <script>
            SELECT video_id, like_count, comment_count, favorite_count, play_count
            FROM interaction_video_counter WHERE video_id IN
            <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
            </script>
            """)
    List<VideoCounters> counters(Collection<Long> ids);

    record Publication(long videoId, LocalDateTime publishedAt) {}

    @Select("""
            <script>
            SELECT id AS video_id, published_at FROM video_info
            WHERE status = 'PUBLISHED' AND published_at IS NOT NULL AND id IN
            <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
            </script>
            """)
    List<Publication> publications(List<Long> ids);
}
