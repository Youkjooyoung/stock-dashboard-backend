package com.stock.dashboard.dao;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.NoticeDto;

@Mapper
public interface NoticeDao {
	List<NoticeDto> selectRecent(@Param("limit") int limit);

	NoticeDto selectById(long noticeId);

	int insertNotice(NoticeDto dto);

	int updateNotice(NoticeDto dto);

	int softDelete(long noticeId);
}
