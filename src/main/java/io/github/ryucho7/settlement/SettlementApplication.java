package io.github.ryucho7.settlement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 합성 데이터 전용 대사 배치와 읽기 전용 조회 화면을 실행한다. */
@SpringBootApplication
public class SettlementApplication {
    /** 서버 기동 시 배치 실행 여부는 demo.auto로 선택한다. */
    public static void main(String[] args) {
        SpringApplication.run(SettlementApplication.class, args);
    }
}
