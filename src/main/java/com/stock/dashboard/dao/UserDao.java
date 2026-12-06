package com.stock.dashboard.dao;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserIdentityResultDto;

@Mapper
public interface UserDao {
	int checkEmailExists(String email);

	UserIdentityResultDto findActiveMemberByIdentity(
		@Param("name") String name,
		@Param("phoneNormalized") String phoneNormalized);

	int checkNicknameExists(String nickname);

	void deleteWatchlist(int userId, int itemId);

	UserDto findByEmail(String email);

	/** 생성된 USER_ID 를 dto.userId 에 채운다. */
	int insertUser(UserDto dto);

	void insertWatchlist(int userId, int itemId);

	void resetLoginFail(String email);

	List<String> selectUserEmailsByWatchTicker(String ticker);

	List<Integer> selectWatchlist(int userId);

	void updateEmailVerified(int userId);

	void updateLoginFail(String email);

	void updateNickname(UserDto dto);

	void updatePassword(UserDto dto);

	UserDto findById(long userId);

	String findProfileImageUrl(long userId);

	Integer lockUser(@Param("userId") int userId);

	int updateProfileImageUrl(@Param("userId") long userId, @Param("imageUrl") String imageUrl, @Param("expected") String expected);

	UserDto findByEmailIncludeDeleted(String email);

	UserDto findByIdIncludeDeleted(long userId);

	void softDeleteUser(@Param("userId") int userId, @Param("deleteReason") String deleteReason);

	void restoreUser(int userId);

	void updateIdentity(@Param("userId") int userId, @Param("name") String name, @Param("phone") String phone);

	void updateForcePwChange(@Param("userId") int userId, @Param("forcePwChange") String forcePwChange);

	// ── 탈퇴 후 복구 기간(days, IdentityService.RECOVERY_DAYS)이 지난 회원의 개인정보 파기(AccountPurgeService) ──
	List<UserDto> selectPurgeTargets(@Param("days") int days);

	/** 소유 데이터는 FK CASCADE, 채팅·인증 이력은 SET NULL 로 함께 정리된다. */
	int hardDeleteUser(int userId);
	int deleteUnverifiedSignups(@Param("days") int days);

	String findInvestStyle(String email);

	int updateInvestStyle(@Param("email") String email, @Param("investStyle") String investStyle);
}
