package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.dao.CertificationUseDao;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserIdentityResultDto;
import com.stock.dashboard.exception.BusinessException;

@ExtendWith(MockitoExtension.class)
@DisplayName("IdentityService 단위 테스트")
class IdentityServiceTest {

    @Mock private CertificationUseDao certificationUseDao;
    @Mock private org.springframework.transaction.PlatformTransactionManager txManager;
    @Mock private EmailService    emailService;
    @Mock private InputValidator  validator;
    @Mock private JwtUtil         jwtUtil;
    @Mock private PortoneService  portoneService;
    @Mock private RefreshTokenDao refreshTokenDao;
    @Mock private StockDao        stockDao;
    @Mock private UserDao         userDao;
    @Mock private UserSocialDao   userSocialDao;
    @Mock private S3Service       s3Service;

    private IdentityService identityService;

    private final BCryptPasswordEncoder realEncoder = new BCryptPasswordEncoder();

    @BeforeEach
    void setUp() {
        // getUser() 는 진짜 UserService 로 확인한다(userDao 목을 그대로 쓴다).
        UserService userService = new UserService(validator, stockDao, userDao, userSocialDao, s3Service, mock(KakaoUnlinkClient.class));
        identityService = new IdentityService(certificationUseDao, emailService, validator, jwtUtil,
                portoneService, refreshTokenDao, userDao, userService, txManager);
    }

    private UserDto activeUser(String email, String rawPassword) {
        UserDto u = new UserDto();
        u.setUserId(1);
        u.setEmail(email);
        u.setPassword(realEncoder.encode(rawPassword));
        u.setEmailVerified("Y");
        u.setAccountLocked("N");
        u.setRole("USER");
        u.setNickname("닉네임");
        u.setName("홍길동");
        u.setPhone("01012345678");
        u.setForcePwChange("N");
        return u;
    }
    @Nested
    @DisplayName("deleteAccount()")
    class DeleteAccountTest {

        @Test
        @DisplayName("verifyToken 누락 시 본인인증 예외")
        void deleteAccount_noVerifyToken() {
            assertThatThrownBy(() -> identityService.deleteAccount("me@test.com", "", "탈퇴"))
                    .hasMessageContaining("본인인증이 필요합니다");
        }

        @Test
        @DisplayName("탈퇴 사유가 500자(컬럼 길이)를 넘으면 DB 오류(500) 대신 안내하고 탈퇴하지 않는다")
        void deleteAccount_reasonTooLong() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("me@test.com");
            assertThatThrownBy(() -> identityService.deleteAccount("me@test.com", "vt", "가".repeat(501)))
                    .hasMessageContaining("500자");
            verify(userDao, never()).softDeleteUser(anyInt(), any());
        }

        @Test
        @DisplayName("만료된 verifyToken 이면 재인증 예외")
        void deleteAccount_expiredVerifyToken() {
            when(jwtUtil.getEmailFromVerifyToken("expired")).thenReturn(null);
            assertThatThrownBy(() -> identityService.deleteAccount("me@test.com", "expired", "탈퇴"))
                    .hasMessageContaining("본인인증이 만료");
        }

        @Test
        @DisplayName("verifyToken의 이메일과 요청 이메일이 불일치하면 예외")
        void deleteAccount_emailMismatch() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("other@test.com");
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            assertThatThrownBy(() -> identityService.deleteAccount("me@test.com", "vt", "탈퇴"))
                    .hasMessageContaining("본인인증 정보가 일치하지 않");
        }

        @Test
        @DisplayName("정상 탈퇴 시 refreshToken 삭제 + softDelete 호출")
        void deleteAccount_success() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("me@test.com");
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            identityService.deleteAccount("me@test.com", "vt", "단순 변심");

            verify(refreshTokenDao).deleteByUserId(1);
            verify(userDao).softDeleteUser(1, "단순 변심");
        }

        @Test
        @DisplayName("deleteReason이 null이면 빈 문자열로 저장")
        void deleteAccount_nullReasonBecomesEmpty() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("me@test.com");
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            identityService.deleteAccount("me@test.com", "vt", null);

            verify(userDao).softDeleteUser(1, "");
        }

        @Test
        @DisplayName("[보안] 관리자 계정은 탈퇴할 수 없다(403)")
        void deleteAccount_rejectsAdmin() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("admin@test.com");
            UserDto admin = activeUser("admin@test.com", "P@ssw0rd!");
            admin.setRole("ADMIN");
            when(userDao.findByEmail("admin@test.com")).thenReturn(admin);

            assertThatThrownBy(() -> identityService.deleteAccount("admin@test.com", "vt", "탈퇴"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("관리자 계정은 탈퇴할 수 없습니다")
                    .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
            verify(refreshTokenDao, never()).deleteByUserId(anyInt());
            verify(userDao, never()).softDeleteUser(anyInt(), anyString());
        }
    }

    @Nested
    @DisplayName("changePassword()")
    class ChangePasswordTest {

        @Test
        @DisplayName("정상 변경 시 updatePassword 호출, forcePwChange=Y 였다면 N 으로 전환")
        void changePassword_success_clearsForcePwChange() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("me@test.com");
            UserDto user = activeUser("me@test.com", "Old@1234");
            user.setForcePwChange("Y");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            identityService.changePassword("me@test.com", "vt", "NewPass@1");

            verify(validator).validatePassword("NewPass@1");
            verify(userDao).updatePassword(user);
            verify(userDao).updateForcePwChange(1, "N");
        }

        @Test
        @DisplayName("일반 비밀번호 변경(forcePwChange=N) 은 updateForcePwChange를 호출하지 않는다")
        void changePassword_success_normalPath() {
            when(jwtUtil.getEmailFromVerifyToken("vt")).thenReturn("me@test.com");
            UserDto user = activeUser("me@test.com", "Old@1234");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            identityService.changePassword("me@test.com", "vt", "NewPass@1");

            verify(userDao).updatePassword(user);
            verify(userDao, never()).updateForcePwChange(anyInt(), anyString());
            // [보안] 비밀번호를 바꾸면 기존 리프레시 토큰을 모두 끊는다
            verify(refreshTokenDao).deleteByUserId(1);
        }

        @Test
        @DisplayName("verifyToken 누락 시 예외")
        void changePassword_noVerifyToken() {
            assertThatThrownBy(() -> identityService.changePassword("me@test.com", null, "NewPass@1"))
                    .hasMessageContaining("본인인증이 필요합니다");
        }
    }

    @Nested
    @DisplayName("recoverAccount()")
    class RecoverAccountTest {

        private Map<String, String> cert(String name, String phone) {
            return Map.of("name", name, "phone", phone, "birth", "1990-01-01");
        }

        private UserDto deletedUser(long deletedAgoMs) {
            UserDto deleted = activeUser("me@test.com", "P@ssw0rd!");
            deleted.setDeletedAt(new Date(System.currentTimeMillis() - deletedAgoMs));
            return deleted;
        }

        @Test
        @DisplayName("복구 가능 계정 없음 → 예외")
        void recover_noDeletedAccount() {
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(null);

            assertThatThrownBy(() -> identityService.recoverAccount("me@test.com", "imp_1"))
                    .hasMessageContaining("복구 가능한 계정");
        }

        @Test
        @DisplayName("2주 경과한 계정은 복구 불가")
        void recover_expired() {
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deletedUser(15L * 24 * 60 * 60 * 1000));

            assertThatThrownBy(() -> identityService.recoverAccount("me@test.com", "imp_1"))
                    .hasMessageContaining("복구 기간");
        }

        @Test
        @DisplayName("[보안] 본인인증 없이(impUid 없음) 복구할 수 없다")
        void recover_requiresCertification() throws Exception {
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deletedUser(1000L));
            // impUid 형식 검사는 PortoneService 가 한다(PortoneServiceTest).
            when(portoneService.getCertification(null)).thenThrow(new BusinessException("본인인증 정보가 올바르지 않습니다."));

            assertThatThrownBy(() -> identityService.recoverAccount("me@test.com", null))
                    .hasMessageContaining("본인인증 정보가 올바르지 않습니다");
            verify(userDao, never()).restoreUser(anyInt());
        }

        @Test
        @DisplayName("[보안] 본인인증 결과가 탈퇴 계정의 이름·전화번호와 다르면 복구 거부")
        void recover_wrongIdentity() throws Exception {
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deletedUser(1000L));
            when(portoneService.getCertification("imp_1")).thenReturn(cert("김철수", "01012345678"));

            assertThatThrownBy(() -> identityService.recoverAccount("me@test.com", "imp_1"))
                    .hasMessageContaining("탈퇴 계정 정보와 일치");
            verify(userDao, never()).restoreUser(anyInt());
        }

        @Test
        @DisplayName("[보안] 이미 사용한 본인인증으로는 복구할 수 없다")
        void recover_rejectsReusedCertification() throws Exception {
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deletedUser(1000L));
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "01012345678"));
            when(certificationUseDao.insertUse("imp_1", 1, "RECOVER"))
                    .thenThrow(new org.springframework.dao.DuplicateKeyException("dup"));

            assertThatThrownBy(() -> identityService.recoverAccount("me@test.com", "imp_1"))
                    .hasMessageContaining("이미 사용된 본인인증");
            verify(userDao, never()).restoreUser(anyInt());
        }

        @Test
        @DisplayName("정상 복구 시 본인인증 소비 + 임시 비밀번호 저장 + restore + forcePwChange=Y + 이메일 발송")
        void recover_success() throws Exception {
            UserDto deleted = deletedUser(1000L);
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deleted);
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "010-1234-5678"));

            Map<String, String> res = identityService.recoverAccount("me@test.com", "imp_1");

            assertThat(res.get("message")).contains("복구");
            verify(certificationUseDao).insertUse("imp_1", 1, "RECOVER");
            verify(userDao).updatePassword(deleted);
            verify(userDao).restoreUser(1);
            verify(userDao).updateForcePwChange(1, "Y");
            verify(emailService, times(1)).sendTempPasswordEmail(eq("me@test.com"), anyString());
        }

        @Test
        @DisplayName("소셜 대체 이메일 계정은 임시 비밀번호·메일 없이 복구한다")
        void recover_socialPlaceholderEmail() throws Exception {
            UserDto deleted = deletedUser(1000L);
            deleted.setEmail("kakao_123@kakao.com");
            when(userDao.findByEmailIncludeDeleted("kakao_123@kakao.com")).thenReturn(deleted);
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "010-1234-5678"));

            Map<String, String> res = identityService.recoverAccount("kakao_123@kakao.com", "imp_1");

            assertThat(res.get("message")).contains("카카오·구글 로그인");
            verify(certificationUseDao).insertUse("imp_1", 1, "RECOVER");
            verify(userDao).restoreUser(1);
            verify(userDao, never()).updatePassword(any());
            verify(emailService, never()).sendTempPasswordEmail(anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("verifyCertification()")
    class VerifyCertificationTest {

        private Map<String, String> certResult() {
            return Map.of(
                "name",  "홍길동",
                "phone", "010-1234-5678",
                "birth", "1990-01-01"
            );
        }

        private UserIdentityResultDto identity(String email, String provider) {
            UserIdentityResultDto dto = new UserIdentityResultDto();
            dto.setUserId(7L);
            dto.setEmail(email);
            dto.setProvider(provider);
            return dto;
        }

        @Test
        @DisplayName("[보안] 같은 impUid 로는 실명·전화번호를 한 번만 돌려준다(409)")
        void verify_sameImpUidTwice_rejects() throws Exception {
            when(portoneService.getCertification("imp_9")).thenReturn(certResult());

            assertThat(identityService.verifyCertification("imp_9").get("name")).isEqualTo("홍길동");
            assertThatThrownBy(() -> identityService.verifyCertification("imp_9"))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT);
        }

        @Test
        @DisplayName("[보안] 가입·복구에 이미 쓴 impUid 는 조회할 수 없다(409)")
        void verify_consumedImpUid_rejects() throws Exception {
            when(portoneService.getCertification("imp_8")).thenReturn(certResult());
            when(certificationUseDao.countByImpUid("imp_8")).thenReturn(1);

            assertThatThrownBy(() -> identityService.verifyCertification("imp_8"))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT);
        }

        @Test
        @DisplayName("이메일 가입 활성 회원 → existingMember=true, provider=EMAIL, maskedEmail 마스킹")
        void verify_existingEmailMember() throws Exception {
            when(portoneService.getCertification("imp_1")).thenReturn(certResult());
            when(userDao.findActiveMemberByIdentity("홍길동", "01012345678"))
                    .thenReturn(identity("hong.gildong@naver.com", null));

            Map<String, Object> res = identityService.verifyCertification("imp_1");

            assertThat(res.get("existingMember")).isEqualTo(true);
            assertThat(res.get("existingProvider")).isEqualTo("EMAIL");
            assertThat(res.get("existingMaskedEmail")).isEqualTo("ho***@naver.com");
        }

        @Test
        @DisplayName("카카오 자동생성 이메일 회원 → provider=KAKAO, maskedEmail=null")
        void verify_existingKakaoMember() throws Exception {
            when(portoneService.getCertification("imp_2")).thenReturn(certResult());
            when(userDao.findActiveMemberByIdentity("홍길동", "01012345678"))
                    .thenReturn(identity("kakao_98765@kakao.com", "KAKAO"));

            Map<String, Object> res = identityService.verifyCertification("imp_2");

            assertThat(res.get("existingMember")).isEqualTo(true);
            assertThat(res.get("existingProvider")).isEqualTo("KAKAO");
            assertThat(res.get("existingMaskedEmail")).isNull();
        }

        @Test
        @DisplayName("카카오 후 이메일 추가 연동: 가장 최근 매핑(KAKAO) + 일반 이메일이면 마스킹")
        void verify_kakaoThenEmailLink() throws Exception {
            when(portoneService.getCertification("imp_3")).thenReturn(certResult());
            when(userDao.findActiveMemberByIdentity("홍길동", "01012345678"))
                    .thenReturn(identity("hong@naver.com", "KAKAO"));

            Map<String, Object> res = identityService.verifyCertification("imp_3");

            assertThat(res.get("existingProvider")).isEqualTo("KAKAO");
            assertThat(res.get("existingMaskedEmail")).isEqualTo("ho***@naver.com");
        }

        @Test
        @DisplayName("신규 미가입 → existingMember=false, 나머지 null")
        void verify_newUser() throws Exception {
            when(portoneService.getCertification("imp_4")).thenReturn(certResult());
            when(userDao.findActiveMemberByIdentity(anyString(), anyString())).thenReturn(null);

            Map<String, Object> res = identityService.verifyCertification("imp_4");

            assertThat(res.get("existingMember")).isEqualTo(false);
            assertThat(res.get("existingProvider")).isNull();
            assertThat(res.get("existingMaskedEmail")).isNull();
        }

        @Test
        @DisplayName("phone 하이픈 제거 후 정규화된 값으로 DAO 호출")
        void verify_phoneNormalization() throws Exception {
            when(portoneService.getCertification("imp_5")).thenReturn(certResult());
            when(userDao.findActiveMemberByIdentity(anyString(), anyString())).thenReturn(null);

            identityService.verifyCertification("imp_5");

            verify(userDao).findActiveMemberByIdentity("홍길동", "01012345678");
        }

        @Test
        @DisplayName("[보안] 가입 화면에 필요한 이름·전화번호만 돌려주고 생년월일은 보내지 않는다")
        void verify_returnsOnlyNeededFields() throws Exception {
            when(portoneService.getCertification("imp_6")).thenReturn(certResult());
            when(userDao.findActiveMemberByIdentity(anyString(), anyString())).thenReturn(null);

            Map<String, Object> res = identityService.verifyCertification("imp_6");

            assertThat(res.get("name")).isEqualTo("홍길동");
            assertThat(res.get("phone")).isEqualTo("010-1234-5678");
            assertThat(res).doesNotContainKey("birth");
        }

        @Test
        @DisplayName("[법] 만 14세 미만 인증 결과면 기존 회원 조회 전에 403 으로 막는다")
        void verify_under14_rejectsBeforeLookup() throws Exception {
            String turned13Today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).minusYears(13).toString();
            when(portoneService.getCertification("imp_7")).thenReturn(
                    Map.of("name", "홍길동", "phone", "010-1234-5678", "birth", turned13Today));

            assertThatThrownBy(() -> identityService.verifyCertification("imp_7"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("만 14세 미만은 가입할 수 없습니다.")
                    .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
            verify(userDao, never()).findActiveMemberByIdentity(anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("[법] 가입 나이(만 14세 이상)")
    class SignupAgeTest {
        private final java.time.LocalDate today = java.time.LocalDate.of(2026, 12, 6);

        @Test
        @DisplayName("오늘 만 14세가 되면 통과, 생일이 하루 남았으면(만 13세) 거부")
        void boundary() {
            assertThatCode(() -> IdentityService.requireSignupAge("2012-12-06", today)).doesNotThrowAnyException();
            assertThatThrownBy(() -> IdentityService.requireSignupAge("2012-12-07", today))
                    .hasMessage("만 14세 미만은 가입할 수 없습니다.");
        }

        @Test
        @DisplayName("2월 29일생은 평년에는 3월 1일에 한 살 더한다")
        void leapDay() {
            assertThat(IdentityService.age(java.time.LocalDate.of(2012, 2, 29), java.time.LocalDate.of(2026, 2, 28))).isEqualTo(13);
            assertThat(IdentityService.age(java.time.LocalDate.of(2012, 2, 29), java.time.LocalDate.of(2026, 3, 1))).isEqualTo(14);
            assertThatThrownBy(() -> IdentityService.requireSignupAge("2012-02-29", java.time.LocalDate.of(2026, 2, 28)))
                    .hasMessageContaining("만 14세 미만");
        }

        @Test
        @DisplayName("생년월일이 없거나 형식이 틀리면 거부한다(나이를 알 수 없음)")
        void missingOrMalformed() {
            for (String birthday : new String[] { null, "", "19900101", "1990-13-01" }) {
                assertThatThrownBy(() -> IdentityService.requireSignupAge(birthday, today))
                        .isInstanceOf(BusinessException.class)
                        .hasMessageContaining("생년월일을 확인할 수 없습니다");
            }
        }
    }

    @Nested
    @DisplayName("checkDeletedAccount()")
    class CheckDeletedAccountTest {

        @Test
        @DisplayName("2주 이내 탈퇴 계정은 recoverable=true")
        void checkDeleted_recoverable() {
            UserDto deleted = activeUser("me@test.com", "P@ssw0rd!");
            deleted.setDeletedAt(new Date(System.currentTimeMillis() - 1000L));
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deleted);

            Map<String, Object> res = identityService.checkDeletedAccount("me@test.com");

            assertThat(res.get("deleted")).isEqualTo(true);
            assertThat(res.get("recoverable")).isEqualTo(true);
        }

        @Test
        @DisplayName("존재하지 않는 이메일은 deleted=false")
        void checkDeleted_none() {
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(null);

            Map<String, Object> res = identityService.checkDeletedAccount("me@test.com");

            assertThat(res.get("deleted")).isEqualTo(false);
            assertThat(res.get("recoverable")).isEqualTo(false);
        }

        @Test
        @DisplayName("2주 초과 탈퇴는 recoverable=false")
        void checkDeleted_expired() {
            UserDto deleted = activeUser("me@test.com", "P@ssw0rd!");
            deleted.setDeletedAt(new Date(System.currentTimeMillis() - 15L * 24 * 60 * 60 * 1000));
            when(userDao.findByEmailIncludeDeleted("me@test.com")).thenReturn(deleted);

            Map<String, Object> res = identityService.checkDeletedAccount("me@test.com");

            assertThat(res.get("deleted")).isEqualTo(false);
            assertThat(res.get("recoverable")).isEqualTo(false);
        }
    }

    @Nested
    @DisplayName("[보안] 본인인증")
    class VerifyIdentityTest {
        private Map<String, String> cert(String name, String phone) {
            return Map.of("name", name, "phone", phone, "birth", "1990-01-01");
        }

        @Test
        @DisplayName("등록된 이름·전화번호와 본인인증 결과가 다르면 verifyToken 을 발급하지 않는다")
        void verifyIdentity_rejectsDifferentPerson() throws Exception {
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));
            when(portoneService.getCertification("imp_1")).thenReturn(cert("김철수", "01099998888"));

            assertThatThrownBy(() -> identityService.verifyIdentityForAction("me@test.com", "imp_1"))
                    .hasMessageContaining("일치하지 않습니다");
            verify(jwtUtil, never()).generateVerifyToken(anyString());
        }

        @Test
        @DisplayName("본인인증 결과가 회원 정보와 같으면 verifyToken 을 발급한다(하이픈 무시)")
        void verifyIdentity_issuesTokenForSamePerson() throws Exception {
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "010-1234-5678"));
            when(jwtUtil.generateVerifyToken("me@test.com")).thenReturn("vt");

            assertThat(identityService.verifyIdentityForAction("me@test.com", "imp_1")).containsEntry("verifyToken", "vt");
        }

        @Test
        @DisplayName("PortOne 이 '완료되지 않은 인증'으로 판단하면 소셜 가입자도 통과하지 못한다")
        void verifyIdentity_socialUserNeedsCompletedCertification() throws Exception {
            UserDto social = activeUser("kakao_1@kakao.com", "x");
            social.setName(null);
            social.setPhone(null);
            when(userDao.findByEmail("kakao_1@kakao.com")).thenReturn(social);
            when(portoneService.getCertification("imp_bogus"))
                    .thenThrow(new com.stock.dashboard.exception.BusinessException("본인인증이 완료되지 않았습니다."));

            assertThatThrownBy(() -> identityService.verifyIdentityForAction("kakao_1@kakao.com", "imp_bogus"))
                    .hasMessageContaining("본인인증이 완료되지 않았습니다");
            verify(jwtUtil, never()).generateVerifyToken(anyString());
        }

        @Test
        @DisplayName("이미 사용한 본인인증(imp_uid)으로는 verifyToken 을 받을 수 없다")
        void verifyIdentity_rejectsReusedCertification() throws Exception {
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "01012345678"));
            when(certificationUseDao.insertUse("imp_1", 1, "VERIFY"))
                    .thenThrow(new org.springframework.dao.DuplicateKeyException("dup"));

            assertThatThrownBy(() -> identityService.verifyIdentityForAction("me@test.com", "imp_1"))
                    .hasMessageContaining("이미 사용된 본인인증");
            verify(jwtUtil, never()).generateVerifyToken(anyString());
        }

        @Test
        @DisplayName("소셜 가입자는 첫 본인인증 결과가 회원 정보로 등록된다")
        void verifyIdentity_socialUserBindsIdentity() throws Exception {
            UserDto social = activeUser("kakao_1@kakao.com", "x");
            social.setName(null);
            social.setPhone(null);
            when(userDao.findByEmail("kakao_1@kakao.com")).thenReturn(social);
            when(portoneService.getCertification("imp_2")).thenReturn(cert("홍길동", "010-1234-5678"));
            when(jwtUtil.generateVerifyToken("kakao_1@kakao.com")).thenReturn("vt");

            assertThat(identityService.verifyIdentityForAction("kakao_1@kakao.com", "imp_2"))
                    .containsEntry("verifyToken", "vt");
            verify(userDao).updateIdentity(1, "홍길동", "01012345678");
            verify(certificationUseDao).insertUse("imp_2", 1, "VERIFY");
        }

        @Test
        @DisplayName("다른 회원의 본인인증 정보로는 소셜 가입자 정보를 등록할 수 없다")
        void verifyIdentity_socialUserRejectsOthersIdentity() throws Exception {
            UserDto social = activeUser("kakao_1@kakao.com", "x");
            social.setName(null);
            social.setPhone(null);
            when(userDao.findByEmail("kakao_1@kakao.com")).thenReturn(social);
            when(portoneService.getCertification("imp_3")).thenReturn(cert("홍길동", "01012345678"));
            UserIdentityResultDto other = new UserIdentityResultDto();
            other.setUserId(99L);
            other.setEmail("other@test.com");
            when(userDao.findActiveMemberByIdentity("홍길동", "01012345678")).thenReturn(other);

            assertThatThrownBy(() -> identityService.verifyIdentityForAction("kakao_1@kakao.com", "imp_3"))
                    .hasMessageContaining("다른 계정");
            verify(userDao, never()).updateIdentity(anyInt(), anyString(), anyString());
        }
    }
}
