package io.github.ryucho7.settlement;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

/** 외부 매출 대사 실험이다. 실전표와 외부 호출 없이 원전표 충돌과 기수락 이력을 분리한다. */
class ReceiptRecoveryTest {
    /** 실제 정산 SQL로 먼저 금액을 대조한 후, 같은 매장의 원전표가 한 건일 때만 전송 후보를 만든다. */
    @Test
    void withholdAmbiguousAndAlreadyProcessedReceipts() throws Exception {
        try (var db = new PostgreSQLContainer<>("postgres:17-alpine")) {
            db.start();
            var ds = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__settlement.sql")).execute(ds);
            var sql = JdbcClient.create(ds);
            // 100건 모두 내부 장부에서는 정상이다. 다른 매장의 같은 번호는 이 매장의 전표가 아니다.
            sql.sql("""
                    insert into orders select n,1,'2026-12-27 23:59:59+09',7000,0
                    from generate_series(1,100) n
                    """).update();
            sql.sql("insert into payments(order_id,store_id,paid_at,kind,amount) " +
                    "select order_id,store_id,paid_at,'CAPTURE',amount from orders").update();
            String match = new ClassPathResource("sql/match.sql").getContentAsString(StandardCharsets.UTF_8);
            assertThat(sql.sql(match).param("lo",0).param("hi",100).update()).isEqualTo(100);
            sql.sql("create table receipts(store_id int, receipt_id bigint, amount bigint)").update();
            sql.sql("insert into receipts select store_id,order_id,amount from orders").update();
            sql.sql("insert into receipts values(1,100,7000),(2,1,7000)").update();
            sql.sql("create table history(store_id int, original bigint, alias_id bigint, result text)").update();
            // 이력은 이 실험의 조회 기간으로 제한했다고 가정한다. 불명도 재전송 후보에서 제외한다.
            sql.sql("""
                    create view decisions as
                    with source as (
                      select store_id,receipt_id,count(*) n,min(amount) amount
                      from receipts group by store_id,receipt_id
                    )
                    select r.order_id,case
                      when s.n is null then 'MISSING'
                      when s.n<>1 then 'AMBIGUOUS'
                      when s.amount<>r.net then 'AMOUNT'
                      when exists (select 1 from history h where h.store_id=r.store_id
                           and r.order_id in (h.original,h.alias_id) and h.result='UNKNOWN') then 'REVIEW'
                      when exists (select 1 from history h where h.store_id=r.store_id
                           and r.order_id in (h.original,h.alias_id) and h.result='ACCEPTED') then 'SKIP'
                      else 'READY' end decision
                    from reconciled r left join source s on s.store_id=r.store_id and s.receipt_id=r.order_id
                    where r.reason='MATCH' and r.business_day=date '2026-12-27'
                    """).update();
            assertThat(count(sql,"READY")).isEqualTo(99);
            assertThat(count(sql,"AMBIGUOUS")).isOne();
            // 추가 대조군은 원번호·대체번호·불명·타매장·원본 누락·금액 차이를 하나씩 만든다.
            sql.sql("insert into history values (1,1,null,'ACCEPTED'),(1,777,2,'ACCEPTED')," +
                    "(1,3,null,'UNKNOWN'),(2,4,null,'ACCEPTED')").update();
            sql.sql("delete from receipts where store_id=1 and receipt_id=5").update();
            sql.sql("update receipts set amount=6000 where receipt_id=6").update();
            assertThat(sql.sql("select decision from decisions where order_id<=6 order by order_id")
                    .query(String.class).list()).containsExactly("SKIP","SKIP","REVIEW","READY","MISSING","AMOUNT");
            assertThat(count(sql,"READY")).isEqualTo(94);
            // 합성 이력에만 수락을 기록하고 같은 조건으로 다시 조회한다.
            sql.sql("insert into history select 1,order_id,null,'ACCEPTED' from decisions where decision='READY'").update();
            assertThat(count(sql,"READY")).isZero();
            assertThat(count(sql,"SKIP")).isEqualTo(96);
            assertThat(count(sql,"AMBIGUOUS")).isOne();
            System.out.println("RECEIPTLAB matched=100 unique=99 ambiguous=1 eligible=94 replay=0");
        }
    }

    /** 전송 후보 조회에는 업무 변경이 없으며 결과는 외부 수락과 구분한다. */
    private int count(JdbcClient sql, String decision) {
        return sql.sql("select count(*) from decisions where decision=?").param(decision).query(Integer.class).single();
    }
}
