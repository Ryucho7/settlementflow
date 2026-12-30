-- 01번은 결제 누락, 02번은 중복 승인, 03번은 금액 차이, 06번은 과다 환불이다.
insert into payments(order_id,store_id,paid_at,kind,amount)
select order_id, store_id, paid_at, 'CAPTURE', amount + case when order_id%100=3 then 500 else 0 end
from orders where order_id%100<>1
union all
select order_id, store_id, paid_at, 'CAPTURE', amount from orders where order_id%100=2
union all
select order_id, store_id, paid_at, 'REFUND', case when order_id%100=6 then amount+100 else refund end
from orders where refund>0 or order_id%100=6
union all
-- 주문 범위 밖에 별도 결제만 존재하는 건을 1% 추가한다.
select :rows + order_id/100,store_id,paid_at,'CAPTURE',amount from orders where order_id%100=0
