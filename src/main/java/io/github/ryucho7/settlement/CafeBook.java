package io.github.ryucho7.settlement;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 정산과 재정산을 한 트랜잭션에서 처리한다. 기존 1월 마감과 별개의 30분 체험 장부다. */
@Service
@ConditionalOnProperty(name="cafe.link.token")
public class CafeBook {
    private final JdbcTemplate db;
    private final CafeSource source;
    private final ObjectMapper mapper;
    public CafeBook(JdbcTemplate db, CafeSource source, ObjectMapper mapper) {
        this.db=db;
        this.source=source;
        this.mapper=mapper;
    }

    /** 마감하려는 주문과 화면에서 마지막으로 확인한 누적 환불 수량이다. */
    public record Close(UUID id, int refunded) {}
    public record Statement(List<Map<String,Object>> entries, List<Map<String,Object>> periods) {}

    /** 다중 앱 배포 중에도 늦게 온 응답이 새 환불을 덮지 않도록 읽기 전부터 잠근다. */
    @Transactional(timeout=6)
    public Statement refresh(String owner, Close target) {
        boolean batch=owner.isEmpty();
        db.execute("set local lock_timeout='1500ms'");
        db.execute("select pg_advisory_xact_lock(14011405)");
        var rows=source.read(owner);
        String json;
        try {
            json=mapper.writeValueAsString(rows);
        } catch (java.io.IOException bad) {
            throw new IllegalStateException("정산 입력 변환 실패");
        }
        // 만료된 주문을 먼저 정리한다. 삭제와 함께 마감 이력도 정리된다.
        db.update("""
                delete from cafe.entry where (?='' or owner=?)
                and expires<=floor(extract(epoch from statement_timestamp())*1000)
                """,owner,owner);
        // 기존 체험 장부는 접수 30분 후 만료된다. 한국시간 자정 전에 산 커피는 전날 매출이다.
        db.update("""
                insert into cafe.entry(owner,id,expires,day,cups,refunded)
                select owner,id,expires,
                       ((to_timestamp(expires/1000.0)-interval '30 minutes') at time zone 'Asia/Seoul')::date,
                       cups,refunded
                from jsonb_to_recordset(?::jsonb) as r(owner text,id uuid,expires bigint,cups int,refunded int)
                where expires>floor(extract(epoch from statement_timestamp())*1000)
                on conflict(owner,id) do update set refunded=excluded.refunded
                where cafe.entry.refunded<excluded.refunded
                """,json);

        if (target!=null) {
            // 같은 화면에서 두 번 눌러도 버전이 늘지 않는다. 환불 후 옛 화면에서 마감하면 충돌이다.
            if (batch || target.id()==null || !Boolean.TRUE.equals(db.queryForObject("""
                    select exists(select 1 from cafe.entry where owner=? and id=? and refunded=?)
                    """,Boolean.class,owner,target.id(),target.refunded()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            }
        }
        if (batch || target!=null) {
            // 지난 영업일은 자동 마감하며, 현재 영업일은 선택한 주문만 수동 마감한다.
            db.update("""
                    insert into cafe.closure(owner,id,refunded,version,net,delta)
                    select owner,id,refunded,version+1,net,net-closed from cafe.current_book
                    where ((? and day<(statement_timestamp() at time zone 'Asia/Seoul')::date)
                           or (owner=? and id=?))
                    and (version=0 or net<>closed)
                    on conflict(owner,id,refunded) do nothing
                    """,batch,owner,target==null?null:target.id());
        }
        rebuild(owner);
        if (batch) return new Statement(List.of(),List.of());
        return new Statement(db.queryForList("""
                select id,day,cups,refunded,gross,fee,net,version,closed,delta,expires
                from cafe.current_book where owner=? order by expires desc,id
                """,owner),db.queryForList("""
                select period,orders,gross,refund,fee,net,closed from cafe.period
                where owner=? order by period desc
                """,owner));
    }

    /** 주문 앱이 잠시 응답하지 않아도 만료 이력은 독립 트랜잭션으로 지운다. */
    @Transactional(timeout=4)
    public void purge() {
        db.execute("set local lock_timeout='1500ms'");
        db.execute("select pg_advisory_xact_lock(14011405)");
        if (db.update("delete from cafe.entry where expires<=floor(extract(epoch from statement_timestamp())*1000)")>0) {
            rebuild("");
        }
    }

    /** 같은 기간을 다시 더하지 않고 현재 행에서 일별·월별 두 집계를 함께 재구성한다. */
    private void rebuild(String owner) {
        db.update("delete from cafe.period where ?='' or owner=?",owner,owner);
        db.update("""
                insert into cafe.period(owner,period,orders,gross,refund,fee,net,closed)
                select owner,p.period,count(*),sum(gross),sum(refunded*3500),sum(fee),sum(net),sum(closed)
                from cafe.current_book
                cross join lateral (values(to_char(day,'YYYY-MM-DD')), (to_char(day,'YYYY-MM'))) p(period)
                where ?='' or owner=? group by owner,p.period
                """,owner,owner);
    }
}
