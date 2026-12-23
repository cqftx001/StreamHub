package com.streamhub.user.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface RelationMapper {
    @Select("SELECT user_id FROM user_stat WHERE user_id = #{id} FOR UPDATE")
    Long lockStat(long id);

    @Insert("INSERT INTO user_follow (follower_id, followee_id) VALUES (#{follower}, #{author})")
    void follow(long follower, long author);

    @Delete("DELETE FROM user_follow WHERE follower_id = #{follower} AND followee_id = #{author}")
    int unfollow(long follower, long author);

    @Update("UPDATE user_stat SET following_count = following_count + #{delta} WHERE user_id = #{id}")
    void changeFollowing(long id, int delta);

    @Update("UPDATE user_stat SET follower_count = follower_count + #{delta} WHERE user_id = #{id}")
    void changeFollowers(long id, int delta);

    @Update("""
            UPDATE user_stat SET upgrade_requested = TRUE
            WHERE user_id = #{id} AND fanout_mode = 'PUSH'
              AND NOT upgrade_requested AND follower_count >= #{threshold}
            """)
    int requestUpgrade(long id, long threshold);

    @Select("SELECT follower_count FROM user_stat WHERE user_id = #{id}")
    long countFollowers(long id);

    @Update("""
            UPDATE user_stat SET fanout_mode = 'PULL'
            WHERE user_id = #{id} AND upgrade_requested AND fanout_mode = 'PUSH'
            """)
    int completeUpgrade(long id);
}
