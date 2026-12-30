-- 여러 품목을 판매한 매장 전용 장부. 기존 단일 커피 체험, 월별 배치 결과는 건드리지 않는다.
CREATE SCHEMA IF NOT EXISTS street;
CREATE TABLE IF NOT EXISTS street.sale(
    shop int NOT NULL CHECK(shop IN (0,1)), id text CHECK(id ~ '^[a-f0-9]{32}$'),
    number int NOT NULL, channel text NOT NULL, day date NOT NULL,
    delivered_ms bigint NOT NULL, gross int NOT NULL CHECK(gross>0),
    fee int GENERATED ALWAYS AS (gross*3/100) STORED,
    PRIMARY KEY (shop,id), UNIQUE(shop,number)
);
