-- V5: 리프레시 토큰 교체(rotation) 직후 잠깐 동안 예전 토큰을 받아 주기 위한 칸.
--
-- 같은 사용자의 여러 탭이 거의 동시에 토큰을 갱신하면, 먼저 갱신한 탭이 토큰을 바꿔
-- 늦게 보낸 탭의 (예전) 토큰은 DB 에 없어 로그아웃됐다. 바꾼 직후 30초 동안은 예전 토큰(PREV_TOKEN)을
-- 받아 현재 토큰을 돌려준다. 30초가 지난 뒤 예전 토큰이 오면 도난으로 보고 그 사용자의 토큰을 모두 지운다.

ALTER TABLE REFRESH_TOKEN
    ADD COLUMN PREV_TOKEN       VARCHAR(512) DEFAULT NULL,
    ADD COLUMN PREV_VALID_UNTIL DATETIME     DEFAULT NULL;
