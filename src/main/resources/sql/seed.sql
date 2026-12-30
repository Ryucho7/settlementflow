-- 주문 N건을 한국시간 1월의 세 매장에 분배한다. 100건마다 같은 예외 패턴을 반복한다.
insert into orders
select n, 1 + n % 3,
       timestamptz '2026-01-01 00:00:00+09' + (n % 31) * interval '24 hours' + (n % 86400) * interval '1 second',
       10000, case n % 100 when 0 then 10000 when 5 then 3000 else 0 end
from generate_series(1, :rows) n
