-- 양쪽을 같은 키 구간으로 먼저 제한한다. 결제 이벤트를 합쳐야 조인으로 주문액이 늘지 않는다.
with p as (
    select store_id,order_id,min(paid_at) paid_at,
           count(*) filter(where kind='CAPTURE') approvals,
           sum(case when kind='CAPTURE' then amount else 0 end)::bigint gross,
           sum(case when kind='REFUND' then amount else 0 end)::bigint returned
    from payments where order_id > :lo and order_id <= :hi group by store_id,order_id
), o as (
    select * from orders where order_id > :lo and order_id <= :hi
), checked as (
    select coalesce(o.store_id,p.store_id) store_id, coalesce(o.order_id,p.order_id) order_id,
           (coalesce(o.paid_at,p.paid_at) at time zone 'Asia/Seoul')::date business_day,
           o.amount-o.refund expected,p.gross-p.returned actual,
           case when o.order_id is null then 'NO_ORDER'
                when p.order_id is null or p.approvals=0 then 'NO_PAYMENT'
                when p.approvals>1 then 'DUPLICATE'
                when p.returned>p.gross then 'BAD_REFUND'
                when o.amount<>p.gross or o.refund<>p.returned then 'MISMATCH'
                when o.refund=o.amount then 'CANCELLED'
                when o.refund>0 then 'PARTIAL'
                else 'MATCH' end reason
    from o full join p using(store_id,order_id)
)
-- 순액이 우연히 같아도 승인액과 환불액을 각각 비교한다. 검토 건을 임의로 합산하지 않는다.
insert into reconciled(store_id,order_id,business_day,expected,actual,reason,net)
select store_id,order_id,business_day,expected,actual,reason,
       case when reason in ('MATCH','PARTIAL') then expected else 0 end from checked
on conflict(store_id,order_id) do nothing
