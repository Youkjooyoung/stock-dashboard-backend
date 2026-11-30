package com.stock.dashboard.dao;

import java.util.Date;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.RefreshTokenDto;

@Mapper
public interface RefreshTokenDao {
	int deleteByUserId(int userId);

	RefreshTokenDto findByToken(String token);

	int insertRefreshToken(RefreshTokenDto dto);

	// 바로 직전에 교체된 토큰(PREV_TOKEN)으로 찾는다.
	RefreshTokenDto findByPrevToken(String token);

	// 현재 토큰을 새 토큰으로 바꾸고, 예전 토큰은 graceSeconds 동안 PREV_TOKEN 으로 남긴다.
	int rotate(@Param("tokenId") int tokenId, @Param("token") String token, @Param("expiredAt") Date expiredAt,
			@Param("graceSeconds") int graceSeconds);
}