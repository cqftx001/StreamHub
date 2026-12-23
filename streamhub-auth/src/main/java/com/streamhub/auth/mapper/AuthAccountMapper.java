package com.streamhub.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamhub.auth.entity.AuthAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AuthAccountMapper extends BaseMapper<AuthAccount> {

    @Select("SELECT * FROM auth_account WHERE email = #{email}")
    AuthAccount selectByEmail(@Param("email") String email);
}
