# gateway-service 로컬 실행

## 실행

Java 21과 Gradle Wrapper로 저장소 루트에서 실행합니다.

```powershell
.\gradlew.bat build
.\gradlew.bat bootRun
```

macOS·Linux에서는 `./gradlew build`, `./gradlew bootRun`을 사용합니다.

| 서비스 | 로컬 포트 | 상태 확인 |
| --- | --- | --- |
| `gateway-service` | 8080 (`SERVER_PORT`로 바꿈) | `GET /actuator/health` |

## 넘겨줄 서비스 주소

라우팅 표는 `src/main/resources/application.yaml`에 있습니다. 서비스 주소는 환경 변수로 받고, 없으면 아래 로컬 기본값을 씁니다.

| 환경 변수 | 로컬 기본값 |
| --- | --- |
| `USER_URL` | `http://localhost:8081` |
| `CONTRACT_URL` | `http://localhost:8082` |
| `TRADE_URL` | `http://localhost:8083` |
| `NOTIFICATION_URL` | `http://localhost:8084` |
| `NOTIFICATION_WS_URL` | `ws://localhost:8084` |
| `ADMIN_URL` | `http://localhost:8085` |
| `DOCUMENT_URL` | `http://localhost:8086` |
| `AI_URL` | `http://localhost:8087` |
| `JWT_PUBLIC_KEY_LOCATION` | 없음 (필수). user가 토큰 서명에 쓴 키의 공개 키 PEM 위치, 예: `file:./jwt-public.pem` |

환경 변수 이름은 `.env.example`에 있습니다. 컨테이너 이미지는 저장소에 Dockerfile을 두지 않고 팀 공통 Java 이미지(infrastructure 저장소 `docker/java`)로 만들며, 포트는 기본값 8080입니다.

서비스는 `/api/v1`이 붙은 주소를 그대로 받습니다. 표에 없는 메서드와 경로, `/internal/**`은 서비스로 넘기지 않습니다. 회원 토큰을 실었으면 404, 토큰이 없으면 401입니다. 꺼진 서비스나 응답 제한 시간(기본 10초)을 넘긴 요청은 503 `UPSTREAM_UNAVAILABLE`입니다.

## 테스트

```powershell
.\gradlew.bat test
```

- `SpecApiTest`: `src/test/resources/spec-apis.csv`(API 명세서 API 목록과 접근 등급)의 모든 API를 토큰 없음과 토큰 4종으로 불러, 등급대로 통과하거나 막히는지와 통과하면 담당 서비스로 가는지 가짜 서비스로 확인합니다. 명세에 API가 늘거나 바뀌면 이 파일, `application.yaml`, 회원이 아닌 등급이면 `SecurityConfig`를 같이 고칩니다.
- `AuthTest`: 만료되거나 틀린 토큰, 공개 주소의 토큰 무시, 서비스로 넘기는 사용자 헤더를 확인합니다. 테스트 토큰은 실행할 때마다 새 키로 만듭니다.
- `ErrorResponseTest`: gateway가 만드는 404, 503 응답 모양과 traceId 처리를 확인합니다.

## 배포

컨테이너와 배포 설정은 운영 문서에서 합의한 방식으로 관리합니다. 비밀값은 실행 환경에서 주입하고 저장소에는 이름만 기록합니다.
