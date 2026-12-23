package com.streamhub.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamhub.auth.entity.AuthRefreshToken;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

@Mapper
public interface AuthRefreshTokenMapper extends BaseMapper<AuthRefreshToken> {

    @Select("SELECT * FROM auth_refresh_token WHERE token_hash = #{tokenHash}")
    AuthRefreshToken selectByHash(@Param("tokenHash") String tokenHash);

    /** Locking read: returns the latest committed row, not the transaction's snapshot. */
    @Select("SELECT * FROM auth_refresh_token WHERE id = #{id} FOR UPDATE")
    AuthRefreshToken selectByIdForUpdate(@Param("id") long id);

    @Update("UPDATE auth_refresh_token SET status = 'USED', used_at = #{usedAt} WHERE id = #{id} AND status = 'ACTIVE'")
    int markUsed(@Param("id") long id, @Param("usedAt") Instant usedAt);

    @Update("UPDATE auth_refresh_token SET status = 'REVOKED' WHERE session_id = #{sessionId} AND status = 'ACTIVE'")
    int revokeActiveBySession(@Param("sessionId") long sessionId);
}
