package io.github.ryucho7.settlement;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** 내부 전용 네트워크의 고정된 주문 앱에서만 체험 주문을 가져온다. */
@Component
@ConditionalOnProperty(name="cafe.link.token")
public class CafeSource {
    private final String token;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public CafeSource(@Value("${cafe.link.token}") String token, ObjectMapper mapper) {
        if (!token.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("내부 연동 설정 확인");
        this.token=token;
        this.mapper=mapper;
    }

    /** 만료 시각은 UTC 기준 밀리초다. 브라우저가 가격이나 거래 일자를 지정하지 않는다. */
    public record Sale(String owner, UUID id, int cups, int refunded, long expires) {}

    /** 실패한 응답을 빈 주문 목록으로 바꾸면 정상 자료까지 사라지므로 503으로 구분한다. */
    public List<Sale> read(String owner) {
        var request=HttpRequest.newBuilder(URI.create("http://cafe-orders:8080/api/v1/playground/feed"))
                .timeout(Duration.ofSeconds(2)).header("X-Cafe-Link",token);
        if (!owner.isEmpty()) request.header("X-Cafe-Scope",owner);
        try {
            var response=client.send(request.GET().build(),HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode()==200 && response.body().length<=1500000) {
                List<Sale> rows=mapper.readValue(response.body(),new TypeReference<List<Sale>>() {});
                if (rows!=null && rows.size()<=(owner.isEmpty()?5000:20) &&
                        rows.stream().allMatch(r->r!=null && r.owner()!=null && r.id()!=null &&
                                (owner.isEmpty() || owner.equals(r.owner())))) return rows;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException unavailable) {
            // 원문에 방문자 정보가 포함될 수 있어 로그나 오류 응답에 남기지 않는다.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
