# PrivateWorkSpace

개인용 웹 대시보드의 Spring Boot 백엔드입니다. 서버에 등록한 메인 PC 한 대의 상태를 확인하고 Wake-on-LAN 패킷을 전송합니다. Google 계정 한 개만 서버 세션으로 접근할 수 있습니다.

## 로컬 실행

Java 21을 설치하고 저장소 루트에서 실행합니다. Gradle Wrapper를 사용합니다.

```sh
./gradlew clean build
./gradlew bootRun
```

브라우저에서 아래 로그인 주소를 엽니다. Google 설정이 없으면 로그인할 수 없고 보호된 GET 요청은 401을 반환합니다.

## 환경 설정

필요하면 저장소 루트에 `.env.example`을 `.env`로 복사합니다. Spring이 실행 디렉터리의 `.env`를 Java properties 형식으로 읽습니다. 같은 이름의 OS 환경변수가 우선합니다. 실제 설정값은 커밋하지 않습니다.

| 변수 | 기본값 | 용도 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | 미지정 시 `local` | 운영 환경에서는 `prod` 지정 |
| `SERVER_ADDRESS` | `127.0.0.1` | 수신 주소 |
| `SERVER_PORT` | `8080` | HTTP 포트 |
| `APP_LOG_LEVEL` | local은 DEBUG, prod는 INFO | 애플리케이션 패키지 로그 수준 |

운영 프로필은 HTTPS용 세션 쿠키를 설정합니다. 운영 시 예시 파일의 DEBUG 값을 제거하거나 INFO로 변경합니다. 다른 호스트의 프록시와 연결할 때는 내부 수신 주소와 접근 제한을 함께 설정합니다. HTTPS와 프록시 접근 제한을 적용하기 전에는 외부에 공개하지 않습니다.

## Google 계정 등록

1. [Google Auth Platform](https://console.cloud.google.com/auth/overview)에서 프로젝트를 선택하거나 새로 만듭니다. Branding에서 앱 이름, 지원 이메일과 연락처를 입력합니다.
2. 개인 계정은 Audience에서 External을 선택하고 Testing 상태에서 본인만 Test users에 추가합니다. 앱이 요청하는 범위는 `openid` 하나입니다. 캘린더 API 키나 서비스 계정은 필요 없습니다.
3. Clients에서 Web application 유형의 OAuth 클라이언트를 만듭니다. Authorized redirect URIs에 `http://localhost:8080/login/oauth2/code/google`을 정확히 등록합니다. 서버 방식이므로 JavaScript origins는 비워 둡니다.
4. 서버의 비공개 `.env`에 `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`을 입력하고 `GOOGLE_OWNER_SUB`는 비워 둔 채 재시작합니다. 시크릿은 발급 시 안전하게 보관합니다.
5. [Google 로그인](http://localhost:8080/oauth2/authorization/google)을 열어 본인 계정으로 로그인합니다. 최초 403 화면의 `Your Google sub` 뒤에 표시된 고유 ID를 문자열 그대로 `GOOGLE_OWNER_SUB`에 저장하고 재시작합니다. 미설정 상태에서는 각자 자신의 ID만 확인할 수 있고 접근은 거부됩니다. 다른 사람이 보내 준 ID를 등록하지 마세요.
6. 같은 주소에서 다시 로그인해 `/api/auth/me`의 `OWNER` 응답을 확인합니다. 등록한 ID와 다른 계정은 403으로 거부됩니다.

서버가 다른 장비에 있으면 브라우저가 있는 PC에서 `ssh -N -L 8080:127.0.0.1:8080 사용자@서버`로 포워딩하고 위 localhost 주소를 사용합니다. 로그인 시작과 콜백의 호스트를 일치시킵니다. 운영 전환 시 Google과 서버의 `GOOGLE_REDIRECT_URI` 양쪽에 `https://실제호스트/login/oauth2/code/google`을 설정하고 같은 HTTPS 호스트에서 로그인을 시작합니다.

## 세션과 CSRF

세션은 서버 메모리에 저장되며 30분간 활동이 없거나 서버가 재시작하면 만료됩니다. 쿠키는 HttpOnly, SameSite=Lax이며 prod에서는 Secure도 적용됩니다. 로그인 후 같은 출처에서 `GET /api/auth/csrf`로 받은 헤더 이름과 토큰을 POST 요청에 사용합니다. 다시 로그인하면 토큰을 새로 받습니다.

```js
const { data } = await fetch('/api/auth/csrf').then(r => r.json());
const headers = { [data.headerName]: data.token };
// 앱 세션을 종료합니다. Google 계정 자체는 로그아웃하지 않습니다.
await fetch('/api/auth/logout', { method: 'POST', headers });
```

## Wake-on-LAN

기본값은 등록 기기 없음입니다. `.env`에 `WOL_MAC`을 지정하고 앱을 재시작하면 ID가 `main`인 기기가 등록됩니다. 콜론 또는 하이픈으로 구분한 6바이트 유니캐스트 주소를 사용합니다. 실제 값은 저장소에 올리지 않습니다.

| 요청 | 성공 시 data |
| --- | --- |
| `GET /api/devices` | ID와 이름만 담은 목록 |
| `GET /api/devices/main/status` | `ONLINE` 또는 `UNKNOWN` |
| `POST /api/devices/main/wake` | `PACKET_SENT` |

상태 확인은 선택 사항입니다. 대상 PC에서 이미 열려 있는 서비스의 내부 주소와 TCP 포트를 `WOL_HOST`, `WOL_PORT`에 함께 지정합니다. 연결 제한 시간은 1초이며, 설정이 없거나 연결하지 못하면 전원 상태를 단정할 수 없어 `UNKNOWN`을 반환합니다. DHCP를 쓴다면 대상 PC의 주소를 예약하세요.

로그인 후 브라우저에서 실행하는 예시입니다. 마지막 요청은 실제 패킷을 전송합니다.

```js
const { data: csrf } = await fetch('/api/auth/csrf').then(r => r.json());
await fetch('/api/devices/main/wake', {
  method: 'POST',
  headers: { [csrf.headerName]: csrf.token, 'X-Wake-Request': 'true' }
});
```

깨우기 요청은 서버 설정에 등록된 MAC으로만 102바이트 매직 패킷을 만들어 로컬 네트워크에 브로드캐스트합니다(UDP 255.255.255.255:9). `PACKET_SENT`는 운영체제가 전송을 수락했다는 뜻입니다. 부팅 여부는 이후 상태 조회로 확인합니다.

- 확인 헤더 누락 또는 값 오류는 400, 미등록 기기는 404입니다.
- 성공 후 같은 앱 프로세스에서 30초 내 재요청하면 429입니다. 재시작 시 제한이 초기화됩니다.
- UDP 송신 실패는 503이며 바로 재시도할 수 있습니다.
- 세션 또는 CSRF 토큰이 유효하지 않은 POST 요청은 403으로 차단됩니다.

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
