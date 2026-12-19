# gateway-service 로컬 실행

## 실행

Java 21과 Gradle Wrapper로 저장소 루트에서 실행합니다.

```powershell
.\gradlew.bat build
.\gradlew.bat bootRun
```

macOS·Linux에서는 `./gradlew build`, `./gradlew bootRun`을 사용합니다. `bootRun`은 `local` 프로필을 기본으로 켜므로 인자가 필요 없습니다. IntelliJ에서는 위쪽 실행 설정 목록에서 `gateway local`을 골라 실행합니다(`.run/gateway-local.run.xml`, `local` 프로필이 켜져 있음). 메인 클래스 옆 실행 버튼으로 만든 설정에는 프로필이 없어서 `JWT_USER_PUBLIC_KEY_LOCATION`을 찾지 못하고 멈춥니다. 프로필 없이 띄우면 배포 기준 주소를 쓰므로 내 PC에서는 서비스를 찾지 못합니다.

JWT 공개 키는 `src/main/resources/local/`의 `jwt-user-public.pem`(회원 토큰)과 `jwt-admin-public.pem`(관리자 토큰)을 씁니다. 토큰의 iss가 `baroborrow-user`면 user 키로, `baroborrow-admin`이면 admin 키로 확인합니다. user와 admin이 로컬 서명 키를 정하면 해당 파일을 그 공개 키로 바꿔 커밋합니다. 팀원은 pull만 하면 되고 설정은 바꾸지 않습니다. 내 PC에서만 다른 키를 쓰려면 환경 변수 `JWT_USER_PUBLIC_KEY_LOCATION`, `JWT_ADMIN_PUBLIC_KEY_LOCATION`을 줍니다.

| 서비스 | 로컬 포트 | 상태 확인 |
| --- | --- | --- |
| `gateway-service` | 8080 (`SERVER_PORT`로 바꿈) | `GET /actuator/health` |

gateway를 거쳐 서비스까지 닿는지는 `GET /health/<서비스>`로 봅니다(토큰 필요 없음). 예를 들어 `curl http://localhost:8080/health/user`는 user-service의 `/actuator/health`를 그대로 돌려줍니다. 서비스 이름은 `user`, `contract`, `trade`, `notification`, `admin`, `document`, `ai`입니다. 서비스가 꺼져 있거나 주소가 틀리면 503 `UPSTREAM_UNAVAILABLE`이고, IP당 1분에 10번까지 받습니다(가안).

## 넘겨줄 서비스 주소

라우팅 표는 `src/main/resources/application.yaml`에 있습니다. 서비스 주소는 환경 변수로 받고, 없으면 프로필에 따라 아래 기본값을 씁니다.

- 기본(배포): 같은 네임스페이스의 쿠버네티스 Service 이름입니다. Service 이름은 저장소 이름과 같고 포트는 8080입니다(포트는 가안). 파드 여러 개에 나눠 보내는 일은 Service가 합니다.
- `local` 프로필: `src/main/resources/application-local.yaml`의 내 PC 주소입니다. 서비스별 로컬 포트는 가안입니다.

| 환경 변수 | 기본(배포) | `local` 프로필 |
| --- | --- | --- |
| `USER_URL` | `http://user-service:8080` | `http://localhost:8089` |
| `CONTRACT_URL` | `http://contract-service:8080` | `http://localhost:8082` |
| `TRADE_URL` | `http://trade-service:8080` | `http://localhost:8083` |
| `NOTIFICATION_URL` | `http://notification-service:8080` | `http://localhost:8084` |
| `NOTIFICATION_WS_URL` | `ws://notification-service:8080` | `ws://localhost:8084` |
| `ADMIN_URL` | `http://admin-service:8080` | `http://localhost:8085` |
| `DOCUMENT_URL` | `http://document-service:8080` | `http://localhost:8086` |
| `AI_URL` | `http://ai-service:8080` | `http://localhost:8087` |
| `VALKEY_HOST` | 없음 (필수). ElastiCache 주 엔드포인트 | `localhost` (infrastructure 저장소 `local/compose.yaml`) |
| `VALKEY_PORT` | `6379` | `6379` |
| `VALKEY_PASSWORD` | 없음 (필수). ElastiCache auth token, 비밀값으로 주입 | 빈 값 |
| `VALKEY_SSL` | `true` | `false` |
| `ADMIN_WEB_ORIGIN` | 미정. 비어 있으면 어떤 웹 주소도 CORS로 허용하지 않음 | 미정 |
| `JWT_USER_PUBLIC_KEY_LOCATION` | 없음 (필수). user가 토큰 서명에 쓴 키의 공개 키 PEM 위치, 예: `file:/run/secrets/jwt-user-public.pem` | `classpath:local/jwt-user-public.pem` (로컬 전용 공개 키. 짝인 개인 키는 저장소에 없고, user와 로컬 서명 키를 맞추면 바꾼다) |
| `JWT_ADMIN_PUBLIC_KEY_LOCATION` | 없음 (필수). admin이 토큰 서명에 쓴 키의 공개 키 PEM 위치, 예: `file:/run/secrets/jwt-admin-public.pem` | `classpath:local/jwt-admin-public.pem` (로컬 전용 공개 키. 짝인 개인 키는 저장소에 없고, admin과 로컬 서명 키를 맞추면 바꾼다) |

환경 변수 이름은 `.env.example`에 있습니다. 컨테이너 이미지는 저장소에 Dockerfile을 두지 않고 팀 공통 Java 이미지(infrastructure 저장소 `docker/java`)로 만들며, 포트는 기본값 8080입니다.

서비스는 `/api/v1`이 붙은 주소를 그대로 받습니다. 표에 없는 메서드와 경로, `/internal/**`은 서비스로 넘기지 않습니다. 회원 토큰을 실었으면 404, 토큰이 없으면 401입니다. 꺼진 서비스나 응답 제한 시간(기본 10초)을 넘긴 요청은 503 `UPSTREAM_UNAVAILABLE`입니다.

API 명세 오류 코드 탭의 `RATE_LIMITED` 기준에 따라 공개 API는 모두 IP당 1분에 10번, 비밀번호 확인(`POST /api/v1/me/password/verifications`)은 회원당 1분에 10번, 초대 대상 조회(`GET /api/v1/join/invitee`)는 회원당 1분에 20번까지 받고, 넘으면 429 `RATE_LIMITED`입니다(숫자는 가안). 라우트에 `RateLimit=ip,10`처럼 붙이며 라우트마다 따로 셉니다. 세는 곳은 Valkey이고, Valkey가 답하지 않으면 세지 않고 통과시킵니다. IP는 ALB가 `X-Forwarded-For` 맨 끝에 붙인 값을 씁니다.

요청마다 `access` 로거로 한 줄을 남깁니다. 메서드, 경로, 상태, 걸린 시간, traceId, userId만 쓰고, Authorization 헤더와 본문과 쿼리 값은 남기지 않습니다. 경로에 든 아이디(아이디 확인)와 QR 값(QR 스캔)은 `*`로 가립니다.

## 테스트

```powershell
.\gradlew.bat test
```

테스트는 Testcontainers로 Valkey를 띄우므로 Docker가 켜져 있어야 합니다.

- `SpecApiTest`: `src/test/resources/spec-apis.csv`(API 명세서 API 목록과 접근 등급)의 모든 API를 토큰 없음과 토큰 4종으로 불러, 등급대로 통과하거나 막히는지와 통과하면 담당 서비스로 가는지 가짜 서비스로 확인합니다. 명세에 API가 늘거나 바뀌면 이 파일, `application.yaml`, 회원이 아닌 등급이면 `SecurityConfig`를 같이 고칩니다.
- `EdgeTest`: 요청 수 제한(IP, 회원), 관리자 웹 CORS 사전 요청, `/ws` 웹소켓 연결의 토큰 확인과 전달을 확인합니다.
- `AccessLogTest`: 요청 로그 한 줄의 내용과, 토큰, 쿼리 값, 경로의 아이디와 QR 값이 남지 않는지 확인합니다.
- `SessionTest`, `SessionStoreDownTest`: 회원 토큰의 세션을 Valkey와 비교하는 네 경우(같음, 다름, 키 없음, Valkey 장애)를 확인합니다.
- `AuthTest`: 만료되거나 틀린 토큰, 키와 iss와 typ의 짝이 맞지 않는 토큰, 공개 주소의 토큰 무시, 서비스로 넘기는 사용자 헤더를 확인합니다. 테스트 토큰은 실행할 때마다 새 키로 만듭니다.
- `ErrorResponseTest`: gateway가 만드는 404, 503 응답 모양과 traceId 처리를 확인합니다.

## 배포

컨테이너와 배포 설정은 운영 문서에서 합의한 방식으로 관리합니다. 비밀값은 실행 환경에서 주입하고 저장소에는 이름만 기록합니다.
