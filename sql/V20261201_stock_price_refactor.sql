-- STOCK_PRICE 정리(운영 수동 적용). Flyway V11 과 같은 결과를 만든다. docs/DB_SCHEMA.md 의 "운영 적용 순서" 참고.
--
-- 언제: 과거 시세 수집이 끝나고, 운영 DB 를 mysqldump 로 백업한 뒤, 백엔드 리팩토링 배포(V7~V11) 전에.
--       테이블이 커서 몇 분 걸릴 수 있다. 실행하는 동안 시세 저장이 잠깐 기다릴 수 있으니 사용자가 적은 시간에 한다.
-- 배포 뒤 V11 은 UK_STOCK_PRICE_ITEM_DATE 가 이미 있으므로 아무것도 하지 않는다.

-- 0) 이미 적용됐는지 확인(1 이면 이 스크립트를 다시 실행하지 않는다)
SELECT COUNT(*) AS already_applied FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'STOCK_PRICE' AND INDEX_NAME = 'UK_STOCK_PRICE_ITEM_DATE';

-- 1) 중복 정리: 같은 (종목, 거래일) 중 가장 먼저 넣은 행(PRICE_ID 가 가장 작은 행)만 남긴다
DELETE p1 FROM STOCK_PRICE p1
JOIN STOCK_PRICE p2
  ON p1.ITEM_ID = p2.ITEM_ID AND p1.TRADE_DATE = p2.TRADE_DATE AND p1.PRICE_ID > p2.PRICE_ID;

-- 2) 거래일이 없는 행은 쓸 수 없으므로 지운다
DELETE FROM STOCK_PRICE WHERE TRADE_DATE IS NULL;

-- 3) 키·제약(V11 과 같은 이름). FK 는 잠깐 내렸다 다시 건다. 기존 FK 가 있던 데이터라 검사를 꺼도 정합성은 같다.
ALTER TABLE STOCK_PRICE DROP FOREIGN KEY STOCK_PRICE_ibfk_1;
-- FK 용 자동 인덱스 ITEM_ID 는 운영에 없다(2026-12-01 진단). 있을 때만 지운다.
SET @sql = IF((SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE()
                AND TABLE_NAME = 'STOCK_PRICE' AND INDEX_NAME = 'ITEM_ID') > 0,
              'ALTER TABLE STOCK_PRICE DROP INDEX ITEM_ID', 'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE STOCK_PRICE
    DROP INDEX idx_stock_price_item_trade,
    RENAME INDEX idx_stock_price_trade_item TO IDX_STOCK_PRICE_TRADE_ITEM,
    MODIFY COLUMN TRADE_DATE DATE NOT NULL,
    ADD UNIQUE KEY UK_STOCK_PRICE_ITEM_DATE (ITEM_ID, TRADE_DATE);
SET SESSION foreign_key_checks = 0;
ALTER TABLE STOCK_PRICE
    ADD CONSTRAINT FK_STOCK_PRICE_ITEM FOREIGN KEY (ITEM_ID) REFERENCES STOCK_ITEM (ITEM_ID);
SET SESSION foreign_key_checks = 1;

-- 4) 확인: 중복 0, UK 1
SELECT COUNT(*) AS duplicates FROM (
  SELECT ITEM_ID, TRADE_DATE FROM STOCK_PRICE GROUP BY ITEM_ID, TRADE_DATE HAVING COUNT(*) > 1
) d;
SELECT INDEX_NAME, NON_UNIQUE, GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) cols
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'STOCK_PRICE'
 GROUP BY INDEX_NAME, NON_UNIQUE;
