package com.stock.dashboard.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.Data;

@Data
public class ChatMessageDto {
	private Long msgId;
	private String content;
	private String createdAt;
	private String nickname;
	private String ticker;
	// 내 메시지 구분용 공개 ID. 이메일 대신 사용한다.
	private Integer senderId;
	// DB 저장용(STOCK_ITEM.ITEM_ID). 화면은 ticker 를 쓴다.
	@JsonIgnore
	private Integer itemId;
}