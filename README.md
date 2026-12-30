# SettlementFlow

**주문은 한 건인데 승인이 두 번이라면, 오늘 정산액에 얼마를 더해야 할까?**

주문과 승인·환불 기록을 비교해 차이가 나는 건은 검토 목록에 남기고, 일치한 거래의 순액을 집계합니다. 가상 매장 세 곳에서 발생한 한 달치 주문 100만 건을 대상으로 배치 실패 후 재시작과 중복 집계 방지를 실험한 개인 프로젝트입니다.

**[정산 보류 5만 건 조회하기](https://ryucho7.github.io/orderflow/#sales)** · [주문 재전송 체험](https://ryucho7.github.io/orderflow/#order) · [OrderFlow 소스](https://github.com/Ryucho7/orderflow)

매장과 영업일을 선택한 뒤 보류 사유별로 주문 금액과 결제 기록을 비교해 보세요. 가상 주문 100만 건을 배치로 처리한 집계와 보류 내역을 브라우저에서 조회합니다. 공개 체험 API로 합성 데이터 집계와 보류 내역을 읽고 서버 검증이 어려울 때는 저장된 예시로 표시합니다.

[소스를 따라 읽는 HTML 실습](docs/주문과_결제로_배우는_정산_대사.html) · [판정 SQL](src/main/resources/sql/match.sql) · [배치 코드](src/main/java/io/github/ryucho7/settlement/ClosingJob.java) · [실패 재현 테스트](src/test/java/io/github/ryucho7/settlement/ClosingTest.java)

![전체 매장 정산 대사 화면](docs/정산_대사_화면.png)

## 장부에서 정상인 주문을 외부에도 보내도 될까?

[원전표 대사 실험](src/test/java/io/github/ryucho7/settlement/ReceiptRecoveryTest.java)은 기존 정산 SQL로 정상 판정한 가상 주문 100건에 같은 매장·같은 번호의 원전표를 한 장 더 넣습니다. 원전표가 하나인 99건에서 기존 수락·결과 불명·누락·금액 차이를 제외하면 94건이 남습니다. 모의 수락 후 재조회하면 전송 후보는 0건입니다. 실제 외부 호출은 없습니다.

```powershell
# Docker와 JDK 21로 전표 대사만 실행한다.
.\gradlew.bat test --tests "*ReceiptRecoveryTest" -x installUi -x buildUi
```

## 100만 건을 대조한 결과

2026년 1월 한국 영업일 기준입니다. 아래 수치는 로컬 Docker에서 기본 합성 데이터를 실행해 PostgreSQL 원본, 집계표, API 결과와 대조했습니다. 실거래와 송금은 없습니다.

| 판정 | 건수 | 정산 반영액 |
| --- | ---: | ---: |
| 정상 승인 | 940,000 | 9,400,000,000원 |
| 부분 환불 | 10,000 | 70,000,000원 |
| 전액 취소 | 10,000 | 0원 |
| 보류 | 50,000 | 0원 |
| **전체 대사** | **1,010,000** | **9,470,000,000원** |

- **주문 100만 건과 결제 이벤트 104만 건**을 매장과 주문 ID로 묶습니다. 승인과 환불을 먼저 합산해 주문 금액이 조인 과정에서 늘어나는 문제를 막습니다.
- **주문 없는 결제 1만 건**도 찾아야 해 양쪽 장부를 FULL JOIN으로 비교합니다. 결제 누락, 주문 누락, 중복 승인, 금액 불일치, 초과 환불이 각각 1만 건입니다.
- **같은 순액도 확인합니다.** 10,000원 승인 후 3,000원 환불과 12,000원 승인 후 5,000원 환불은 순액만 보면 같습니다. 승인액과 환불액을 따로 대조해 이 경우도 보류합니다.

## 처리 흐름과 장애 대응

```mermaid
flowchart LR
  S[가상 원본 생성] --> M[주문과 결제 대사]
  M --> R[(건별 판정)]
  R --> P[건수 확인과 마감]
  P --> D[(일별 집계)]
  D --> A[조회 API]
  R --> A
  A --> U[매장별 화면]
  A --> X[보류 목록 XLSX]
```

Java 21 · Spring Boot 3.5 · Spring Batch · PostgreSQL 17 · Flyway · React 19 · TypeScript · Gradle

| 단계 | 트랜잭션과 검증 |
| --- | --- |
| source | 원본 건수와 두 장부를 한 번에 저장합니다. 한 DB에는 고정된 원본 하나만 허용합니다. |
| reconcile | ID 25,000개 구간마다 판정 결과와 마지막 ID를 함께 커밋합니다. 기본 실험에서 41개 구간을 완료했습니다. |
| publish | 건수를 확인하고 일별 집계와 마감 표시를 함께 저장합니다. 그 전까지 조회 API는 503을 반환합니다. |

[통합 테스트](src/test/java/io/github/ryucho7/settlement/ClosingTest.java)는 PostgreSQL에 임시 제약을 걸어 두 번째 구간을 실패시킵니다. 50건만 남고 집계는 공개되지 않는지, 제약 제거 후 남은 두 구간만 실행되는지, 같은 파라미터의 완료된 작업을 거절하는지 확인합니다. 테스트에서는 주문 100건과 주문 없는 결제 1건을 사용합니다.

## 실행

Docker Compose v2와 Node.js 24를 준비합니다. 최초 실행은 컨테이너 이미지와 의존성을 내려받습니다.

```sh
node scripts/demo.mjs up
node scripts/verify.mjs
```

1. [대시보드 열기](http://127.0.0.1:18160)에서 **매장 2 → 1월 2일 → 결제 누락**을 선택합니다. 첫 행의 주문 1번은 결제 내역이 비어 있습니다.
2. 날짜 막대를 누르면 해당 영업일이 선택됩니다. 차트는 한 달 전체를 유지하며 기본으로 하루 평균과의 차이를 표시합니다. 총액 보기로 전환할 수 있습니다.
3. 사유 버튼은 보류 목록만 좁힙니다. 엑셀에는 같은 필터에 해당하는 모든 페이지가 포함됩니다. [조회 API](src/main/java/io/github/ryucho7/settlement/ReportApi.java)는 DB에서 500행씩 읽고 엑셀 작성 시 최근 100행만 메모리에 유지합니다.
4. `node scripts/demo.mjs down`은 컨테이너를 멈추고 볼륨을 보존합니다. 같은 설정으로 다시 시작하면 마감한 원본을 그대로 읽습니다.

로컬 비밀번호는 최초 실행에 생성되는 `.env`에 있습니다. 이 파일은 Git과 이미지에서 제외됩니다. PostgreSQL은 Compose 내부에서만 연결하고 웹 포트는 127.0.0.1로 제한합니다. 로그인 없는 합성 데이터 실습이므로 외부에 공개하지 마세요.

## 소스와 검증

- [시드 주문](src/main/resources/sql/seed.sql) → [가상 승인·환불](src/main/resources/sql/payments.sql) → [판정](src/main/resources/sql/match.sql) → [결과 화면](ui/main.tsx) 순서로 읽습니다. HTML 실습은 저장소를 내려받아 브라우저로 열면 됩니다.
- JDK 21, Node 24, Docker 실행 환경에서 Windows는 `./gradlew.bat clean build`, macOS와 Linux는 `./gradlew clean build`로 타입 검사, UI 빌드, Testcontainers 통합 테스트를 실행합니다. GitHub Actions도 같은 빌드를 사용합니다.
- [기본 규모 검증](scripts/verify.mjs)은 8가지 판정 건수, 금액, 93개 매장·영업일 조합, 보류 목록의 마지막 페이지를 확인합니다. [상태](http://127.0.0.1:18160/actuator/health)와 [Prometheus 지표](http://127.0.0.1:18160/actuator/prometheus)도 조회할 수 있습니다.

## 방문자별 커피 정산

[주문 체험](https://ryucho7.github.io/orderflow/#order)에서 두 잔을 주문한 뒤 같은 페이지에서 **내 정산**을 누르세요. 수수료 3%를 뺀 6,790원을 마감하고 한 잔을 환불하면 재정산에서 차액 −3,395원을 확인할 수 있습니다. 실제 결제나 지급은 일어나지 않습니다.

- [주문 읽기](src/main/java/io/github/ryucho7/settlement/CafeSource.java)에서 OrderFlow 전용 경로를 호출합니다. 방문 키 원문과 DB 계정은 교환하지 않습니다.
- [자동 집계](src/main/java/io/github/ryucho7/settlement/CafeApi.java)는 한국시간 매분 유효한 영수증을 읽고, 나의 정산 조회는 현재 방문만 즉시 반영합니다.
- [마감 기록](src/main/java/io/github/ryucho7/settlement/CafeBook.java)은 주문별 버전으로 관리합니다. 전날의 유효 주문은 자동 마감하고, 환불 후 재정산할 때 직전 마감과의 차이를 기록합니다.
- [체험 테이블](src/main/resources/sql/cafe.sql)은 1월 자료와 분리했습니다. 일·월 통계는 30분간 유효한 주문만 포함합니다. 새로고침은 새 방문으로 처리합니다.
- 내부 인증 설정이 있는 환경에서만 켜집니다. [연동 준비 절차](https://github.com/Ryucho7/orderflow/tree/feature/14-gradle#시드니-실습-환경에-적용한-순서)를 참고하세요. 기본 로컬 환경에서는 기존 1월 배치만 실행합니다.

## 실습 범위

기존 1월 배치는 고정된 한 달의 대사와 정산 대상액 산출까지 다룹니다. 실제 PG 연동, 수수료·세금 계산, 지급, 지연 도착 거래의 재마감은 포함하지 않습니다. FAILED로 기록된 배치는 원인 해결 후 같은 식별 파라미터로 재시작합니다. 강제 종료로 STARTED가 남은 경우는 상태를 확인해야 합니다.

## 마감 목록을 여는 시간

마감된 한 달은 조회해도 누적되지 않습니다. 월 합계는 일별 집계 744행을 읽고 보류 목록은 별도로 20행씩 조회합니다. 기존 매장별 인덱스를 유지하고 영업일·매장·주문 번호 순의 [부분 인덱스](scripts/issue-page-index.sql)를 추가했습니다. 새 DB에서 실습할 때는 마감 후 트랜잭션 밖에서 별도로 적용합니다. 적용이 중단되면 같은 이름의 인덱스가 유효한지 먼저 확인합니다.

시드니 실습 서버에서 [측정 스크립트](scripts/measure_issues.py)를 적용 전후에 실행했습니다. 전체 매장 첫 페이지를 3회 예열한 뒤 동시 3개씩 12번 측정했습니다. 내부 HTTP 응답의 중앙값은 145.79 → 8.50ms, p95는 212.13 → 12.59ms였습니다. 첫 쪽·끝 쪽·빈 쪽·복합 필터·전체 집계의 응답 지문은 각각 일치했습니다. 외부 네트워크와 공개 API 구간은 측정에서 빠지며 깊은 페이지에 같은 개선폭을 보장하지 않습니다.

## AWS 자동 배포

`main`에 앱이나 UI, 빌드 설정을 변경해 푸시하면 [GitHub Actions](.github/workflows/verify.yml)가 테스트를 통과한 JAR을 시드니 EC2에 배포합니다. 새 컨테이너 안의 JAR과 주문·정산 조회가 모두 확인돼야 성공합니다. 정산 DB는 유지하며 마이그레이션 SQL이 달라지면 교체 전에 중단합니다. 공개 체험 API의 합계도 마지막에 검증합니다.

[첫 배포 기록](https://github.com/Ryucho7/settlementflow/actions/runs/52662733401) · [공통 AWS 배포 코드](https://github.com/Ryucho7/orderflow/tree/feature/14-gradle/infra/aws)
