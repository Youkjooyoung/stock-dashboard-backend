package com.stock.dashboard.dto;

import java.util.Date;

import lombok.Data;

@Data
public class UserSocialDto {
    private int    userId;
    private String provider;
    private String providerUserId; // 소셜 서비스의 회원번호(카카오·구글 id). V12 이전 행은 다음 로그인 때 채운다
    private String providerEmail;
    private Date   createdAt;
}
