-- V4: 같은 종목을 관심종목에 두 번 넣지 못하게 (USER_ID, ITEM_ID) 유니크 키를 건다.
--
-- 예전에는 제약이 없어 같은 종목이 중복 등록됐고, 급등락 알림도 중복으로 갔다.
-- 키를 걸기 전에 이미 있는 중복은 가장 먼저 넣은 행(WATCH_ID 가 가장 작은 행)만 남기고 지운다.
-- 코드(UserMapper.insertWatchlist)는 INSERT IGNORE 로 바꿔 중복 요청은 조용히 무시한다.

DELETE w1 FROM USER_WATCHLIST w1
JOIN USER_WATCHLIST w2
  ON w1.USER_ID = w2.USER_ID
 AND w1.ITEM_ID = w2.ITEM_ID
 AND w1.WATCH_ID > w2.WATCH_ID;

ALTER TABLE USER_WATCHLIST ADD UNIQUE KEY uk_watchlist_user_item (USER_ID, ITEM_ID);
