> **2026-12-01:** 이 작업은 DB 리팩토링에 포함됐다. 운영은 `sql/V20261201_stock_price_refactor.sql`(중복 정리 + 유니크 키 + 이름 통일)을 배포 전에 실행하고, Flyway `V11__stock_price_unique.sql`은 키가 없을 때만(빈 DB) 같은 결과를 만든다. 아래는 예전 안내다. 순서는 `docs/DB_SCHEMA.md` 참고.

# STOCK_PRICE 중복 방지 유니크 키 (수동 적용)

코드(`StockService.savePrice`)가 시세 저장을 한 줄로 세워 새 중복은 생기지 않는다.
이미 들어간 중복을 지우고 DB 제약까지 걸려면, **사용자가 적은 시간에** 아래 SQL을 직접 실행한다.
테이블이 커서 Flyway(배포 때 자동 실행)에 넣지 않았다. 배포 헬스 체크(약 60초) 안에 끝나지 않을 수 있기 때문이다.

```sql
-- 1) 중복 개수 확인
SELECT COUNT(*) FROM (
  SELECT ITEM_ID, TRADE_DATE FROM STOCK_PRICE GROUP BY ITEM_ID, TRADE_DATE HAVING COUNT(*) > 1
) d;

-- 2) 중복 정리(가장 먼저 넣은 행 PRICE_ID 가 가장 작은 행만 남김)
DELETE p1 FROM STOCK_PRICE p1
JOIN STOCK_PRICE p2
  ON p1.ITEM_ID = p2.ITEM_ID AND p1.TRADE_DATE = p2.TRADE_DATE AND p1.PRICE_ID > p2.PRICE_ID;

-- 3) 유니크 키
ALTER TABLE STOCK_PRICE ADD UNIQUE KEY uk_stock_price_item_date (ITEM_ID, TRADE_DATE);
```

3)까지 적용한 뒤에는 같은 마이그레이션을 Flyway 버전 파일로 추가해 개발·테스트 DB와 맞춘다.
