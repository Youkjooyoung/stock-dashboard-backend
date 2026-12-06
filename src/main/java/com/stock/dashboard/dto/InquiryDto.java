package com.stock.dashboard.dto;

import java.util.Date;
import java.util.List;

import lombok.Data;

@Data
public class InquiryDto {
	private long inquiryId;
	private int userId;
	/** 관리자 목록에서만 채운다. */
	private String userEmail;
	/** ACCOUNT(계정·로그인) / MARKET(시세·데이터) / AI(AI 분석) / PORTFOLIO(포트폴리오·관심종목) / BUG(오류 신고) / ETC(기타) */
	private String category;
	private String title;
	private String content;
	/** OPEN(답변 대기) / ANSWERED(답변 완료) */
	private String status;
	private String answer;
	private Date answeredAt;
	private Date createdAt;
	/** 문의에 붙인 이미지, 답변에 붙인 이미지(서명 주소). 목록 조회 때만 채운다. */
	private List<ImageDto> images = List.of();
	private List<ImageDto> answerImages = List.of();
}
