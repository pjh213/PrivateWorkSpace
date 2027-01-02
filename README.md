# PrivateWorkSpace

개인용 웹 대시보드의 Spring Boot 백엔드입니다. 서버에 등록한 메인 PC 한 대의 상태를 확인하고 Wake-on-LAN 패킷을 전송합니다. 소유자가 Google 계정별로 가입을 승인하고 기능별 권한을 관리합니다.

## 로컬 실행

Java 21과 PostgreSQL 16을 사용합니다. 실행 전 전용 DB와 해당 DB를 소유하는 일반 로그인 계정을 준비합니다. 새 PostgreSQL 인스턴스에서는 관리자 계정으로 아래 명령을 한 번 실행합니다. 비밀번호는 프롬프트에서 입력합니다.

```sh
createuser --pwprompt pws_app
createdb --owner=pws_app privateworkspace
```

`.env.example`의 DB 설정을 참고해 실제 접속 정보를 넣습니다. 앱 시작 시 Flyway가 버전 순서대로 스키마를 생성합니다. 이미 적용한 SQL의 변경은 새 버전의 마이그레이션으로 작성합니다.

기본 테스트는 임시 H2 DB를 사용합니다. 실제 PostgreSQL에서 검증하려면 별도 테스트 DB와 계정을 준비하고 셸 환경변수 `TEST_DB_URL`, `TEST_DB_USERNAME`, `TEST_DB_PASSWORD`를 지정한 뒤 아래 빌드를 실행합니다. 실제 사용자 DB를 테스트 대상으로 사용하지 마세요. Gradle Wrapper를 사용합니다.

```sh
./gradlew clean build
./gradlew bootRun
```

브라우저에서 아래 로그인 주소를 엽니다. Google 설정이 없으면 로그인할 수 없고 보호된 GET 요청은 401을 반환합니다.

## 환경 설정

저장소 루트에 `.env`가 없다면 `.env.example`을 복사합니다. Spring이 실행 디렉터리의 `.env`를 Java properties 형식으로 읽습니다. 같은 이름의 OS 환경변수가 우선합니다. 실제 설정값은 커밋하지 않습니다.

| 변수 | 기본값 | 용도 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | 미지정 시 `local` | 운영 환경에서는 `prod` 지정 |
| `SERVER_ADDRESS` | `127.0.0.1` | 수신 주소 |
| `SERVER_PORT` | `8080` | HTTP 포트 |
| `DB_URL` | `jdbc:postgresql://127.0.0.1:5432/privateworkspace` | 운영 및 개발 DB 주소 |
| `DB_USERNAME` | `pws_app` | 앱 전용 DB 계정 |
| `DB_PASSWORD` | 필수 | 앱 전용 DB 비밀번호 |
| `APP_LOG_LEVEL` | local은 DEBUG, prod는 INFO | 애플리케이션 패키지 로그 수준 |

운영 프로필은 HTTPS용 세션 쿠키를 설정합니다. 운영 시 예시 파일의 DEBUG 값을 제거하거나 INFO로 변경합니다. 다른 호스트의 프록시와 연결할 때는 내부 수신 주소와 접근 제한을 함께 설정합니다. HTTPS와 프록시 접근 제한을 적용하기 전에는 외부에 공개하지 않습니다.

## Google 계정 등록

1. [Google Auth Platform](https://console.cloud.google.com/auth/overview)에서 프로젝트를 선택하거나 새로 만듭니다. Branding에서 앱 이름, 지원 이메일과 연락처를 입력합니다.
2. 개인 계정은 Audience에서 External을 선택하고 Testing 상태에서 본인만 Test users에 추가합니다. 기본 로그인이 요청하는 범위는 `openid` 하나입니다. 캘린더 API 키나 서비스 계정은 필요 없습니다.
3. Clients에서 Web application 유형의 OAuth 클라이언트를 만듭니다. Authorized redirect URIs에 `http://localhost:8080/login/oauth2/code/google`을 정확히 등록합니다. 서버 방식이므로 JavaScript origins는 비워 둡니다.
4. 서버의 비공개 `.env`에 `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`을 입력하고 `GOOGLE_OWNER_SUB`는 비워 둔 채 재시작합니다. 시크릿은 발급 시 안전하게 보관합니다.
5. [Google 로그인](http://localhost:8080/oauth2/authorization/google)을 열어 본인 계정으로 로그인합니다. 최초 403 화면의 `Your Google sub` 뒤에 표시된 고유 ID를 문자열 그대로 `GOOGLE_OWNER_SUB`에 저장하고 재시작합니다. 미설정 상태에서는 각자 자신의 ID만 확인할 수 있고 접근은 거부됩니다. 다른 사람이 보내 준 ID를 등록하지 마세요.
6. 같은 주소에서 다시 로그인해 `/api/auth/me`의 `OWNER` 응답을 확인합니다. 다른 계정은 아래 승인 절차를 따릅니다.

서버가 다른 장비에 있으면 브라우저가 있는 PC에서 `ssh -N -L 8080:127.0.0.1:8080 사용자@서버`로 포워딩하고 위 localhost 주소를 사용합니다. 로그인 시작과 콜백의 호스트를 일치시킵니다. 운영 전환 시 Google과 서버의 `GOOGLE_REDIRECT_URI` 양쪽에 `https://실제호스트/login/oauth2/code/google`을 설정하고 같은 HTTPS 호스트에서 로그인을 시작합니다.

## 세션과 CSRF

세션은 서버 메모리에 저장되며 30분간 활동이 없거나 서버가 재시작하면 만료됩니다. 쿠키는 HttpOnly, SameSite=Lax이며 prod에서는 Secure도 적용됩니다. 로그인 후 같은 출처에서 `GET /api/auth/csrf`로 받은 헤더 이름과 토큰을 POST 요청에 사용합니다. 다시 로그인하면 토큰을 새로 받습니다.

```js
const { data } = await fetch('/api/auth/csrf').then(r => r.json());
const headers = { [data.headerName]: data.token };
// 앱 세션을 종료합니다. Google 계정 자체는 로그아웃하지 않습니다.
await fetch('/api/auth/logout', { method: 'POST', headers });
```

## Nextcloud 회원 자동 생성

1. Nextcloud에 회원 전용 그룹을 만들고 별도의 일반 서비스 계정을 그 그룹의 그룹 관리자로 지정합니다. 서비스 계정과 기존 사용자는 관리 대상 그룹에 넣지 않습니다. 전역 관리 권한을 부여하지 않습니다.
2. 모든 백엔드 인스턴스에 같은 `NEXTCLOUD_URL`, `PWS_CONNECTION_KEY`, `NC_MEMBER_GROUP`, `NC_MANAGER_USER`, `NC_MANAGER_PASSWORD`를 설정합니다. Nextcloud 35에서 계정 생성 시 비밀번호 확인을 요구하므로 전용 서비스 계정의 긴 임의 비밀번호를 관리자 전용 환경 파일로 전달합니다. HTTP 요청 본문이나 Authorization 헤더를 기록하지 않습니다.
3. Flyway V3는 기존 권한을 복사하고 회원에 개별 계정 ID, 할당량, 설정 상태를 추가합니다. 기존 활성 회원의 수동 연결은 유지하며 할당량은 자동 생성된 계정만 관리합니다. CALENDAR 권한이 들어간 DB에 이전 앱을 적용하려면 먼저 해당 권한과 마이그레이션 호환성을 확인합니다.

승인 시 1~10240 GB 정수 한도를 지정합니다. 최초 기본값은 5 GB이며 재승인 시 기존 값을 유지할 수 있습니다. 실제 디스크 용량을 예약하지 않습니다. 계정 ID를 확정한 뒤 같은 회원에 대한 승인 재시도에 사용합니다. 전용 그룹 하나에만 속하는 계정을 관리합니다. 실패하면 그룹과 권한을 확인하고 같은 회원을 다시 승인하세요.

회원은 파일 권한이 있을 때 `GET /api/files/account`의 storage에서 본인 ID와 한도를 확인합니다. 최초 한 번 `POST /api/files/setup`으로 14~128자 비밀번호를 전송합니다. 서버는 Nextcloud에 전달하고 DB에는 설정 여부만 기록합니다. 이후 Login Flow v2로 배정된 ID를 승인합니다. 다른 ID로 승인하면 새 앱 비밀번호 폐기를 시도하고 422를 반환합니다.

회원 차단 시 웹 접근 권한을 회수하고 자동 생성 계정을 비활성화합니다. Nextcloud 장애 시 disablePending을 표시합니다. 외부 접근이 남을 수 있으므로 복구 후 차단을 재시도합니다. 공유 링크는 별도로 확인합니다. 재승인하면 같은 계정을 활성화합니다. 파일 권한만 해제해도 Nextcloud 직접 로그인은 유지됩니다.

## 회원 이름과 Nextcloud 로그인 ID

Flyway V4는 기존 회원의 로그인 ID와 연결을 유지하고 표시 이름 열을 추가합니다. 소유자는 최초 승인 시 `cloudId`에 영문 소문자로 시작하는 3~32자 ID(소문자, 숫자, 밑줄, 하이픈)를 지정할 수 있습니다. 생략하면 임의 ID를 생성합니다. 이미 배정한 ID는 변경할 수 없으며 다른 계정이 사용 중인 ID는 인수하지 않습니다. 계정 생성 응답을 받지 못한 경우 Nextcloud와 회원 목록에서 먼저 생성 여부를 확인합니다.

승인 및 권한 수정 시 `displayName`을 지정하면 회원 목록과 관리 대상 Nextcloud 계정에 반영합니다. 생략하면 기존 이름을 유지합니다. 공유 상대에게 보일 수 있는 이름만 사용합니다. Nextcloud에서 별도로 수정한 이름은 사이트로 역동기화되지 않습니다.

## 회원 승인과 권한

소유자는 서버의 `GOOGLE_OWNER_SUB`로만 지정하며 회원 목록과 변경 대상에서 제외합니다. 일반 사용자는 로그인을 시도하면 `PENDING` 회원으로 등록됩니다. 이때 403 응답의 `error`는 `APPROVAL_PENDING`이고 `data`는 해당 신청의 UUID입니다. 신청자가 보낸 ID를 신뢰할 수 있는 연락 수단으로 확인한 뒤 목록과 대조해 승인합니다. 같은 계정으로 다시 시도해도 ID는 유지됩니다. 이메일이나 Google sub는 목록에 노출하지 않습니다.

| 요청 | 사용 방법 |
| --- | --- |
| `GET /api/admin/users` | 소유자만 회원 ID, 상태, 등록 시각과 권한 조회 |
| `PUT /api/admin/users/{id}/status` | `{"status":"ACTIVE","quotaGb":5,"cloudId":"summer01","displayName":"여름"}` 승인 또는 `{"status":"BLOCKED"}` 차단 |
| `PUT /api/admin/users/{id}/permissions` | `{"permissions":["FILE_READ","CALENDAR"],"quotaGb":10}`로 전체 교체. 빈 배열은 모두 회수 |
| `GET /api/auth/permissions` | 현재 계정에 허용된 기능 코드 조회 |

PUT 요청에도 CSRF 헤더와 `Content-Type: application/json`이 필요합니다. 승인 후 다시 로그인하면 `/api/auth/me`가 `MEMBER`를 반환합니다. 차단 시 권한을 모두 회수하며 재승인하면 기본 권한으로 돌아갑니다. 이미 활성화된 회원의 승인을 반복해도 변경한 권한은 유지됩니다. 대기·차단 상태의 권한 교체는 409입니다.

- 기본 권한은 `FILE_READ`, `FILE_UPLOAD`, `FILE_DELETE`, `CALENDAR`입니다. 외부 링크 생성용 `FILE_SHARE`는 별도 부여합니다. 각 파일 요청에서 활성 상태와 해당 권한을 확인합니다.
- `DEVICE_STATUS`는 목록 및 상태 조회, `DEVICE_WAKE`는 전송만 허용합니다. 기존 세션도 다음 요청에서 변경된 권한과 차단 상태를 확인합니다.
- 소유자 전용 관리 기능은 권한 코드로 부여할 수 없습니다. 새 API는 명시적으로 허용하기 전까지 소유자 전용입니다.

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

## Nextcloud 파일 API

서버 환경 변수 `PWS_CONNECTION_KEY`에 32바이트 난수를 Base64로 인코딩해 설정합니다. 서버에서 한 번 생성하고 두 서비스가 같은 값을 사용합니다. DB와 분리해 보관하며 재시작이나 배포 때 바꾸지 않습니다. 키가 없으면 연결 시작은 503입니다. 키를 잃으면 기존 연결을 복원할 수 없습니다. Flyway V2가 service_connections 테이블을 추가합니다. AES-256-GCM으로 암호화할 때 사용자, 서비스, 연결 버전을 함께 검증합니다. 사이트 세션의 30분 제한은 유지합니다.

서버 환경 변수 `NEXTCLOUD_URL`에 Nextcloud 루트의 HTTPS 주소를 설정합니다. 비워 두면 연결 시작 요청은 503입니다. 프록시에서 `PUT /api/files/upload`만 최대 100 MiB까지 허용하고 업로드 요청과 다운로드 응답의 버퍼링을 끕니다. 계정 비밀번호나 공용 토큰을 설정하지 않습니다.

- 파일 권한이 하나 이상 있는 회원이 POST /api/files/connect로 Login Flow v2를 시작합니다. 브라우저에서 승인한 뒤 POST /api/files/confirm으로 교환합니다. GET /api/files/account로 연결 상태를 확인합니다.
- 앱 비밀번호는 Google 사용자별로 암호화해 저장합니다. 로그아웃 후에도 연결은 유지됩니다. POST /api/files/disconnect는 모든 기기의 연결을 삭제하고 Nextcloud에서 앱 비밀번호 폐기를 시도합니다. 서버 강제 종료나 네트워크 장애 시 Nextcloud 개인 설정의 보안에서 남은 PrivateWorkSpace 세션을 삭제하세요.
- FILE_READ는 GET list 및 download, FILE_UPLOAD는 PUT upload, FILE_DELETE는 POST delete, FILE_SHARE는 POST share에 사용합니다. 경로 기준은 /api/files입니다. 수정 요청에는 CSRF 헤더가 필요합니다.
- `POST /api/files/folder`는 `{"path":"문서/회의"}`처럼 한 단계씩 생성합니다. 조회와 업로드 권한이 필요합니다.
- `POST /api/files/move`는 `{"path":"회의록.txt","destination":"문서/회의/회의록.txt"}`처럼 대상의 최종 이름까지 전달합니다. 같은 폴더 안에서 이름도 변경할 수 있습니다. 조회, 업로드, 삭제 권한이 모두 필요합니다.
- 두 작업은 현재 사용자의 WebDAV 루트에서만 수행합니다. 서버가 Destination URL을 구성하고 Overwrite를 F로 지정합니다. 중복 이름은 409, 빈 경로·상위 경로·자기 하위로의 이동은 400입니다. 목록 응답의 modified는 WebDAV 수정 시각 문자열이며 없으면 null입니다.
- 목록과 다운로드, 업로드 경로는 path 쿼리로 전달합니다. 업로드는 Content-Length가 있는 application/octet-stream이며 중복 이름은 거부합니다. 삭제는 JSON path, 공유는 path와 password를 받습니다. 공유 링크는 읽기 전용이며 7일 후 만료됩니다.
- 개인 웹사이트 권한은 Nextcloud 자체 계정이나 발급된 공유 링크를 변경하지 않습니다. 접근을 완전히 중단하려면 Nextcloud의 계정, 앱 세션, 공유 링크도 점검합니다.

## Google Calendar

- 같은 Google Cloud 프로젝트에서 Google Calendar API를 사용 설정하고 Google Auth Platform의 데이터 액세스에 `https://www.googleapis.com/auth/calendar.events.owned`를 등록합니다. 외부 테스트 중이라면 캘린더를 사용할 각 Google 계정을 테스트 사용자로 추가합니다.
- 기존 웹 클라이언트의 승인된 리디렉션 URI에 `GOOGLE_REDIRECT_URI`와 같은 출처의 `/api/calendar/callback`을 추가합니다. 로컬 기본값은 `http://localhost:8080/api/calendar/callback`입니다. 기존 로그인 콜백은 유지합니다. 프록시는 이 요청을 백엔드로 전달하고 쿼리와 승인 코드를 로그에 남기지 않아야 합니다.
- 기존 Google 로그인은 openid만 요청합니다. 소유자나 CALENDAR 권한이 있는 회원이 별도로 연결할 때 state와 PKCE를 사용하고 승인 계정의 sub를 대조합니다. 최초 연결 시 offline 승인을 받습니다. 액세스 토큰은 세션에, 갱신 토큰은 DB에 암호화해 저장합니다. 일정은 저장하지 않습니다. 외부 테스트 앱은 갱신 토큰이 7일 후 만료될 수 있습니다. 연결 해제 시 모든 기기의 저장된 연결을 삭제합니다. 연결을 해제해도 Google 계정에서 승인한 앱 권한은 남습니다.
- /api/calendar 아래 GET status, POST connect, GET callback, POST disconnect로 연결합니다. GET events?month=YYYY-MM은 한국 시간으로 월과 겹치는 기본 캘린더 일정을 조회합니다. 응답의 next를 page에 전달하면 다음 페이지가 반환됩니다.
- POST events 및 PUT events/{id}는 title, location, start, end, allDay를 받습니다. 날짜는 YYYY-MM-DD, 시각은 한국 기준 ISO 로컬 날짜와 시간입니다. 종일 종료일은 포함합니다. PUT과 DELETE에는 원본 etag를 If-Match로 전달합니다. 변경 요청에는 CSRF 헤더가 필요합니다.
- 409는 변경 충돌, 424는 Google의 접근 거부, 428은 재연결 필요를 의미합니다.

## 서버 자동 점검

소유자 전용 GET /api/admin/health는 `/var/lib/pws-health/report.json`을 읽습니다. 경로는 PWS_HEALTH_REPORT로 설정할 수 있습니다. 파일 누락, 잘못된 형식, 용량 초과는 503으로 처리하며 마지막 결과가 12분을 넘으면 stale을 반환합니다. 점검 기록에 계정명, 파일명, 일정, 요청 경로와 원본 서비스 로그는 포함하지 않습니다.

### 설치

- Proxmox 호스트에서 ops/health/collect.py를 검토 후 /usr/local/sbin/pws-health에 모드 0700으로 설치합니다. pws-health.service 및 pws-health.timer는 /etc/systemd/system에 설치합니다. CI는 수집기를 자동 교체하지 않습니다.
- 호스트 /etc/pws-health.conf에 PWS_HOST, NC_HOST(각각 포트와 프로토콜을 제외한 웹 및 파일 호스트명), USB_UUID(외장 파일시스템의 UUID)를 한 줄씩 설정하고 권한 0600을 적용합니다.
- CT 100, 101, 102를 사용하는 구성입니다. 호스트 root의 SSH 별칭 rocky9, npm 및 등록한 호스트 키가 필요합니다. CT 100에 root 소유 /var/lib/pws-health 디렉터리(0755)를 준비합니다. 읽기 전용 요약은 임시 파일에 쓴 후 원자적으로 교체합니다.
- systemctl daemon-reload 후 systemctl enable --now pws-health.timer 및 systemctl start pws-health로 시작합니다. python3 -B ops/health/test_collect.py로 전송 실패와 상태 변화 기록을 검증할 수 있습니다.

### 장애 확인

1. Proxmox에서 `systemctl list-timers pws-health.timer` 및 `journalctl -u pws-health -n 20`으로 점검 실행과 전송 결과를 확인합니다.
2. `tail -n 3 /var/log/pws-health/$(date -u +%F).jsonl`로 최신 로컬 결과를 확인합니다. 날짜별 파일은 UTC 기준으로 최근 30일을 보관합니다. 점검은 5분 주기이며 웹에는 최근 24시간 최대 288회와 상태 변화 최대 200건을 제공합니다. 전송 장애 시 로컬 기록은 유지하고 다음 성공 시 다시 계산합니다.
3. 12분을 넘긴 수집 공백, SSD 사용률 85% 이상, 인증서 14일 이하, Nextcloud 정기 작업 20분 이상 지연을 확인합니다. 서비스 오류 수는 특정 systemd 유닛에서 최근 5분간 ERROR 등 지정 문구와 일치하는 줄 수입니다. 독립적인 장애 건수나 전체 서버 오류 수와 다를 수 있습니다.
4. 웹이 열리지 않을 때는 호스트의 로컬 로그에서 CT, 프록시, API, DB 순서로 확인합니다. Proxmox 자체가 꺼지면 점검도 중지됩니다. 원격 전원 제어나 자동 복구 동작은 실행하지 않습니다.

## 대시보드 요약

각 카드는 독립적으로 조회합니다. Google과 Nextcloud는 로그인한 사용자의 저장된 연결을 사용하며 연결이 없거나 만료되면 428을 반환합니다.

- GET /api/calendar/today는 소유자와 CALENDAR 권한이 있는 회원이 자신의 일정만 조회합니다. 한국 시간 자정부터 다음 날 자정까지 걸치는 Google 기본 캘린더의 첫 페이지(최대 250건)에서 종일 및 진행 중·예정 일정을 우선해 최대 3개 표시합니다. 모두 끝났으면 마지막 3개를 반환합니다. more가 참이면 캘린더에서 나머지 일정을 확인합니다.
- GET /api/files/recent는 FILE_READ 권한이 필요합니다. 로그인한 Nextcloud 계정의 최근 파일 API에서 폴더를 제외하고 수정 시각 기준 최신 3개의 이름, 상대 경로, 수정 시각(ms)을 반환합니다. Nextcloud 35의 files 앱 API를 사용합니다.
- GET /api/admin/health/summary는 소유자만 호출할 수 있습니다. 상태 보고서 검증 후 최신 점검 결과와 지연 여부만 반환합니다.
