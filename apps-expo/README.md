# 우집사 앱 (Expo)

고객 앱(iOS·Android)과 운영 콘솔(웹)을 Expo + TypeScript + React Native 로 만든 코드입니다.

```
apps/customer    고객 앱 (Expo Router)
apps/console     운영 콘솔 (Expo 웹, /admin 에서 서비스)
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
- 토큰 갱신과 로그아웃은 탭끼리 잠금(Web Locks)을 걸고 저장된 값을 다시 읽은 뒤 실행합니다. 같은 refresh token을 두 번 보내면 서버가 모든 로그인을 끊기 때문입니다.
- 중요한 직원 작업은 비밀번호를 다시 확인합니다(`X-Step-Up`, 5분, 메모리에만 보관). 2단계 인증은 없습니다.

## 서버 연결 (버전 1)

- `packages/api/src/customer.ts`, `console.ts`: 버전 1 화면이 쓰는 서버 호출 전부(상담 신청, 채팅, 결제 요청, 쿠폰, 토스 결제 시작·확인, 예약·취소, 후기, 계정, 주소, 쿠폰, 공지·FAQ, 콘솔의 상담함·예약 일정·서비스 가격·배너·쿠폰 발급·직원·내 계정·설정과 P1 화면). 각 호출의 주소와 본문은 `test/endpoints.test.ts` 표로 고정돼 있습니다.
- 금액이 들어 있는 응답(예약, 쿠폰 적용 결과, 결제 시작, 결제 확인, 취소 미리보기, 결제 요청 카드)은 zod로 검사합니다. 서버 응답 형식이 바뀌면 틀린 금액 대신 `bad_response` 오류가 납니다.
- 결제·예약·취소·후기 같은 요청에는 `Idempotency-Key`를 붙이고, 응답을 받지 못해 다시 보낼 때는 같은 키를 씁니다.
- `realtime.ts`(실시간 연결, 끊기면 다시 연결하고 `resync`), `query.ts`(이벤트가 오면 화면 데이터를 새로 불러오기).
- `packages/domain/src/v1.ts`: 상태 이름(상담 중·결제 요청·결제 완료·서비스 완료·취소), 결제 기한 48시간, 동시 요청 3건, 방문 시간 7~20시, 자동 닫힘·자동 완료 표시, 결제 요청 입력 검사.

## 고객 앱 화면 (버전 1)

- 로그인(전화번호·동의, 60초 후 재전송), 홈(전체/PICK, 배너, 추천 서비스, 진행 중인 요청 카드, 알림), 서비스 목록·상세(예상 금액), 이사·입주 선택과 질문으로 계산, 주소 선택·추가, 희망 날짜/시간, 준비물, 상담 신청 확인창, 접수 완료.
- 상담 목록·채팅방(글, 사진, 결제 요청 카드, 만료·취소 안내), 쿠폰 선택 → 결제 금액 확인 → 결제 수단 → 서버의 토스 결제창(`/pay/toss.html`, WebView). 카드사 앱 이동은 `src/paylinks.ts`, iOS 목록은 `app.config.ts`의 `PAY_APP_SCHEMES`, 안드로이드는 `plugins/pay-queries.js`. 결제 확인이 늦으면 휴대폰에 남겨 두고 다음 실행 때 다시 확인합니다(`src/pending.ts`).
- 내 예약(달력은 결제한 예약만), 요청 상태, 예약 상세, 취소(미리보기·수수료), 후기, 더보기(계정, 동의, 주소, 쿠폰, 결제 내역, 공지·팁·FAQ·약관, 상담하기, 테마, 사업자 정보, 내 데이터, 탈퇴).
- 결제는 채팅의 결제 요청 카드에서만 시작합니다(DODA 화면 명세 c15).

## 남은 일

업데이트·점검 안내, react-hook-form, Playwright, 푸시 알림, 사진 크기 줄이기(2048px), 앱 평점 요청, 실제 토스 결제 왕복 확인(기기), 고객 앱의 `eas.json`·`expo-updates`·`expo-dev-client`·아이콘·스플래시, 그리고 첫 네이티브 실행(안드로이드 에뮬레이터·기기, iOS)이 아직 없습니다. 저작권 문구(`legalCopyright`)의 옛 제품 이름은 소유자 결정을 기다립니다.
