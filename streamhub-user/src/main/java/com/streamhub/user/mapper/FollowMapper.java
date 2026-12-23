package com.streamhub.user.mapper;

import com.streamhub.common.port.FanoutMode;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface FollowMapper {
    @Select("""
            SELECT follower_id FROM user_follow
            WHERE followee_id = #{authorId} AND follower_id > #{after}
            ORDER BY follower_id LIMIT #{limit}
            """)
    List<Long> followers(long authorId, long after, int limit);

    @Select("""
            SELECT followee_id FROM user_follow
            WHERE follower_id = #{userId} AND followee_id > #{after}
            ORDER BY followee_id LIMIT #{limit}
            """)
    List<Long> followees(long userId, long after, int limit);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM user_follow
                          WHERE follower_id = #{followerId} AND followee_id = #{followeeId})
            """)
    boolean isFollowing(long followerId, long followeeId);

    @Select("""
            <script>
            SELECT followee_id FROM user_follow WHERE follower_id = #{userId} AND followee_id IN
            <foreach collection="authorIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    Set<Long> followingAmong(long userId, Collection<Long> authorIds);

    @Select("SELECT fanout_mode FROM user_stat WHERE user_id = #{authorId}")
    FanoutMode fanoutMode(long authorId);
}
