# 우집사 앱 (Expo)

고객 앱(iOS·Android)과 운영 콘솔(웹)을 Expo + TypeScript + React Native 로 만든 코드입니다.

```
apps/customer    고객 앱 (Expo Router)
apps/console     운영 콘솔 (Expo 웹, /admin 에서 서비스; APP_VARIANT=staff|admin 으로 상담·관리 앱, docs/store/console-apps.md)
packages/api     서버 연결: OpenAPI 타입, 로그인 토큰, 자동 재로그인
packages/domain  가격 계산, 전화번호 등 화면과 무관한 규칙
packages/i18n    한국어/영어 문구 (ARB 파일에서 생성)
packages/ui      색, 글자, 버튼 등 화면 부품과 아이콘
```

## 실행

```
npm install
EXPO_PUBLIC_API_BASE=http://localhost:8080 npm start --workspace @uzipsa/customer
EXPO_PUBLIC_API_BASE=http://localhost:8080 npm start --workspace @uzipsa/console
```

## 확인

```
npm run typecheck
npm run lint
npm test
npm run build:customer   # expo export --platform web
npm run build:console
```

## 생성 파일

- `npm run gen:api` — `packages/api/openapi.json` 에서 `packages/api/src/gen/openapi.d.ts` 생성. 서버 API가 바뀌면 openapi.json 을 새로 복사한 뒤 실행합니다.
- `npm run i18n` — `packages/i18n/arb/` 의 ARB 파일에서 `packages/i18n/src/locales/{ko,en}.json` 생성. 버전 1에 새로 필요한 문구는 `arb/v1-extra.{ko,en}.json` 에 넣습니다.
- `npm run icons -- <아이콘 폴더>` — 아이콘 그림을 `packages/ui/assets/icons` 로 복사하고 `packages/ui/src/icons.ts` 생성.

`--check` 를 붙이면 생성 결과가 저장된 파일과 다를 때 실패합니다 (CI 용).

## 보안

- 로그인 유지용 토큰(refresh token)은 휴대폰에서는 보안 저장소(Keychain/Keystore), 웹에서는 브라우저 저장소(localStorage)에 기존 Flutter 콘솔과 같은 형식(`FlutterSecureStorage`, AES-GCM)으로 둡니다. 그래서 콘솔을 새 버전으로 바꾸거나 서버를 이전 버전으로 되돌려도 직원은 다시 로그인하지 않아도 됩니다. 암호화 키도 같은 곳에 있으므로 보호 수단은 아닙니다. 웹에서는 페이지에서 실행되는 스크립트가 이 값을 읽을 수 있으므로, 운영 콘솔(`/admin`)은 자기만의 엄격한 CSP로 서비스해야 합니다: `script-src 'self'`, `connect-src 'self'`, `'unsafe-inline'` 없음, 결제사(토스·PortOne) 주소 없음. 가능하면 콘솔을 별도 도메인에서 서비스하고, 서버가 콘솔 refresh token을 `HttpOnly; Secure; SameSite=Strict` 쿠키(`/v1/auth` 범위)로 주도록 바꾸는 것을 권합니다.
- 고객 웹(`/app`)과 운영 콘솔(`/admin`)이 같은 서버 주소(origin)에서 서비스되면 같은 브라우저 저장소와 같은 `FlutterSecureStorage` 키를 함께 씁니다. 그러면 공개된 고객 웹 화면에 스크립트가 끼어드는 문제가 하나만 생겨도 직원·소유자의 refresh token(`console.refresh`)을 읽을 수 있습니다. 운영할 때는 콘솔을 별도 하위 도메인(예: `admin.example.co.kr`)에서 서비스하세요. 같은 주소를 써야 한다면 `/app`과 `/admin`에 각각 엄격한 CSP를 따로 주고, 위의 HttpOnly 쿠키 방식으로 옮기기 전까지 이 위험이 남는다는 것을 인수인계 문서에 적어 두세요. 지금 웹 이미지(`deploy/web.Dockerfile`)는 콘솔을 `/admin`에서 서비스하고, `deploy/Caddyfile`이 `/admin`에만 따로 엄격한 CSP(`script-src 'self'`, `connect-src 'self'`)를 줍니다. 고객 웹 `/app`(Flutter)과 이전 Flutter 콘솔 `/admin-legacy`는 같은 주소에서 앱용 CSP를 받으므로 위의 위험은 남아 있습니다.
- 보안 연결(https)이 아닌 주소(예: 사내망 IP의 http)에서는 브라우저가 WebCrypto를 막아 로그인 정보를 보관할 수 없습니다. 그때 콘솔과 고객 웹은 로그인 화면 대신 "https 주소로 접속해 주세요" 안내를 보여줍니다.
- 토큰 갱신과 로그아웃은 탭끼리 잠금(Web Locks)을 걸고 저장된 값을 다시 읽은 뒤 실행합니다. 같은 refresh token을 두 번 보내면 서버가 모든 로그인을 끊기 때문입니다.
- 중요한 직원 작업은 비밀번호를 다시 확인합니다(`X-Step-Up`, 5분, 메모리에만 보관). 2단계 인증은 없습니다.

## 서버 연결 (버전 1)

- `packages/api/src/customer.ts`, `console.ts`: 버전 1 화면이 쓰는 서버 호출 전부(상담 신청, 채팅, 결제 요청, 쿠폰, 토스 결제 시작·확인, 예약·취소, 후기, 계정, 주소, 쿠폰, 공지·FAQ, 콘솔의 상담함·예약 일정·서비스 가격·배너·쿠폰 발급·직원·내 계정·설정과 P1 화면). 각 호출의 주소와 본문은 `test/endpoints.test.ts` 표로 고정돼 있습니다.
- 금액이 들어 있는 응답(예약, 쿠폰 적용 결과, 결제 시작, 결제 확인, 취소 미리보기, 결제 요청 카드)은 zod로 검사합니다. 서버 응답 형식이 바뀌면 틀린 금액 대신 `bad_response` 오류가 납니다.
- 결제·예약·취소·후기 같은 요청에는 `Idempotency-Key`를 붙이고, 응답을 받지 못해 다시 보낼 때는 같은 키를 씁니다.
- `realtime.ts`(실시간 연결, 끊기면 다시 연결하고 `resync`), `query.ts`(이벤트가 오면 화면 데이터를 새로 불러오기).
- `packages/domain/src/v1.ts`: 상태 이름(상담 중·결제 요청·결제 완료·서비스 완료·취소), 결제 기한(서버가 보낸 `pay_due_at`, 다시 보낸 카드도 처음 기한 유지), 동시 요청 3건, 방문 시간 7~20시(오늘이면 지난 시각 제외), 자동 닫힘·자동 완료 표시, 결제 후 취소·환불된 카드는 취소로 표시, 결제 요청 입력 검사.

## 고객 앱 화면 (버전 1)

- 로그인(전화번호·동의, 60초 후 재전송), 홈(전체/PICK, 배너, 추천 서비스, 진행 중인 요청 카드, 알림), 서비스 목록·상세(예상 금액), 이사·입주 선택과 질문으로 계산, 주소 선택·추가, 희망 날짜/시간, 준비물, 상담 신청 확인창, 접수 완료.
- 상담 목록·채팅방(글, 사진, 결제 요청 카드, 만료·취소 안내), 쿠폰 선택 → 결제 금액 확인 → 결제 수단 → 서버의 토스 결제창(`/pay/toss.html`, WebView). 카드사 앱 이동은 `src/paylinks.ts`, iOS 목록은 `app.config.ts`의 `PAY_APP_SCHEMES`, 안드로이드는 `plugins/pay-queries.js`. 결제창에 들어가기 전(웹) 또는 결제창을 떠날 때(앱) 결제 건을 휴대폰에 남겨 두고, 결제 확인 화면은 남겨 둔 결제 건에만 동작합니다. 외부 링크(`uzipsa://pay/…`, 다른 결제 번호)는 무시합니다. 확인이 늦으면 다음 실행 때 다시 확인하고, 서버가 결제 실패·만료·없음이라고 답할 때만 지웁니다(`src/pending.ts`). 쿠폰으로 결제 금액이 0원이면 `POST /bookings/{id}/deposit`으로 서버가 확정해야 결제 완료를 보여줍니다. 결제창에서 앱 자신의 링크, 파일, 전화·문자 링크는 열지 않습니다. 결제창을 닫을 때는 한 번 묻습니다.
- 고객 웹은 `/app` 아래에서 서비스합니다(`app.config.ts`의 `experiments.baseUrl`). `npm run check:web`이 두 웹 빌드의 스크립트 주소(`/app/_expo`, `/admin/_expo`)를 확인합니다.
- 시작할 때 `/config`의 최소 버전(`app_versions.customer.min_app_version`)보다 낮으면 스토어 업데이트 화면, 점검 중이면 점검 화면을 보여줍니다. 화면 오류와 처리되지 않은 오류는 `/client-errors`로 보냅니다(`src/gates.tsx`). 콘솔 설정의 대표 색(버튼 색)과 한 줄 소개는 `/brand`에서 읽어 앱에 바로 반영합니다.
- 채팅방은 위로 올리면 이전 메시지를 불러오고, 결제 요청 중인 예약은 결제 요청 카드가 나올 때까지 이전 메시지를 자동으로 불러옵니다.
- 사진은 올리기 전에 JPEG(긴 변 2048px)로 다시 저장해 위치 정보(EXIF)를 지우고 HEIC를 바꿉니다(`src/photo.ts`). 탈퇴할 때는 푸시 토큰을 먼저 끊고 남은 결제 건을 지웁니다.
- 내 예약(달력은 결제한 예약만), 요청 상태, 예약 상세, 취소(미리보기·수수료), 후기, 더보기(계정, 동의, 주소, 쿠폰, 결제 내역, 공지·팁·FAQ·약관, 상담하기, 테마, 사업자 정보, 내 데이터, 탈퇴).
- 결제는 채팅의 결제 요청 카드에서만 시작합니다(DODA 화면 명세 c15).

## 남은 일

react-hook-form, Playwright, 앱 평점 요청, 실제 토스 결제 왕복 확인(기기), 고객 앱의 `eas.json`·`expo-updates`·`expo-dev-client`·아이콘·스플래시, 그리고 첫 네이티브 실행(안드로이드 에뮬레이터·기기, iOS)이 아직 없습니다. 첫 안드로이드 기기 확인 때 1.6.x 앱 데이터에서 `pay.pending` 한 항목만 망가뜨려(값 일부 변경) 업데이트해도 로그인이 유지되는지 확인하세요(`LegacySessionModule.kt`는 읽지 못하는 항목 하나만 건너뜁니다). 서버 쪽 남은 일: 탈퇴하거나 refresh 토큰 묶음이 끊긴 회원의 푸시 토큰을 서버가 지우고 보내지 않기. 저작권 문구(`legalCopyright`)의 옛 제품 이름은 소유자 결정을 기다립니다.
