package io.github.ryucho7.settlement;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 내부 공급만 합성하고 PostgreSQL의 집계, 재마감, 만료와 API 권한은 실제 실행한다. */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties={"demo.auto=false","cafe.link.token=testing","cafe.cron=-"})
class CafeTest {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17-alpine");
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }
    @MockitoBean CafeSource source;
    @Autowired CafeBook book;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    /** 같은 주문과 환불을 여러 번 반영해도 마감 차액 합계는 현재 순액과 같다. */
    @Test
    @Sql("/sql/cafe.sql")
    void closeAndCorrect() throws Exception {
        String a="a".repeat(64), b="b".repeat(64);
        UUID id=UUID.randomUUID();
        long expires=System.currentTimeMillis()+1800000;
        for (int r=0;r<=2;r++) {
            when(source.read(a)).thenReturn(List.of(new CafeSource.Sale(a,id,2,r,expires)));
            var seen=book.refresh(a,null);
            assertThat(seen.periods()).hasSize(2);
            assertThat(seen.entries().getFirst()).containsEntry("net",(2-r)*3395).containsEntry("fee",(2-r)*105);
            for (int i=0;i<2;i++) {
                var result=book.refresh(a,new CafeBook.Close(id,r));
                assertThat(result.entries().getFirst()).containsEntry("version",r+1)
                    .containsEntry("delta",r==0?6790:-3395);
                for(var row:result.periods()) assertThat(row).containsEntry("closed",(2-r)*3395);
            }
        }
        assertThat(book.refresh(b,null).entries()).isEmpty();
        assertThatThrownBy(()->book.refresh(b,new CafeBook.Close(id,2))).hasMessageContaining("409");
        assertThatThrownBy(()->book.refresh(a,new CafeBook.Close(id,1))).hasMessageContaining("409");
        mvc.perform(get("/api/statement")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/statement").header("X-Visit",a,b)).andExpect(status().isUnauthorized());
        // 자정 경계는 서버 기본 시간대와 독립적으로 한국 날짜와 월이 바뀌어야 한다.
        assertThat(db.queryForList("""
            select ((to_timestamp(x/1000.0)-interval '30 minutes') at time zone 'Asia/Seoul')::date::text
            from (values (extract(epoch from timestamptz '2026-02-01 00:29:59+09')*1000),
                         (extract(epoch from timestamptz '2026-02-01 00:30:00+09')*1000)) t(x)
            """,String.class)).containsExactly("2026-01-31","2026-02-01");
        // 별도 방문자의 유효 주문을 지난 영업일로 재현해 배치 두 번과 자동 마감을 검증한다.
        when(source.read(b)).thenReturn(List.of(new CafeSource.Sale(b,id,1,0,expires)));
        book.refresh(b,null);
        db.update("update cafe.entry set day=date '2026-01-31' where owner=?",b);
        book.refresh("",null);
        book.refresh("",null);
        assertThat(db.queryForList("select period from cafe.period where owner=? and closed=3395",String.class,b))
                .containsExactlyInAnyOrder("2026-01","2026-01-31");
        assertThat(db.queryForObject("select count(*) from cafe.closure",Integer.class)).isEqualTo(4);
        db.update("update cafe.entry set expires=0");
        book.purge();
        assertThat(db.queryForObject("select count(*) from cafe.closure",Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from cafe.period",Integer.class)).isZero();
    }
}
