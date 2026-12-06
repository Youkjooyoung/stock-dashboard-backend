-- V12: USER_SOCIAL 에 소셜 서비스의 회원번호(카카오·구글 id)를 둔다.
-- 이메일로만 찾으면 카카오 이메일 동의가 바뀌거나 이메일을 바꿨을 때 연동을 못 찾아 빈 새 계정이 만들어졌다.
-- NULL 은 유니크 키에서 서로 겹치지 않으므로, 회원번호를 모르는 예전 행은 비워 두고 다음 로그인 때 채운다.
ALTER TABLE USER_SOCIAL
    ADD COLUMN PROVIDER_USER_ID VARCHAR(64) NULL AFTER PROVIDER,
    ADD UNIQUE KEY UK_USER_SOCIAL_PROVIDER_USER (PROVIDER, PROVIDER_USER_ID);

-- 대체 주소(kakao_<id>@kakao.com, google_<id>@google.com)로 연동된 행은 주소에 회원번호가 들어 있다.
UPDATE USER_SOCIAL
   SET PROVIDER_USER_ID = SUBSTRING_INDEX(SUBSTRING(PROVIDER_EMAIL, 7), '@', 1)
 WHERE PROVIDER = 'KAKAO' AND PROVIDER_EMAIL REGEXP '^kakao_[0-9]+@kakao[.]com$';
UPDATE USER_SOCIAL
   SET PROVIDER_USER_ID = SUBSTRING_INDEX(SUBSTRING(PROVIDER_EMAIL, 8), '@', 1)
 WHERE PROVIDER = 'GOOGLE' AND PROVIDER_EMAIL REGEXP '^google_[0-9]+@google[.]com$';
