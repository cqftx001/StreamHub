package com.streamhub.user.mapper;

import com.streamhub.user.dto.UpdateProfile;
import com.streamhub.user.vo.UserProfile;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ProfileMapper {

    @Insert("""
            INSERT INTO user_profile (user_id, nickname) VALUES (#{id}, CONCAT('User ', #{id}))
            ON DUPLICATE KEY UPDATE user_id = user_id
            """)
    void createProfile(long id);

    @Insert("INSERT INTO user_stat (user_id) VALUES (#{id}) ON DUPLICATE KEY UPDATE user_id = user_id")
    void createStats(long id);

    @Select("""
            SELECT CAST(p.user_id AS CHAR) AS user_id, p.nickname, p.bio, p.avatar_url,
                   s.follower_count, s.following_count
            FROM user_profile p JOIN user_stat s USING (user_id) WHERE p.user_id = #{id}
            """)
    UserProfile find(long id);

    @Update("""
            UPDATE user_profile SET nickname = TRIM(#{profile.nickname}),
                bio = COALESCE(#{profile.bio}, ''), avatar_url = #{profile.avatarUrl}
            WHERE user_id = #{id}
            """)
    void update(long id, UpdateProfile profile);
}
