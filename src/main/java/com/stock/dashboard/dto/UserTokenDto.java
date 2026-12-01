package com.stock.dashboard.dto;

import java.util.Date;

import lombok.Data;

/** USER_TOKEN 조회 결과(메일 링크 토큰의 주인과 만료 시각). 토큰 원문·해시는 담지 않는다. */
@Data
public class UserTokenDto {
	private int userId;
	private Date expiresAt;
}
