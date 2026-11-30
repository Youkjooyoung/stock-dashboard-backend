package com.stock.dashboard.dto;

import java.util.Date;

import lombok.Data;

@Data
public class InquiryDto {
	private long inquiryId;
	private int userId;
	/** 관리자 목록에서만 채운다. */
	private String userEmail;
	private String title;
	private String content;
	/** OPEN(답변 대기) / ANSWERED(답변 완료) */
	private String status;
	private String answer;
	private Date answeredAt;
	private Date createdAt;
}
