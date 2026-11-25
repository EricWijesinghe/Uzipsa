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

- 로그인 유지용 토큰(refresh token)은 휴대폰에서는 보안 저장소(Keychain/Keystore), 웹에서는 브라우저 저장소(localStorage)에 둡니다. 웹에서는 페이지에서 실행되는 스크립트가 이 값을 읽을 수 있으므로, 운영 콘솔(`/admin`)은 자기만의 엄격한 CSP로 서비스해야 합니다: `script-src 'self'`, `connect-src 'self'`, `'unsafe-inline'` 없음, 결제사(토스·PortOne) 주소 없음. 가능하면 콘솔을 별도 도메인에서 서비스하고, 서버가 콘솔 refresh token을 `HttpOnly; Secure; SameSite=Strict` 쿠키(`/v1/auth` 범위)로 주도록 바꾸는 것을 권합니다.
- 토큰 갱신과 로그아웃은 탭끼리 잠금(Web Locks)을 걸고 저장된 값을 다시 읽은 뒤 실행합니다. 같은 refresh token을 두 번 보내면 서버가 모든 로그인을 끊기 때문입니다.
- 중요한 직원 작업은 비밀번호를 다시 확인합니다(`X-Step-Up`, 5분, 메모리에만 보관). 2단계 인증은 없습니다.

## 남은 일

`packages/api` 의 `idempotency.ts`·결제 응답 검사(zod, 결제 화면 전에 필요), `realtime.ts`, `query.ts`, 오류 보고, 업데이트·점검 안내, react-hook-form, Playwright, 고객 앱의 `eas.json`·`expo-updates`·`expo-dev-client`·아이콘·스플래시, 그리고 첫 네이티브 실행(안드로이드 에뮬레이터·기기, iOS)이 아직 없습니다. 저작권 문구(`legalCopyright`)의 옛 제품 이름은 소유자 결정을 기다립니다.
