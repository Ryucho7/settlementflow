-- 한 DB = 하나의 고정된 모의 원본이다. 실제 결제나 개인정보는 사용하지 않는다.
create table dataset (
    id integer primary key check (id = 1),
    rows_count integer not null check(rows_count between 100 and 1000000),
    finished boolean not null default false
);
create table orders (
    order_id bigint primary key, store_id integer not null, paid_at timestamptz not null,
    amount bigint not null check(amount>0), refund bigint not null check(refund between 0 and amount)
);
-- 잘못된 거래도 대사 대상이다. 주문이 없는 결제와 중복 승인을 적재할 수 있어야 한다.
create table payments (
    event_id bigint generated always as identity primary key, order_id bigint not null,
    store_id integer not null, paid_at timestamptz not null,
    kind varchar(10) not null check(kind in ('CAPTURE','REFUND')), amount bigint not null check(amount>0)
);
create index payments_lookup on payments(order_id,store_id);

-- 동일 매장·주문의 집계는 한 번만 저장하며 보류 건은 정산 대상액을 0으로 고정한다.
create table reconciled (
    store_id integer not null, order_id bigint not null, business_day date not null,
    expected bigint, actual bigint, reason varchar(20) not null, net bigint not null,
    primary key(store_id,order_id),
    check(reason in ('MATCH','PARTIAL','CANCELLED','NO_PAYMENT','DUPLICATE','MISMATCH','NO_ORDER','BAD_REFUND')),
    check(net >= 0 and (reason in ('MATCH','PARTIAL') or net=0))
);
create index issue_lookup on reconciled(store_id,business_day,reason,order_id)
    where reason not in ('MATCH','PARTIAL','CANCELLED');
create table daily (
    store_id integer not null, business_day date not null, reason varchar(20) not null,
    line_count bigint not null, net bigint not null,
    primary key(store_id,business_day,reason)
);
