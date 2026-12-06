package com.stock.dashboard.dao;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.AdminUserDto;

@Mapper
public interface AdminDao {
    List<Map<String, Object>> selectAllAlerts();
    List<Map<String, Object>> selectAllChats();
    List<Map<String, Object>> selectAllStocks();
    List<AdminUserDto> selectAllUsers();
    /** todayStart: 오늘(한국 날짜) 0시. DB 시간대와 상관없이 맞게 비교하려고 Java 에서 넘긴다. */
    Map<String, Object> selectStats(@Param("todayStart") java.util.Date todayStart);
    List<Map<String, Object>> selectTopWatchlist();
    int unlockAccount(int userId);
    int updateUserRole(@Param("userId") int userId, @Param("role") String role);

    int countActiveAdmins();
}
