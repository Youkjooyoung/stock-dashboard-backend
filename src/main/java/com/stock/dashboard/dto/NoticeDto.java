package com.stock.dashboard.dto;

import java.util.Date;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.Data;

@Data
public class NoticeDto {
	private long noticeId;
	private String title;
	private String content;
	private String pinned;
	/** ADMIN(관리자) / SYSTEM(자동화) */
	private String source;
	// 작성한 관리자의 USER_ID. 화면에는 보내지 않는다.
	@JsonIgnore
	private Long createdBy;
	private Date createdAt;
	private Date updatedAt;
}
