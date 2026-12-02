# Slipstream

휴대폰과 PC 사이에서 파일을 전송하는 작은 Java 21 애플리케이션입니다. 휴대폰에는 별도 앱이 필요하지 않습니다. 로컬 네트워크에서 양방향 전송을 지원하며, PC에서 휴대폰으로 인터넷을 통한 파일 공유도 지원합니다.

## 기능

- HTTPS로 동작하는 로컬 파일 업로드 서버 (휴대폰 → PC)
- LAN 파일 다운로드 (PC → 휴대폰)
- Cloudflare Quick Tunnel을 통한 인터넷 파일 다운로드 (PC → 휴대폰)
- 공유별 256비트 임의 토큰, 15분 만료 및 수동 종료
- 접속 토큰이 포함된 QR 코드
- 여러 로컬 IPv4 주소를 고르는 드롭다운과 선택 즉시 갱신되는 QR 코드
- 다운로드 폴더 열기 및 서버 종료 버튼
- 파일명 정리, 임의 접두사 추가, 파일당 최대 2 GiB 제한

## 요구 사항

- JDK 21 이상 (가상 스레드를 사용합니다)
- 로컬 네트워크에서 사용할 PKCS#12 (`.p12`) 키스토어
- 인터넷 공유 시에만 `cloudflared` 실행 파일 필요

## HTTPS 인증서 만들기

아래 예시는 현재 PC의 LAN IP가 `192.168.0.10`인 경우입니다. `ip:` 값은 실제로 QR 코드에서 사용할 모든 로컬 IP로 바꾸거나 추가하세요.

```powershell
keytool -genkeypair `
  -alias slipstream `
  -keyalg EC `
  -groupname secp256r1 `
  -storetype PKCS12 `
  -keystore keystore.p12 `
  -storepass "change-this-password" `
  -keypass "change-this-password" `
  -dname "CN=Slipstream" `
  -ext "SAN=ip:192.168.0.10"
```

`keystore.p12`는 `.gitignore`에 포함되어 있으므로 저장소에 커밋되지 않습니다. 자체 서명 인증서라면 휴대폰에서 인증서를 신뢰하지 않은 상태에서는 브라우저 경고가 표시됩니다. 인증서의 SAN에 접속 IP가 없을 때도 이름 불일치 경고가 발생합니다.

## 실행

`.env.example`을 복사해 로컬 `.env` 파일을 만들고 키스토어 정보를 입력합니다. `.env`는 Git에서 제외됩니다.

```powershell
Copy-Item .env.example .env
```

```dotenv
SLIPSTREAM_KEYSTORE=keystore.p12
SLIPSTREAM_KEYSTORE_PASSWORD=change-this-password
```

Gradle의 `application.run` 작업은 이 두 값을 자동으로 환경 변수로 주입합니다.

```powershell
.\gradlew.bat run
```

IntelliJ IDEA에서는 Gradle 창의 `Tasks > application > run`을 실행하면 됩니다.

실행하면 제어 창에 사용 가능한 로컬 HTTPS 주소와 QR 코드가 표시됩니다.

1. 휴대폰과 서버 PC를 같은 네트워크에 연결합니다.
2. 드롭다운에서 사용할 PC의 로컬 IP를 선택합니다.
3. QR 코드를 스캔한 뒤, 휴대폰 브라우저의 인증서 경고를 처리합니다.
4. 웹 페이지에서 파일을 선택하거나 끌어다 놓고 업로드합니다.
5. 받은 파일은 프로젝트 루트의 `downloads/` 폴더에서 확인합니다.

## PC → 휴대폰 (LAN)

1. PC와 휴대폰을 같은 네트워크에 연결하고 제어 창에서 올바른 LAN 주소를 선택합니다.
2. **Send to Phone (LAN)** 버튼을 누르고 파일 하나를 선택합니다.
3. 새 창의 QR 코드를 스캔하거나 Copy Link로 주소를 전달합니다.
4. 브라우저에서 파일을 다운로드합니다. 기존 LAN HTTPS 인증서 신뢰 설정이 필요합니다.
5. 다운로드가 완료되면 Stop Sharing을 누릅니다.

## PC → 휴대폰 (Internet)

1. [cloudflared](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/)를 설치하고 PATH에 추가합니다. 또는 .env에 실행 파일 경로를 지정합니다.

   ```dotenv
   SLIPSTREAM_CLOUDFLARED=C:/tools/cloudflared.exe
   ```

2. Slipstream을 기존처럼 실행하고 **Send to Phone (Internet)** 버튼을 누릅니다.
3. 공유할 파일 하나를 선택합니다. 임시 HTTPS 주소가 만들어지면 QR 코드 또는 Copy Link로 주소를 전달합니다.
4. 휴대폰이 모바일 데이터나 다른 Wi-Fi를 사용하는 상태에서도 해당 URL로 다운로드할 수 있습니다.
5. PC 프로그램과 인터넷 연결을 유지하고, 완료 후 Stop Sharing을 누릅니다.

포트 포워딩이나 고정 공인 IP가 필요하지 않습니다. 인터넷 공유는 별도의 루프백 HTTP 서버만 터널에 연결하므로 기존 업로드 API는 노출되지 않습니다. Quick Tunnel은 외부 서비스에 의존하며 가용성 및 전송 크기/시간 제한이 있을 수 있습니다. 공개 HTTPS는 Cloudflare에서 종료됩니다(종단 간 암호화 아님). 기밀 파일에는 사용하지 마세요. Cloudflare Quick Tunnel은 기존 cloudflared 설정 파일과 충돌할 수 있습니다.

현재 공유는 파일 한 개씩이며 15분 후 또는 공유 창을 닫으면 만료됩니다. 파일을 전송 중 수정하지 마세요. 이어받기(Range)는 지원하지 않습니다.

## 테스트

```powershell
.\gradlew.bat check
```

check는 ShareSessionSmokeTest를 실행하여 파일 내용, 한글 파일명, HEAD 요청, 잘못된 토큰, 경로 불일치, POST 차단, 공유 취소 및 빈 파일을 검증합니다. 실제 HTTPS/휴대폰 및 cloudflared 연결은 별도로 확인해야 합니다.

## 보안 메모

- QR URL에는 실행할 때마다 새로 생성되는 접근 토큰이 들어 있습니다. 이 URL을 신뢰할 수 없는 사람과 공유하지 마세요.
- 기존 업로드 서버의 포트(8787)는 인터넷에 직접 노출하지 마세요.
- 공유 링크를 아는 사람은 만료 전 다운로드할 수 있습니다. 링크는 일회용이 아니며 공유 완료 후 직접 종료할 수 있습니다.
- 인터넷 공유는 선택된 파일만 제공하고 디렉터리 목록이나 업로드 API를 제공하지 않습니다.
- HTTPS를 쓰더라도 자체 서명 인증서는 신뢰 체인을 제공하지 않습니다. 실사용 환경에서는 신뢰할 수 있는 인증서를 사용하세요.

## 프로젝트 구성

```text
src/main/java/me/yuhan8954/slipstream/
├── Slipstream.java              # HTTPS 서버 및 업로드 처리
├── SlipstreamControlWindow.java # 주소/QR/서버 제어 UI
├── ShareController.java         # 파일 선택, 공유 창 및 공유 수명 관리
├── ShareSession.java            # 파일 다운로드와 격리된 인터넷 터널
└── QrPopupViewer.java           # QR 이미지 생성 도우미
```
