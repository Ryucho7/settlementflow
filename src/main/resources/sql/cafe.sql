-- 체험판 전용이다. 기존 배치의 dataset, reconciled, daily는 그대로 둔다.
CREATE SCHEMA IF NOT EXISTS cafe;
CREATE TABLE IF NOT EXISTS cafe.entry (
    owner text NOT NULL CHECK (owner ~ '^[0-9a-f]{64}$'),
    id uuid NOT NULL,
    expires bigint NOT NULL,
    day date NOT NULL,
    cups int NOT NULL CHECK (cups BETWEEN 1 AND 10),
    refunded int NOT NULL CHECK (refunded BETWEEN 0 AND cups),
    gross int GENERATED ALWAYS AS (cups*3500) STORED,
    -- 체험 수수료는 남은 한 잔당 3,500원의 3%인 105원이다.
    fee int GENERATED ALWAYS AS ((cups-refunded)*105) STORED,
    net int GENERATED ALWAYS AS ((cups-refunded)*3395) STORED,
    PRIMARY KEY(owner,id)
);
CREATE INDEX IF NOT EXISTS cafe_expiry ON cafe.entry(expires);
-- 마감 당시 금액은 덮어쓰지 않는다. 같은 환불 상태는 한 번만 마감할 수 있다.
CREATE TABLE IF NOT EXISTS cafe.closure (
    owner text NOT NULL, id uuid NOT NULL, refunded int NOT NULL,
    version int NOT NULL, net int NOT NULL, delta int NOT NULL,
    PRIMARY KEY(owner,id,version),
    UNIQUE(owner,id,refunded),
    FOREIGN KEY(owner,id) REFERENCES cafe.entry ON DELETE CASCADE
);
-- 일별·월별 집계는 이 방문에서 살아 있는 주문만 포함한다.
CREATE TABLE IF NOT EXISTS cafe.period (
    owner text NOT NULL, period text NOT NULL,
    orders int NOT NULL, gross int NOT NULL, refund int NOT NULL,
    fee int NOT NULL, net int NOT NULL, closed int NOT NULL,
    PRIMARY KEY(owner,period)
);
CREATE OR REPLACE VIEW cafe.current_book AS
    SELECT e.*, coalesce(c.version,0) AS version, coalesce(c.net,0) AS closed,
           coalesce(c.delta,0) AS delta
    FROM cafe.entry e LEFT JOIN LATERAL (
        SELECT version,net,delta FROM cafe.closure h
        WHERE h.owner=e.owner AND h.id=e.id ORDER BY version DESC LIMIT 1
    ) c ON true;
