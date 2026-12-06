package com.stock.dashboard.dto;

/** 첨부 이미지 응답. url 은 1시간 동안만 쓸 수 있는 S3 서명 주소다. 수정할 때 남길 이미지는 imageId 로 고른다. */
public record ImageDto(long imageId, String url) {}
