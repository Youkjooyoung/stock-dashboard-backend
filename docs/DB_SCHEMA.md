# DB 스키마 (개미레이더)

MySQL 8.0(utf8mb4). 스키마는 Flyway(`src/main/resources/db/migration`)로만 바꾼다. 이 문서는 V16(2026-12-08) 기준이다.

## 규칙

| 항목 | 규칙 |
| --- | --- |
| 이름 | 테이블·컬럼은 대문자 스네이크(`USER_WATCHLIST`, `CREATED_AT`) |
| 키 이름 | `FK_<테이블>_<참조>`, `UK_<테이블>_<컬럼>`, `IDX_<테이블>_<컬럼>`, `CK_<테이블>_<컬럼>` |
| ID | `BIGINT AUTO_INCREMENT` |
| 시각 | `DATETIME`. 모두 DB `NOW()` 기준. `CREATED_AT` 은 `NOT NULL DEFAULT CURRENT_TIMESTAMP` |
| Y/N·상태값 | `CHAR(1)`/`VARCHAR` + `NOT NULL DEFAULT` + `CHECK (... IN (...))` |
| 종목 참조 | 티커·종목명을 복사하지 않고 `ITEM_ID` 로만 가리킨다(조회할 때 `STOCK_ITEM` 조인) |
| 회원 참조 | 이메일·닉네임을 복사하지 않고 `USER_ID` 로만 가리킨다 |
| 비밀값 | 메일 링크 토큰은 SHA-256 해시(`USER_TOKEN.TOKEN_HASH`)만 저장. 비밀번호는 BCrypt |

### FK 삭제 규칙

| 규칙 | 대상 | 이유 |
| --- | --- | --- |
| `ON DELETE CASCADE` | USER_WATCHLIST, PORTFOLIO, PRICE_ALERT, REFRESH_TOKEN, USER_SOCIAL, INQUIRY, USER_TOKEN → USERS / INQUIRY_IMAGE → INQUIRY / NOTICE_IMAGE → NOTICE | 회원 소유 데이터. 회원 파기 때 함께 지운다. 첨부 이미지 파일(S3)은 행보다 먼저 키를 읽어 앱이 지운다(AccountPurgeService) |
| `ON DELETE SET NULL` | CHAT_MESSAGE, CERTIFICATION_USE, NOTICE(CREATED_BY) → USERS | 회원이 사라져도 남겨야 하는 기록. 채팅은 "탈퇴한 회원"으로, 본인인증 기록은 IMP_UID 재사용 차단용으로 남는다 |
| `RESTRICT`(기본) | STOCK_PRICE, USER_WATCHLIST, PORTFOLIO, PRICE_ALERT, CHAT_MESSAGE → STOCK_ITEM | 종목은 지우지 않는다 |

회원 파기(`AccountPurgeService`)는 `USERS` 행 하나만 지운다. 나머지는 위 FK 가 정리한다.

## ERD

```mermaid
erDiagram
    USERS ||--o{ USER_WATCHLIST : "CASCADE"
    USERS ||--o{ PORTFOLIO : "CASCADE"
    USERS ||--o{ PRICE_ALERT : "CASCADE"
    USERS ||--o{ REFRESH_TOKEN : "CASCADE"
    USERS ||--o{ USER_SOCIAL : "CASCADE"
    USERS ||--o{ INQUIRY : "CASCADE"
    INQUIRY ||--o{ INQUIRY_IMAGE : "CASCADE"
    NOTICE ||--o{ NOTICE_IMAGE : "CASCADE"
    USERS ||--o{ USER_TOKEN : "CASCADE"
    USERS |o--o{ CHAT_MESSAGE : "SET NULL"
    USERS |o--o{ CERTIFICATION_USE : "SET NULL"
    USERS |o--o{ NOTICE : "SET NULL (작성자)"
    STOCK_ITEM ||--o{ STOCK_PRICE : ""
    STOCK_ITEM ||--o{ USER_WATCHLIST : ""
    STOCK_ITEM ||--o{ PORTFOLIO : ""
    STOCK_ITEM ||--o{ PRICE_ALERT : ""
    STOCK_ITEM ||--o{ CHAT_MESSAGE : ""

    USERS {
        BIGINT USER_ID PK
        VARCHAR EMAIL UK
        VARCHAR PASSWORD
        VARCHAR NAME
        VARCHAR NICKNAME UK
        VARCHAR PHONE
        VARCHAR ADDRESS "V15부터 비움(수집 안 함)"
        VARCHAR ADDRESS_DETAIL "V15부터 비움(수집 안 함)"
        CHAR EMAIL_VERIFIED "Y/N"
        INT LOGIN_FAIL_CNT
        CHAR ACCOUNT_LOCKED "Y/N"
        DATETIME LOCKED_UNTIL
        VARCHAR PROFILE_IMAGE_URL
        VARCHAR ROLE "USER/ADMIN"
        CHAR FORCE_PW_CHANGE "Y/N"
        VARCHAR INVEST_STYLE "SHORT/LONG/STABLE/NULL"
        DATETIME DELETED_AT "소프트 삭제"
        VARCHAR DELETE_REASON
        DATETIME CREATED_AT
    }
    USER_TOKEN {
        BIGINT TOKEN_ID PK
        BIGINT USER_ID FK
        VARCHAR TOKEN_TYPE "EMAIL_VERIFY/PASSWORD_RESET"
        CHAR TOKEN_HASH UK "SHA-256"
        DATETIME EXPIRES_AT
        DATETIME CREATED_AT
    }
    REFRESH_TOKEN {
        BIGINT TOKEN_ID PK
        BIGINT USER_ID FK
        VARCHAR TOKEN
        DATETIME EXPIRED_AT
        VARCHAR PREV_TOKEN "교체 직후 30초 유예"
        DATETIME PREV_VALID_UNTIL
        DATETIME CREATED_AT
    }
    USER_SOCIAL {
        BIGINT SOCIAL_ID PK
        BIGINT USER_ID FK
        VARCHAR PROVIDER "KAKAO/GOOGLE/NAVER"
        VARCHAR PROVIDER_USER_ID "소셜 회원번호(V12)"
        VARCHAR PROVIDER_EMAIL
        DATETIME CREATED_AT
    }
    STOCK_ITEM {
        BIGINT ITEM_ID PK
        VARCHAR TICKER UK
        VARCHAR ITEM_NM
        VARCHAR MARKET
        DATETIME CREATED_AT
    }
    STOCK_PRICE {
        BIGINT PRICE_ID PK
        BIGINT ITEM_ID FK
        DATE TRADE_DATE "UK(ITEM_ID, TRADE_DATE)"
        BIGINT OPEN_PRICE
        BIGINT CLOSE_PRICE
        BIGINT HIGH_PRICE
        BIGINT LOW_PRICE
        BIGINT VOLUME
    }
    USER_WATCHLIST {
        BIGINT WATCH_ID PK
        BIGINT USER_ID FK
        BIGINT ITEM_ID FK "UK(USER_ID, ITEM_ID)"
        DATETIME ADDED_AT
    }
    PORTFOLIO {
        BIGINT PORTFOLIO_ID PK
        BIGINT USER_ID FK
        BIGINT ITEM_ID FK
        DECIMAL QUANTITY "> 0"
        BIGINT BUY_PRICE "> 0"
        DATE BUY_DATE
        DATETIME CREATED_AT
    }
    PRICE_ALERT {
        BIGINT ALERT_ID PK
        BIGINT USER_ID FK
        BIGINT ITEM_ID FK
        BIGINT TARGET_PRICE "> 0"
        VARCHAR ALERT_TYPE "ABOVE/BELOW"
        CHAR IS_TRIGGERED "Y/N"
        DATETIME TRIGGERED_AT
        DATETIME CREATED_AT
    }
    CHAT_MESSAGE {
        BIGINT MSG_ID PK
        BIGINT ITEM_ID FK
        BIGINT USER_ID FK "NULL = 파기된 회원"
        TEXT CONTENT
        DATETIME CREATED_AT
    }
    CERTIFICATION_USE {
        VARCHAR IMP_UID PK "재사용 차단"
        BIGINT USER_ID FK "NULL = 파기된 회원"
        VARCHAR PURPOSE "SIGNUP/VERIFY/RECOVER"
        DATETIME USED_AT
    }
    NOTICE {
        BIGINT NOTICE_ID PK
        VARCHAR TITLE
        TEXT CONTENT
        CHAR PINNED "Y/N"
        VARCHAR SOURCE "ADMIN/SYSTEM(RPA)"
        BIGINT CREATED_BY FK
        DATETIME CREATED_AT
        DATETIME UPDATED_AT
        DATETIME DELETED_AT
    }
    INQUIRY {
        BIGINT INQUIRY_ID PK
        BIGINT USER_ID FK
        VARCHAR CATEGORY "ACCOUNT/MARKET/AI/PORTFOLIO/BUG/ETC"
        VARCHAR TITLE
        TEXT CONTENT
        VARCHAR STATUS "OPEN/ANSWERED"
        TEXT ANSWER
        DATETIME ANSWERED_AT
        DATETIME CREATED_AT
    }
    INQUIRY_IMAGE {
        BIGINT IMAGE_ID PK
        BIGINT INQUIRY_ID FK
        VARCHAR KIND "QUESTION/ANSWER"
        VARCHAR S3_KEY UK "비공개, 서명 주소로만 보임"
        DATETIME CREATED_AT
    }
    NOTICE_IMAGE {
        BIGINT IMAGE_ID PK
        BIGINT NOTICE_ID FK
        VARCHAR S3_KEY UK
        DATETIME CREATED_AT
    }
```

## 주요 인덱스

| 테이블 | 인덱스 | 쓰는 곳 |
| --- | --- | --- |
| STOCK_PRICE | `UK_STOCK_PRICE_ITEM_DATE (ITEM_ID, TRADE_DATE)` | 종목별 기간 시세, 중복 저장 방지 |
| STOCK_PRICE | `IDX_STOCK_PRICE_TRADE_ITEM (TRADE_DATE, ITEM_ID)` | 최신 거래일 시세, 날짜별 수집 건수 |
| USER_WATCHLIST | `UK_USER_WATCHLIST_USER_ITEM`, `IDX_USER_WATCHLIST_ITEM_USER` | 내 관심종목 / 종목을 관심 등록한 회원(급등락 알림) |
| PRICE_ALERT | `IDX_PRICE_ALERT_USER_CREATED`, `IDX_PRICE_ALERT_TRIGGERED` | 내 알림 / 1분마다 도는 미발동 알림 검사 |
| REFRESH_TOKEN | `IDX_REFRESH_TOKEN_TOKEN`, `IDX_REFRESH_TOKEN_PREV_TOKEN` | 토큰 재발급 / 교체 직후 예전 토큰 확인 |
| CHAT_MESSAGE | `IDX_CHAT_MESSAGE_ITEM_CREATED` | 종목 채팅방 최근 메시지 |
| NOTICE | `IDX_NOTICE_DELETED_PINNED_CREATED` | 공지 목록(고정 글 먼저) |
| INQUIRY | `IDX_INQUIRY_USER_CREATED`, `IDX_INQUIRY_STATUS_CREATED` | 내 문의 / 관리자 상태 필터 |
| USER_SOCIAL | `UK_USER_SOCIAL_PROVIDER_USER`, `IDX_USER_SOCIAL_PROVIDER_EMAIL` | 소셜 회원번호로 연동 찾기 / V12 이전 행·연동 소유자 확인 |

## 변경 이력

| 버전 | 날짜 | 내용 |
| --- | --- | --- |
| V1 | 2026-10-15 | 운영 DB 구조를 기준선으로 삼음 |
| V2~V6 | 2026-10~11 | 조회 인덱스, 대문자 PORTFOLIO 정리, 관심종목 유니크 키, 리프레시 토큰 유예, 공지·문의·투자 성향 |
| V7 | 2026-12-01 | 사전 점검(문제 행이 있으면 아무것도 바꾸지 않고 멈춤), 이름 통일(portfolio→PORTFOLIO 등), 매수일 DATE, ID BIGINT |
| V8 | 2026-12-01 | 정규화: 포트폴리오·가격알림·채팅의 티커/종목명 → ITEM_ID, 채팅·본인인증 기록·공지의 이메일 → USER_ID, 채팅 시각 UTC → DB 시간대 |
| V9 | 2026-12-01 | FK 삭제 규칙 통일, NOT NULL·CHECK, 중복 인덱스 제거, 키 이름 통일 |
| V10 | 2026-12-01 | 메일 링크 토큰을 USERS 에서 USER_TOKEN(해시)으로 분리 |
| V11 | 2026-12-01 | STOCK_PRICE 유니크 키(운영은 `sql/V20261201_stock_price_refactor.sql` 로 먼저 수동 적용, V11 은 키가 이미 있으면 남은 옛 인덱스만 정리하고 넘어간다) |
| V12 | 2026-12-06 | USER_SOCIAL 에 소셜 회원번호(PROVIDER_USER_ID)와 유니크 키 추가. 대체 주소 행은 주소에서 채우고, 나머지는 다음 로그인 때 채운다 |
| V13 | 2026-12-06 | 문의 카테고리(INQUIRY.CATEGORY, 기존 문의는 ETC), 문의·답변·공지 첨부 이미지(INQUIRY_IMAGE, NOTICE_IMAGE) |
| V14 | 2026-12-06 | USER_SOCIAL 이메일 유니크 키를 일반 인덱스로(연동은 V12 회원번호로 구분, 이메일은 바뀌거나 다시 쓰일 수 있음) |
| V15 | 2026-12-06 | 회원 주소(ADDRESS, ADDRESS_DETAIL) 값을 비움. 가입 때 더 이상 받지 않는다. 열은 남김 |
| V16 | 2026-12-08 | USER_SOCIAL 제공자 CHECK(`CK_USER_SOCIAL_PROVIDER`)에 NAVER 추가(지우고 같은 이름으로 다시 만듦) |

### 운영 적용 순서(V7~V11)

1. `sql/V20261201_db_refactor_diagnose.sql` 로 점검한다(SELECT 만). 짝 없는 행이 있으면 먼저 처리한다.
2. 과거 시세 수집이 돌고 있지 않을 때 `mysqldump` 로 백업한다.
3. `sql/V20261201_stock_price_refactor.sql` 을 실행한다(중복 정리 + 유니크 키, 몇 분 걸릴 수 있음).
4. 백엔드를 배포한다. Flyway 가 V7~V11 을 적용한다.
5. 문제가 생기면 2의 백업으로 복원하고 이전 버전을 다시 배포한다(Flyway 는 되돌리기가 없다).

## 백업·복구 (2026-12-06)

운영 MySQL 은 EC2 안에 있다. 백업은 두 겹이다.

| 무엇 | 어디에 | 보관 | 막는 사고 |
| --- | --- | --- | --- |
| `mysqldump` (매일 04:00 KST, 수집 시간과 겹치지 않음) | EC2 `/var/backups/stock-dashboard` (root 전용) | 7일 | 잘못된 삭제·마이그레이션 |
| EBS 스냅샷 (Data Lifecycle Manager, 매일 05:00 KST) | AWS 스냅샷(서버 밖) | 7일 | 서버·디스크 유실 |

- 설치: 서버에서 `sudo bash ops/install-db-backup.sh`. systemd 타이머 `stock-db-backup.timer` 를 켜고 첫 백업을 바로 만든다.
- 상태: `systemctl list-timers stock-db-backup.timer`, 결과: `journalctl -u stock-db-backup -n 5`.
- 복구 연습: `sudo stock-db-restore-drill`. 최신 백업을 임시 DB 에 복원해 테이블별 행 수를 운영과 나란히 보여 주고 임시 DB 를 지운다. 분기마다 한 번 돌린다.
- 실제 복구: 서비스를 멈추고 `gunzip -c <백업> | sudo mysql <DB>` (덤프가 테이블을 지우고 다시 만든다) 후 다시 시작한다. 서버가 사라졌으면 스냅샷으로 볼륨을 만들어 새 EC2 에 붙인다.
- 백업 파일에는 개인정보가 들어 있다. 서버 밖으로 복사하지 않는다.
