# develop 자동 배포

PR은 검증만 실행한다. develop에 직접 push하거나 머지하면 검증 후 공개 GitHub 사전 릴리스에 실행 JAR을 올린다. 빌드 결과에 비밀값을 포함하지 않는다. develop 쓰기 권한은 운영 배포 권한이므로 리뷰와 필수 검사 verify를 권장한다.

서버가 5분마다 최신 SHA를 조회하고 같은 SHA의 성공한 CI 실행 번호 및 시도 번호로 릴리스를 선택한다. GitHub API의 SHA-256과 크기를 대조하고 전환 전에 최신 SHA를 다시 확인한다. GitHub Actions 성공은 게시까지를 의미한다. 배포 결과는 서버에서 별도로 확인한다.

## 설치 및 확인

Python 3.9 이상과 curl, systemd가 필요하다. 운영자가 검토한 배포 도구만 직접 설치한다. 저장소 변경으로 서버의 배포 도구는 자동 교체되지 않는다.

두 Spring 서비스가 deploy.py의 LIVE 경로를 사용해야 한다. 운영 서버의 build/libs 경로에서 Gradle clean이나 빌드를 실행하지 않는다. 두 서비스 재시작 중 잠시 접속이 끊기며 세션이 만료될 수 있다. Flyway 변경은 이전 앱과 호환되도록 준비한다. DB 변경은 자동으로 되돌리지 않는다.

```sh
python3 ops/test_deploy.py
install -m 755 ops/deploy.py /usr/local/sbin/pws-deploy
install -m 644 ops/pws-deploy.* /etc/systemd/system/
install -d -m 700 /var/lib/pws-deploy
# 최초 1회 현재 운영 중인 전체 커밋 SHA를 /var/lib/pws-deploy/current에 기록한다.
systemctl daemon-reload
systemctl enable --now pws-deploy.timer
systemctl start pws-deploy
journalctl -u pws-deploy -n 20
cat /var/lib/pws-deploy/current
```

두 서비스의 비로그인 사용자 조회가 401을 반환해야 한다. 실패 시 이전 파일로 복구하고 해당 SHA를 차단한다. 서비스가 전환 중 중단되면 다음 실행에서 복구한다. 원인을 해결한 뒤 새 커밋을 배포하거나 타이머를 중지하고 failed 파일을 확인 후 제거해 재시도한다. 긴급 중단은 `systemctl stop pws-deploy.timer`로 예약을 멈추고 진행 중인 작업을 확인한다. 정상 배포를 되돌릴 때는 develop에 revert PR을 머지한다.

## 파일 목록 미리보기
GET /api/files/preview는 파일 조회 권한과 로그인한 사용자의 Nextcloud 연결을 확인하고 Nextcloud의 /index.php/core/preview.png를 호출한다. 응답은 512 KiB 이하의 JPEG, PNG, GIF, WebP만 허용하며 별도 저장하지 않는다. Nextcloud에서 생성한 썸네일은 Nextcloud 자체 캐시 정책을 따른다.

영상 미리보기를 쓰려면 Nextcloud 서버에 FFmpeg와 FFprobe가 필요하다. 기존 enabledPreviewProviders 항목을 유지하고 OC\\Preview\\Movie를 추가한다. preview_ffmpeg_path와 preview_ffprobe_path에는 로컬 파일과 파이프 입력만 허용하고 실행 시간을 제한하는 실행 경로를 지정한다. 운영 설정은 도구별 20초, 디코딩 스레드 2개다. 미지원 형식이거나 생성에 실패하면 웹에서 유형 아이콘을 표시한다.
