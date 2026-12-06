package com.stock.dashboard.dao;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.InquiryDto;

@Mapper
public interface InquiryDao {
	int insertInquiry(InquiryDto dto);

	List<InquiryDto> selectByUserId(int userId);

	/** status·category 가 null 이면 거르지 않는다 */
	List<InquiryDto> selectAll(@Param("status") String status, @Param("category") String category);

	int answer(@Param("inquiryId") long inquiryId, @Param("answer") String answer);

	/** 답변 알림 메일용: 문의 제목과 작성자 이메일(USER_EMAIL) */
	InquiryDto selectWithEmail(long inquiryId);
}
