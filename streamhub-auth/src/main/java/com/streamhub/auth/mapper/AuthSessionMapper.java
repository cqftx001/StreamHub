package com.streamhub.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamhub.auth.entity.AuthSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AuthSessionMapper extends BaseMapper<AuthSession> {

    /**
     * Locks the session row. Every change to a session's refresh-token chain happens under this lock,
     * and the lock is always taken before any refresh-token row lock, so the order is fixed.
     */
    @Select("SELECT * FROM auth_session WHERE id = #{id} FOR UPDATE")
    AuthSession selectByIdForUpdate(@Param("id") long id);
}
