package io.github.ryucho7.settlement.street;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/** 전달 완료 원장만 불러와 한국 영업일별로 모의 수수료와 정산 예정액을 산출한다. */
@RestController
@EnableScheduling
@ConditionalOnProperty(name="street.enabled", havingValue="true")
public class StreetBook {
    private static final ZoneId SEOUL=ZoneId.of("Asia/Seoul");
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RestClient orders;
    public record Sale(int shop,String id,int number,String channel,int amount,long delivered){}
    public record Line(int shop,String day,long count,long gross,long fee,long net){}
    public record Detail(int shop,int number,String day,long delivered,int gross,int fee,int net){}

    public StreetBook(JdbcTemplate db,TransactionTemplate tx,@Value("${street.orders}") String url,
                      @Value("${street.feed-key}") String key){
        if(!key.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("정산 원본 키 확인");
        this.db=db;this.tx=tx;
        var http=new SimpleClientHttpRequestFactory();
        http.setConnectTimeout(Duration.ofSeconds(1));http.setReadTimeout(Duration.ofSeconds(3));
        orders=RestClient.builder().requestFactory(http).baseUrl(url).defaultHeader("X-Street-Key",key).build();
    }

    /** 네트워크 호출은 DB 트랜잭션 밖에서 한다. 조회 실패를 매출 0원으로 바꾸지 않는다. */
    private List<Line> reconcile(){
        Sale[] rows;
        try{
            rows=orders.get().uri("/internal/street/v1/feed").retrieve().body(Sale[].class);
        }catch(RestClientException unavailable){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);}
        return reconcile(db,tx,rows,()->db.execute("select pg_advisory_xact_lock(17001102)"));
    }

    /** 내부 HTTP와 공개 체험의 전달 목록에 같은 검증, 중복 대조, 한국 영업일 집계를 적용한다. */
    public static List<Line> reconcile(JdbcTemplate db,TransactionTemplate tx,Sale[] rows,Runnable lock){
        if(rows==null||rows.length>2000)throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        Set<String> ids=new HashSet<>();
        for(var row:rows){
            if(row==null||row.shop()<0||row.shop()>1||row.id()==null||!row.id().matches("[a-f0-9]{32}")||
                !ids.add(row.shop()+row.id())||row.number()<1||row.amount()<1||row.amount()>10000000||
                row.delivered()<1||row.channel()==null||!Set.of("kiosk","table","qr","counter","pos").contains(row.channel()))
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
        return tx.execute(t->{
            // 과거 응답이 늦게 도착해도 저장된 판매를 지우지 않는다. 동일 번호의 다른 금액은 누락 없이 중단한다.
            lock.run();
            var old=new HashMap<String,Sale>();
            db.query("select shop,id,number,channel,gross,delivered_ms from street.sale",rs->{
                Sale row=new Sale(rs.getInt(1),rs.getString(2),rs.getInt(3),rs.getString(4),rs.getInt(5),rs.getLong(6));
                old.put(row.shop()+row.id(),row);
            });
            var values=new ArrayList<Object[]>();
            for(var row:rows){
                var prior=old.get(row.shop()+row.id());
                if(prior!=null&&!prior.equals(row))throw new ResponseStatusException(HttpStatus.CONFLICT);
                if(prior==null)values.add(new Object[]{row.shop(),row.id(),row.number(),row.channel(),
                    Instant.ofEpochMilli(row.delivered()).atZone(SEOUL).toLocalDate(),row.delivered(),row.amount()});
            }
            if(!values.isEmpty())db.batchUpdate("insert into street.sale(shop,id,number,channel,day,delivered_ms,gross) values(?,?,?,?,?,?,?)",values);
            return db.query("""
                select shop,day,count(*),sum(gross),sum(fee),sum(gross-fee)
                from street.sale group by shop,day order by day desc,shop
                """,(rs,n)->new Line(rs.getInt(1),rs.getString(2),rs.getLong(3),rs.getLong(4),rs.getLong(5),rs.getLong(6)));
        });
    }

    /** 마감 화면은 30초 주기 동기화를 기다리지 않고 원장과 다시 대조한다. */
    @GetMapping("/internal/street/v1/statement")
    public List<Line> statement(){return reconcile();}

    /** 마감 합계에서 개별 주문을 추측하지 않고 실제 반영한 전달 건을 조회한다. */
    public static Optional<Detail> detail(JdbcTemplate db,int shop,String id){
        return db.query("select shop,number,day,delivered_ms,gross,fee,gross-fee from street.sale where shop=? and id=?",
            (rs,n)->new Detail(rs.getInt(1),rs.getInt(2),rs.getString(3),rs.getLong(4),
                rs.getInt(5),rs.getInt(6),rs.getInt(7)),shop,id).stream().findFirst();
    }

    /** 내부 매장 서비스만 호출할 수 있는 주문 한 건의 정산 대조다. */
    @GetMapping("/internal/street/v1/sale")
    public Map<String,Optional<Detail>> sale(@RequestParam int shop,@RequestParam String id){
        if((shop!=0&&shop!=1)||!id.matches("[0-9a-f]{32}"))throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        reconcile();
        return Map.of("sale",detail(db,shop,id));
    }

    /** 읽기 동기화만 반복한다. 주문 등록과 결제 호출은 수행하지 않는다. */
    @Scheduled(initialDelay=30000,fixedDelay=30000)
    public void collect(){reconcile();}
}
