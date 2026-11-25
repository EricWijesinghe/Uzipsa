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
