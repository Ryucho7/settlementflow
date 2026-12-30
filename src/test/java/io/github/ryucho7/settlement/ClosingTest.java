package io.github.ryucho7.settlement;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.ByteArrayInputStream;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.*;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobInstanceAlreadyCompleteException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 별도 PostgreSQL에서 첫 구간 커밋 이후 실패와 동일 작업 재시작을 재현한다. */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties={"demo.auto=false","demo.rows=100","demo.window=50"})
class ClosingTest {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine");
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }

    @Autowired JdbcClient sql;
    @Autowired JobLauncher launcher;
    @Autowired Job job;
    @Autowired ClosingJob closing;
    @Autowired MockMvc mvc;

    /** 주입한 DB 오류가 첫 구간과 최종 마감 공개에 영향을 주는지 분리해 검사한다. */
    @Test
    void resumesOnlyUncommittedWindowsAndDoesNotPayTwice() throws Exception {
        sql.sql("alter table reconciled add constraint stop_second check(order_id<=50)").update();
        var failed=launcher.run(job,closing.parameters());
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(amount("select count(*) from reconciled")).isEqualTo(50);
        assertThat(amount("select count(*) from daily")).isZero();
        assertThat(amount("select count(*) from dataset where finished")).isZero();
        for (String endpoint : new String[]{"summary","issues","issues.xlsx"}) {
            mvc.perform(get("/api/"+endpoint)).andExpect(status().isServiceUnavailable());
        }
        sql.sql("alter table reconciled drop constraint stop_second").update();
        var done=launcher.run(job,closing.parameters());
        assertThat(done.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(done.getStepExecutions()).filteredOn(s->s.getStepName().equals("reconcile"))
            .singleElement().satisfies(s->assertThat(s.getCommitCount()).isEqualTo(2));
        assertThat(amount("select count(*) from reconciled")).isEqualTo(101);
        assertThat(amount("select sum(net) from daily")).isEqualTo(947000);
        assertThat(amount("select count(*) from dataset where finished")).isEqualTo(1);
        assertThat(amount("select count(*) from reconciled where business_day not between '2026-01-01' and '2026-01-31'")).isZero();
        assertThat(sql.sql("select reason from reconciled where order_id in (1,2,3,5,6,100,101) order by order_id")
             .query(String.class).list()).containsExactly("NO_PAYMENT","DUPLICATE","MISMATCH","PARTIAL","BAD_REFUND","CANCELLED","NO_ORDER");
        assertThatThrownBy(()->launcher.run(job,closing.parameters())).isInstanceOf(JobInstanceAlreadyCompleteException.class);
        assertThat(amount("select sum(net) from daily")).isEqualTo(947000);
        verifyReports();
    }

    /** 같은 영업일·매장·사유는 화면과 엑셀 모두 동일한 주문 한 건을 가리켜야 한다. */
    private void verifyReports() throws Exception {
        mvc.perform(get("/api/summary")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].business_day").value("2026-01-01"));
        for (String filter : new String[]{"store=4","page=-1","day=2025-12-31","reason=MATCH"}) {
            mvc.perform(get("/api/issues?"+filter)).andExpect(status().isBadRequest());
        }
        String filter="?store=2&day=2026-01-02&reason=NO_PAYMENT";
        mvc.perform(get("/api/issues"+filter)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].order_id").value(1))
            .andExpect(jsonPath("$[0].actual").doesNotExist());
        var bytes=mvc.perform(get("/api/issues.xlsx"+filter)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsByteArray();
        try (var workbook=new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet=workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isOne();
            var row=sheet.getRow(1);
            assertThat(row.getCell(1).getNumericCellValue()).isEqualTo(1);
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("2026-01-02");
            assertThat(row.getCell(4)).isNull();
            assertThat(row.getCell(5).getStringCellValue()).isEqualTo("NO_PAYMENT");
        }
    }

    /** 테스트가 정의한 고정 집계문만 실행한다. */
    private long amount(String statement) { return sql.sql(statement).query(Long.class).single(); }
}
