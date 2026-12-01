package com.stock.dashboard.dao;

import java.util.Date;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.UserTokenDto;

/** 이메일 인증·비밀번호 재설정 토큰(USER_TOKEN). 해시만 다룬다. 사용자·종류마다 하나만 남는다. */
@Mapper
public interface UserTokenDao {
	/** 같은 사용자·종류의 기존 토큰은 새 토큰으로 바뀐다. */
	int upsert(@Param("userId") int userId, @Param("tokenType") String tokenType,
			@Param("tokenHash") String tokenHash, @Param("expiresAt") Date expiresAt);

	/** 만료 여부와 상관없이 찾는다(만료 안내를 따로 하기 위해). */
	UserTokenDto findByHash(@Param("tokenType") String tokenType, @Param("tokenHash") String tokenHash);

	int delete(@Param("userId") int userId, @Param("tokenType") String tokenType);
}
