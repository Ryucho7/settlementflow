package io.github.ryucho7.settlement;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** 정산이 마감된 스냅샷의 집계와 보류 사유만 노출하는 로컬 전용 조회 API다. */
@RestController
@RequestMapping("/api")
public class ReportApi {
    private static final String HELD = " reason not in ('MATCH','PARTIAL','CANCELLED') ";
    private static final String ISSUES = """
            select store_id,order_id,business_day,expected,actual,reason from reconciled
            where (?=0 or store_id=?) and (?='' or business_day=nullif(?,'')::date)
            and (?='ALL' or reason=?) and
            """ + HELD + "order by business_day,store_id,order_id";
    private static final List<String> CODES = List.of("ALL","NO_PAYMENT","DUPLICATE","MISMATCH","NO_ORDER","BAD_REFUND");
    private final JdbcTemplate db;

    /** 생성자로 읽기용 DB 접근 객체를 받는다. */
    public ReportApi(JdbcTemplate db) { this.db=db; }

    /** 완료 전까지 부분 합계가 정상 매출처럼 보이지 않도록 503을 반환한다. */
    private void ready() {
        if (!Boolean.TRUE.equals(db.queryForObject("select exists(select 1 from dataset where finished)",Boolean.class))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    /** 일별·매장별·사유별 집계를 보낸다. 월 합계는 같은 집계 행에서 계산한다. */
    @GetMapping("/summary")
    public List<Map<String,Object>> summary() {
        ready();
        return db.queryForList("select * from daily order by business_day,store_id,reason");
    }

    /** 잘못된 필터를 묵시적으로 전체 매장 조회로 바꾸지 않는다. */
    private Object[] filter(int store,LocalDate day,String reason) {
        if (store<0 || store>3 || !CODES.contains(reason) ||
            (day!=null && (day.getYear()!=2026 || day.getMonthValue()!=1))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        ready();
        String iso=day==null ? "" : day.toString();
        return new Object[]{store,store,iso,iso,reason,reason};
    }

    /** 예외 거래는 영업일, 매장, 주문 ID 순으로 고정해 페이지의 순서를 보존한다. */
    @GetMapping("/issues")
    public List<Map<String,Object>> issues(@RequestParam(defaultValue="0") int store,
           @RequestParam(required=false) LocalDate day, @RequestParam(defaultValue="ALL") String reason,
           @RequestParam(defaultValue="0") int page) {
        if (page<0 || page>5000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var args=java.util.Arrays.copyOf(filter(store,day,reason),7);
        args[6]=page*20;
        return db.queryForList(ISSUES+" limit 20 offset ?",args);
    }

    /** 조회 화면의 필터를 그대로 사용한다. PostgreSQL 커서와 SXSSF로 메모리 사용량을 제한한다. */
    @Transactional(readOnly=true)
    @GetMapping("/issues.xlsx")
    public void export(@RequestParam(defaultValue="0") int store,@RequestParam(required=false) LocalDate day,
                       @RequestParam(defaultValue="ALL") String reason,HttpServletResponse response) throws IOException {
        Object[] args=filter(store,day,reason);
        try(var workbook=new SXSSFWorkbook(100)) {
            var sheet=workbook.createSheet("대사 보류 목록");
            var header=sheet.createRow(0);
            String[] titles={"매장","주문 ID","한국 영업일","주문 순액(원)","결제 순액(원)","보류 사유"};
            for(int i=0;i<titles.length;i++) {
                header.createCell(i).setCellValue(titles[i]);
                sheet.setColumnWidth(i,18*256);
            }
            sheet.createFreezePane(0,1);
            int[] index={1};
            db.query(connection->{
                var statement=connection.prepareStatement(ISSUES);
                statement.setFetchSize(500);
                for(int i=0;i<args.length;i++) statement.setObject(i+1,args[i]);
                return statement;
            }, (RowCallbackHandler) rs -> append(sheet.createRow(index[0]++),rs));
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setHeader("Content-Disposition","attachment; filename=settlement-review.xlsx");
            workbook.write(response.getOutputStream());
        }
    }

    /** 결제 또는 주문이 없으면 금액을 비워 둔다. 실제 0원 거래와 구별된다. */
    private void append(org.apache.poi.ss.usermodel.Row row,ResultSet rs) throws SQLException {
        row.createCell(0).setCellValue(rs.getInt(1));
        row.createCell(1).setCellValue(rs.getLong(2));
        row.createCell(2).setCellValue(rs.getString(3));
        for(int c=4;c<=5;c++) if(rs.getObject(c)!=null) row.createCell(c-1).setCellValue(rs.getLong(c));
        row.createCell(5).setCellValue(rs.getString(6));
    }
}
