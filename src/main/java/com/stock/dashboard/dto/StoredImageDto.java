package com.stock.dashboard.dto;

import lombok.Data;

/** 첨부 이미지 행(INQUIRY_IMAGE / NOTICE_IMAGE). ownerId 는 문의 ID 또는 공지 ID, kind 는 문의 이미지만(QUESTION/ANSWER). */
@Data
public class StoredImageDto {
	private long imageId;
	private long ownerId;
	private String kind;
	private String s3Key;
}
