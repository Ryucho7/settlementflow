package io.github.ryucho7.settlement;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** 서버 간 키가 설정된 환경에만 방문자별 체험 정산을 추가한다. */
@RestController
@ConditionalOnProperty(name="cafe.link.token")
@EnableScheduling
public class CafeApi {
    private final CafeBook book;
    public CafeApi(CafeBook book) { this.book=book; }

    /** 원문은 보관하지 않는다. 외부 요청이 전체 배치 범위를 지정할 수 없도록 한다. */
    private String owner(HttpServletRequest request) {
        var headers=request.getHeaders("X-Visit");
        String raw=headers.hasMoreElements()?headers.nextElement():"";
        if (headers.hasMoreElements() || !raw.matches("[a-f0-9]{64}"))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 배치를 기다리지 않고 같은 방문자의 주문을 바로 반영한다. */
    @GetMapping("/api/statement")
    public CafeBook.Statement view(HttpServletRequest request) {
        return book.refresh(owner(request),null);
    }

    /** 기존 마감이 있으면 차액만 조정한다. 지급 요청은 만들지 않는다. */
    @PostMapping(path="/api/statement", consumes="application/json")
    public CafeBook.Statement close(HttpServletRequest request, @RequestBody CafeBook.Close target) {
        return book.refresh(owner(request),target);
    }

    /** 한국시간 매분 0초에 일·월 집계를 갱신한다. 자정을 지난 주문은 다음 실행에도 마감할 수 있다. */
    @Scheduled(cron="${cafe.cron:0 * * * * *}",zone="Asia/Seoul")
    public void settle() {
        book.purge();
        book.refresh("",null);
    }
}
