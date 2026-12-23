package com.streamhub.interaction.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;

public interface FavoriteMapper {
    /** 1 when the favorite is new, 0 when the (user, video) key already existed. */
    @Insert("INSERT IGNORE INTO interaction_favorite (user_id, video_id) VALUES (#{user}, #{video})")
    int add(long user, long video);

    @Delete("DELETE FROM interaction_favorite WHERE user_id = #{user} AND video_id = #{video}")
    int remove(long user, long video);
}
