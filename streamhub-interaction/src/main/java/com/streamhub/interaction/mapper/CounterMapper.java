package com.streamhub.interaction.mapper;

import org.apache.ibatis.annotations.Insert;

/**
 * Comment and favorite counts change in the same transaction as their rows. {@code count_updated_at} lets
 * the worker find videos whose hot score needs recomputing.
 */
public interface CounterMapper {
    @Insert("""
            INSERT INTO interaction_video_counter (video_id, comment_count, count_updated_at)
            VALUES (#{video}, GREATEST(0, #{delta}), NOW(6))
            ON DUPLICATE KEY UPDATE comment_count = GREATEST(0, comment_count + #{delta}), count_updated_at = NOW(6)
            """)
    void addComments(long video, long delta);

    @Insert("""
            INSERT INTO interaction_video_counter (video_id, favorite_count, count_updated_at)
            VALUES (#{video}, GREATEST(0, #{delta}), NOW(6))
            ON DUPLICATE KEY UPDATE favorite_count = GREATEST(0, favorite_count + #{delta}), count_updated_at = NOW(6)
            """)
    void addFavorites(long video, long delta);
}
