package com.stock.dashboard.dao;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.StoredImageDto;

/** 문의·답변·공지 첨부 이미지(S3 키). 파일 자체는 AttachmentService 가 S3 에 올리고 지운다. */
@Mapper
public interface ImageDao {
	int insertInquiryImage(@Param("inquiryId") long inquiryId, @Param("kind") String kind, @Param("s3Key") String s3Key);

	List<StoredImageDto> selectInquiryImages(@Param("inquiryIds") List<Long> inquiryIds);

	int deleteInquiryImages(@Param("imageIds") List<Long> imageIds);

	/** 회원 파기 때 S3 에서 지울 문의·답변 이미지 키 */
	List<String> selectInquiryImageKeysByUser(@Param("userId") int userId);

	int insertNoticeImage(@Param("noticeId") long noticeId, @Param("s3Key") String s3Key);

	List<StoredImageDto> selectNoticeImages(@Param("noticeIds") List<Long> noticeIds);

	int deleteNoticeImages(@Param("imageIds") List<Long> imageIds);
}
