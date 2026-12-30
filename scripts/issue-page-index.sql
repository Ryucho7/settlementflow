-- 마감된 합성 자료의 전체 보류 목록을 화면과 같은 순서로 읽는다.
-- 기존 매장별 인덱스는 유지한다. 트랜잭션 밖에서 한 번만 실행한다.
-- 중단된 경우 pg_index의 indisvalid와 정의를 확인한 뒤 복구 여부를 판단한다.
SET lock_timeout = '3s';
SET statement_timeout = '90s';
CREATE INDEX CONCURRENTLY IF NOT EXISTS issue_page_order_v1
    ON public.reconciled (business_day, store_id, order_id)
    INCLUDE (reason, expected, actual)
    WHERE reason NOT IN ('MATCH', 'PARTIAL', 'CANCELLED');
