-- V14: USER_SOCIAL 의 (PROVIDER, PROVIDER_EMAIL) 유니크 키를 일반 인덱스로 바꾼다.
-- V12 부터 연동은 소셜 회원번호(UK_USER_SOCIAL_PROVIDER_USER)로 구분한다. 이메일은 바뀌거나 다른 소셜 회원에게 다시 쓰일 수 있어,
-- 이메일 유니크 키가 남아 있으면 그런 회원의 연동·가입이 중복 키 오류(500)로 막혔다.
-- 이메일 조회(V12 이전 행 찾기, 연동 소유자 확인)는 계속 쓰므로 인덱스는 남긴다. 이 키에 기대는 FK 는 없다(FK 는 USER_ID).
ALTER TABLE USER_SOCIAL
    DROP INDEX UK_USER_SOCIAL_PROVIDER_EMAIL,
    ADD INDEX IDX_USER_SOCIAL_PROVIDER_EMAIL (PROVIDER, PROVIDER_EMAIL);
