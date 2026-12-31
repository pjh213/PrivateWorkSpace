# PrivateWorkSpace

개인용 웹 대시보드의 Spring Boot 백엔드입니다. 현재 공통 설정과 MVC 응답 규칙을 제공합니다. 기기 제어와 로그인은 후속 작업입니다.

## 로컬 실행

Java 21을 설치하고 저장소 루트에서 실행합니다. Gradle Wrapper를 사용합니다.

```sh
./gradlew clean build
./gradlew bootRun
```

기본 주소는 `http://127.0.0.1:8080`입니다. 아직 루트 화면이 없어 `/` 요청은 404를 반환합니다.

## 환경 설정

필요하면 저장소 루트에 `.env.example`을 `.env`로 복사합니다. Spring이 실행 디렉터리의 `.env`를 Java properties 형식으로 읽습니다. 같은 이름의 OS 환경변수가 우선합니다. 실제 설정값은 커밋하지 않습니다.

| 변수 | 기본값 | 용도 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | 미지정 시 `local` | 운영 환경에서는 `prod` 지정 |
| `SERVER_ADDRESS` | `127.0.0.1` | 수신 주소 |
| `SERVER_PORT` | `8080` | HTTP 포트 |
| `APP_LOG_LEVEL` | local은 DEBUG, prod는 INFO | 애플리케이션 패키지 로그 수준 |

운영 프로필은 HTTPS용 세션 쿠키를 설정합니다. 운영 시 예시 파일의 DEBUG 값을 제거하거나 INFO로 변경합니다. 다른 호스트의 프록시와 연결할 때는 내부 수신 주소와 접근 제한을 함께 설정합니다. 인증을 구축하기 전에는 외부에 공개하지 않습니다.

## API 응답

컨트롤러에서 JSON 본문이 있는 성공 응답은 `ApiResponse.ok(data)`로 반환합니다. MVC 예외 처리기는 HTTP 상태 코드를 유지하고 오류 코드만 응답에 담습니다.

```json
{"success":true,"data":{"name":"PC"}}
```

```json
{"success":false,"error":"BAD_REQUEST"}
```

기능 코드는 `com.pjh213.privateworkspace` 아래에 기능별로 구성하고 여러 기능이 함께 쓰는 코드는 `global`에 둡니다.

## 기여 흐름

1. 이슈에 목표와 완료 조건을 기록합니다.
2. 최신 `develop`에서 `<유형>/<이슈번호>-<설명>` 브랜치를 만듭니다. 예시는 `chore/1-backend-setup`입니다.
3. 커밋은 `유형: 변경 요약 (#이슈번호)` 형식을 사용합니다. 기능은 `feat`, 수정은 `fix`, 설정은 `chore`, 문서는 `docs`로 구분합니다.
4. `./gradlew clean build`를 실행하고 이슈와 검증 결과를 적어 `develop`으로 PR을 보냅니다.
