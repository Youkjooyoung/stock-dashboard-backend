-- V11: DB 리팩토링 5/5 — STOCK_PRICE (종목, 거래일) 유니크 키·이름 정리.
--
-- 운영 STOCK_PRICE 는 수백만 행이라 배포 헬스 체크(약 60초) 안에 끝나지 않을 수 있다.
-- 그래서 운영은 배포 전에 사람이 sql/V20261201_stock_price_refactor.sql 로 먼저 적용하고(중복 정리 포함),
-- 이 파일은 UK_STOCK_PRICE_ITEM_DATE 가 없을 때만(빈 DB: 로컬·CI) 같은 결과를 만든다. 운영에서는 아무것도 하지 않는다.

SET @need = (
    SELECT COUNT(*) = 0 FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'STOCK_PRICE' AND INDEX_NAME = 'UK_STOCK_PRICE_ITEM_DATE'
);

SET @sql = IF(@need, 'ALTER TABLE STOCK_PRICE DROP FOREIGN KEY STOCK_PRICE_ibfk_1', 'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- FK 용 자동 인덱스 ITEM_ID 는 운영에서는 이미 사라졌다(V9 주석 참고). 있을 때만 지운다.
SET @sql = IF((SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE()
                AND TABLE_NAME = 'STOCK_PRICE' AND INDEX_NAME = 'ITEM_ID') > 0,
              'ALTER TABLE STOCK_PRICE DROP INDEX ITEM_ID', 'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF(@need, 'DELETE FROM STOCK_PRICE WHERE TRADE_DATE IS NULL', 'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql = IF(@need,
    'ALTER TABLE STOCK_PRICE
         DROP INDEX idx_stock_price_item_trade,
         RENAME INDEX idx_stock_price_trade_item TO IDX_STOCK_PRICE_TRADE_ITEM,
         MODIFY COLUMN TRADE_DATE DATE NOT NULL,
         ADD UNIQUE KEY UK_STOCK_PRICE_ITEM_DATE (ITEM_ID, TRADE_DATE),
         ADD CONSTRAINT FK_STOCK_PRICE_ITEM FOREIGN KEY (ITEM_ID) REFERENCES STOCK_ITEM (ITEM_ID)',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
