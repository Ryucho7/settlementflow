package io.github.ryucho7.settlement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.batch.core.*;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** 가상 주문·결제 생성, 대사, 마감 공개의 세 단계가 같은 PostgreSQL 트랜잭션 관리자를 사용한다. */
@Configuration
public class ClosingJob {
    private final JdbcClient sql;
    private final int rows;
    private final int window;

    /** 실행 전 범위를 제한한다. 잘못된 건수로 대용량 SQL을 실행하지 않는다. */
    public ClosingJob(JdbcClient sql, @Value("${demo.rows}") int rows,
                      @Value("${demo.window:25000}") int window) {
        if (rows < 100 || rows > 1_000_000 || window < 1 || window > 100_000) {
            throw new IllegalArgumentException("합성 주문은 100~100만 건, 구간은 1~10만 건입니다.");
        }
        this.sql = sql;
        this.rows = rows;
        this.window = window;
    }

    /** 배치 SQL은 사용자가 지정할 수 없는 클래스패스 리소스에서 읽는다. */
    private String query(String name) throws IOException {
        return new ClassPathResource("sql/"+name+".sql").getContentAsString(StandardCharsets.UTF_8);
    }

    /** 재시작할 때 식별 파라미터를 재사용해 완료된 단계를 건너뛴다. */
    JobParameters parameters() {
        return new JobParametersBuilder().addLong("rows", (long) rows).addString("snapshot","2026-01-v1").toJobParameters();
    }

    /** 시드를 원자적으로 생성한다. 건수가 달라진 원본은 기존 마감에 섞을 수 없다. */
    @Bean
    Job closeMonth(JobRepository repository, PlatformTransactionManager tx) throws IOException {
        String seed = query("seed"), payments = query("payments"), match = query("match");
        Step source = new StepBuilder("source", repository).tasklet((contribution, context) -> {
            int created = sql.sql("insert into dataset(id,rows_count) values(1,?) on conflict do nothing")
                    .param(rows).update();
            if (created != 1) throw new IllegalStateException("이미 원본이 있습니다. 새 실험은 다른 DB를 사용하세요.");
            sql.sql(seed).param("rows",rows).update();
            sql.sql(payments).param("rows",rows).update();
            sql.sql("analyze orders").update();
            sql.sql("analyze payments").update();
            return RepeatStatus.FINISHED;
        },tx).build();

        // 한 호출이 한 트랜잭션이다. 마지막 ID와 판정 행이 같이 커밋되므로 실패한 구간부터 재개한다.
        Step reconcile = new StepBuilder("reconcile",repository).tasklet((contribution,context) -> {
            var checkpoint = contribution.getStepExecution().getExecutionContext();
            int lo = checkpoint.getInt("lastId",0);
            int end = rows + rows/100;
            int hi = Math.min(end,lo+window);
            int count = sql.sql(match).param("lo",lo).param("hi",hi).update();
            contribution.incrementWriteCount(count);
            checkpoint.putInt("lastId",hi);
            return hi == end ? RepeatStatus.FINISHED : RepeatStatus.CONTINUABLE;
        },tx).build();

        // 집계와 공개 상태가 함께 커밋되기 전에는 API가 부분 합계를 노출하지 않는다.
        Step publish = new StepBuilder("publish",repository).tasklet((contribution,context) -> {
            long count = sql.sql("select count(*) from reconciled").query(Long.class).single();
            if (count != rows+rows/100) throw new IllegalStateException("대사 건수 불일치");
            sql.sql("""
                    insert into daily select store_id,business_day,reason,count(*),sum(net)
                    from reconciled group by store_id,business_day,reason
                    """).update();
            sql.sql("update dataset set finished=true where id=1").update();
            return RepeatStatus.FINISHED;
        },tx).build();
        return new JobBuilder("closeMonth",repository).start(source).next(reconcile).next(publish).build();
    }

    /** 이미 마감된 원본은 재기동해도 읽기만 한다. 실패한 작업은 동일 파라미터로 다음 기동에 재개한다. */
    @Bean
    @ConditionalOnProperty(name="demo.auto", havingValue="true")
    ApplicationRunner runBatch(JobLauncher launcher, Job closeMonth) {
        return args -> {
            var saved = sql.sql("select rows_count from dataset where finished").query(Integer.class).optional();
            if (saved.isPresent()) {
                if (saved.get() != rows) throw new IllegalStateException("기존 실험 건수와 다릅니다. 별도 DB를 사용하세요.");
                return;
            }
            JobExecution run = launcher.run(closeMonth,parameters());
            if (run.getStatus()!=BatchStatus.COMPLETED) throw new IllegalStateException("대사가 완료되지 않았습니다.");
        };
    }
}
