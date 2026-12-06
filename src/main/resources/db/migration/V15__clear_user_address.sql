-- V15: 회원 주소(ADDRESS, ADDRESS_DETAIL)를 비운다.
-- 2026-12-06 부터 가입 때 주소를 받지 않는다. 쓰는 곳이 없는 개인정보라 이미 받은 값도 남기지 않는다(개인정보 보호법 최소 수집).
-- 열은 남겨 둔다. 지우려면 새 버전으로 DROP COLUMN 한다.
UPDATE USERS
   SET ADDRESS = NULL, ADDRESS_DETAIL = NULL
 WHERE ADDRESS IS NOT NULL OR ADDRESS_DETAIL IS NOT NULL;
