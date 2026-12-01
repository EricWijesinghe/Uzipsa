# 콘솔 앱 (상담 앱 · 관리 앱) / Console apps (desk app, admin app)

웹 콘솔과 같은 코드(`apps-expo/apps/console`)에서 앱 두 개를 만들어요 (plan §5, M5.1). 스토어 제출은 아직 하지 않아요.
One codebase (`apps-expo/apps/console`) builds two store apps besides the web console (plan §5, M5.1). Nothing is submitted yet.

| 빌드 / Build | `APP_VARIANT` | 앱 ID / App id | 플랫폼 / Platforms | 배포 / Distribution | 들어 있는 화면 / Sections |
|---|---|---|---|---|---|
| 웹 콘솔 / web console | `web` (기본 / default) | — | web (`/admin/` on `WORK_HOST`) | 서버가 내줘요 / served by the API | 상담원 + 관리자 화면 / staff + admin screens |
| 개발자 콘솔 / developer console | `developer` | — | web (`/dev/` on `DEV_HOST`; 자체 시험 전까지는 서비스·직원용 주소에도 / also the main and work hosts until the self-test) | 서버가 내줘요 / served by the API | 전부 / all |
| 상담 앱 / desk app | `staff` | `kr.co.uzipsa.console` | iOS, Android | 공개 스토어, 로그인 필요 / public stores, login wall | 상담원 화면 / staff screens |
| 관리 앱 / admin app | `admin` | `kr.co.uzipsa.admin` | Android | **Managed Google Play 비공개 앱** (DODA 조직만) / private app for DODA's organisation | 상담원 + 관리자 화면 / staff + admin screens |

개발자 화면(기능 스위치, 심사용 로그인)은 개발자 콘솔(`/dev/`)에만 있고 어떤 앱에도 웹 콘솔(`/admin/`)에도 들어가지 않아요. Developer sections ship only in the developer console, in no app and not in `/admin/`.

## 1. 어떻게 나뉘나 / How the variants are cut

- `app.config.ts` 가 `APP_VARIANT` 로 앱 ID, 플랫폼, 이름, associated domains 를 정해요. `web` 은 지금 웹 콘솔 설정 그대로예요.
- `metro.config.js` + `variants.js`: 빼는 폴더(`src/sections/admin`, `src/sections/dev`)의 파일은 `src/stubs/<같은 경로>` 로 바뀌어요. 대체 파일이 없으면 빌드가 실패해요. 브라우저 전용 모듈(`src/files.ts`: 파일 선택, CSV 저장)은 폰에서 `src/stubs/web/files.ts` 로 바뀌고 "웹 콘솔에서 써 주세요" 오류를 내요.
- CI (`java-expo` → `console-native-bundles`): staff·admin 번들을 만들고 `scripts/check-console-bundles.mjs` 가 표식 `__ADMIN_ONLY__`, `__DEV_ONLY__` 과 개발자 전용 경로(`packages/api/src/developer.ts`: 기능 스위치 변경, 팀 앱 심사 로그인, 콘솔 앱 서명 키)를 찾아요. staff 번들에 관리자 표식이나 개발자 것, admin·웹(`/admin/`) 번들에 개발자 것이 있으면 실패해요. 개발자(`/dev/`) 번들에는 전부 있어야 해요 (빌드에서 살아남는다는 확인). 상담원 경로도 `/v1/admin/` 아래라서 그 접두어 자체는 막을 수 없어요.
- 같은 CI 의 `team-android-apk`, `ios-prebuild` 가 상담 앱(`APP_VARIANT=staff`)도 prebuild 하고 컴파일해요 (패스키 모듈, associated domains).
- 상담 앱에 관리자가 로그인하면 상담원 화면만 보여요. 권한은 언제나 서버가 다시 확인해요.

- `app.config.ts` picks id, platforms, names and associated domains from `APP_VARIANT`; `web` is the served console unchanged.
- `metro.config.js` + `variants.js`: files in a left-out folder resolve to `src/stubs/<same path>`; a missing stand-in fails the build. Browser-only modules (`src/files.ts`) resolve to `src/stubs/web/files.ts` on phones and answer "use the web console".
- CI bundles every variant and fails on a marker that must not be there (see above): the web (`/admin/`) bundle carries no developer code, the developer (`/dev/`) bundle carries everything. An admin signing in to the desk app sees staff screens; the server checks every call anyway.

## 2. 패스키 / Passkeys

앱은 `EXPO_PUBLIC_API_BASE` 의 work 호스트(https 만)에 묶여요. iOS 는 `webcredentials:<work 호스트>`, Android 는 Digital Asset Links 로 묶어요. 서버가 두 파일을 내줘요:

- `https://<work 호스트>/.well-known/apple-app-site-association` → `webcredentials.apps` 에 `<Team ID>.kr.co.uzipsa.console`
- `https://<work 호스트>/.well-known/assetlinks.json` → 두 앱마다 `delegate_permission/common.get_login_creds`

이 두 항목과 Android 앱 서명으로 만든 패스키 응답(`android:apk-key-hash:…`)은 **기능 스위치 `native_passkeys` 가 켜졌을 때만** 서버가 내주고 받아요 (기본 꺼짐). 지문은 **시스템 상태 → 개발자 설정 → 콘솔 앱 서명 키** 에서만 와요 (Play **앱 서명 키** 만, 최대 4개). 고객·파트너 앱의 앱 링크 지문이나 업로드 키는 콘솔 패스키에 쓰이지 않아요: 그 키가 새도 관리자·개발자 패스키에 서명할 수 없게요.

iOS 주의: iOS 앱의 패스키 응답은 웹과 같은 `https://<work 호스트>` 출처라서 서버는 스위치와 상관없이 받아요. 스위치를 끄면 Apple 파일에서 앱이 빠지지만, Apple CDN 이 그 파일을 며칠 캐시하므로 그동안은 iOS 앱 로그인이 계속될 수 있어요. 급히 막아야 하면 그 사람의 패스키를 지우거나 인증 초기화를 해요.

등록: Android **관리 앱** 은 앱에서 바로 패스키를 추가할 수 있어요 (내 계정 → 로그인 보안). 상담 앱에는 내 계정 화면이 없어서 패스키 추가와 복구 코드 로그인은 웹 콘솔에서 해요 (복구 코드를 앱에 넣으면 "웹 콘솔에서 써 주세요" 라고 안내하고 코드를 쓰지 않아요). iOS 는 공개 키를 주지 않아서 앱이 "웹 콘솔에서 추가해 주세요" 라고 안내해요. 같은 work 호스트의 웹 콘솔(사파리)에서 만든 패스키로 앱에서 로그인돼요. 패스키는 지금처럼 개발자와 관리자만 가질 수 있어요.

The apps are tied to the https work host in `EXPO_PUBLIC_API_BASE`. The server names them in both well-known files, and accepts Android app-signed assertions, only while the `native_passkeys` switch is on (off by default). The Android fingerprints come only from the developer settings' **console app signing keys** (Play app-signing keys, at most 4), never from the customer and partner app-links list or an upload key, so a leaked key of another app cannot sign admin or developer passkeys. iOS caveat: the iOS app's assertions carry the same `https://<host>` origin as the web, so the server accepts them whatever the switch says; switching off drops the app from the Apple file, but Apple's CDN caches it for days. To stop one person at once, remove their passkeys or reset their sign-in factors. The Android **admin app** adds passkeys in the app (내 계정); the desk app has no 내 계정, so adding a passkey and signing in with a recovery code happen in the web console (the desk app refuses a recovery code without spending it). iOS hands over no public key, so the app sends the user to the web console, whose passkey then works in the app. Passkeys stay developer and admin only.

## 3. 빌드 / Builds (EAS, `apps-expo/apps/console/eas.json`)

| 프로필 / Profile | 결과 / Output |
|---|---|
| `staff-preview`, `admin-preview` | 내부 배포 APK (iOS 기기 빌드) / internal APK and iOS device build |
| `staff-production` | 스토어용 AAB + iOS 빌드 / store AAB and iOS build |
| `admin-production` | Managed Google Play 비공개 앱용 AAB / AAB for the private app |

EAS 환경 변수: `EXPO_PUBLIC_API_BASE` = `https://<work 호스트>` (preview, production 모두), `EAS_PROJECT_ID` (앱마다 EAS 프로젝트 하나: `uzipsa-console`, `uzipsa-admin`). 버전 번호는 EAS 가 올려요 (`appVersionSource: remote`).
EAS variables: `EXPO_PUBLIC_API_BASE` (https work host) and one EAS project per app. Build numbers come from EAS.

## 4. Managed Google Play 비공개 앱 (관리 앱) / Managed Google Play private app (admin app)

1. **DODA (소유자)**: 회사 Google 계정으로 Managed Google Play 에 가입해요 (Android Enterprise: play.google.com/work, 또는 Google Workspace 관리 콘솔 → 기기 → 모바일). **조직 ID** 를 적어 둬요 (Managed Google Play → 관리자 설정).
2. **DODA**: Play Console (고객 앱과 같은 개발자 계정) 에서 앱 만들기 → 이름 "우집사 관리", 패키지 `kr.co.uzipsa.admin`. **첫 출시 전에** 설정 → 고급 설정 → **Managed Google Play** → 1번의 조직 ID 추가. 이렇게 하면 그 조직만 보는 비공개 앱이 돼요 (한 번 비공개면 공개로 못 바꿔요).
3. **개발자**: `admin-production` 빌드 → Play Console 내부 테스트 트랙에 AAB 업로드 (초안). 앱 무결성 화면의 **앱 서명 키** SHA-256 지문(업로드 키 말고)을 **시스템 상태 → 개발자 설정 → 콘솔 앱 서명 키** 에 더해요.
4. **DODA**: 관리자 폰을 회사 계정(업무 프로필)으로 등록하고, 관리 Play 스토어에서 "우집사 관리" 를 승인·배포해요.
5. **개발자**: `assetlinks.json` 확인 → 시스템 상태 → 개발자 설정 → **앱 패스키** 켜기.

1. DODA enrols the company in Managed Google Play and notes the organisation ID.
2. DODA creates `kr.co.uzipsa.admin` in Play Console and, before the first release, adds the organisation ID under Advanced settings → Managed Google Play (private for good).
3. The developer uploads the `admin-production` AAB to the internal track and adds the app-signing key's SHA-256 fingerprint (not the upload key) to the developer settings' console app signing keys.
4. DODA enrols the admins' phones (work profile) and approves the app in managed Play.
5. The developer checks `assetlinks.json` and turns on **앱 패스키** in the developer settings.

## 5. 상담 앱 (iOS · Android) / Desk app

- Apple: App ID `kr.co.uzipsa.console` 에 **Associated Domains** 켜기, App Store Connect 앱 만들기. Team ID 는 고객 앱과 같아요 (`283BFNU8GR`, 앱 링크에 이미 있음).
- Google: Play Console 에 `kr.co.uzipsa.console` 앱 만들기 (공개). Play **앱 서명 키** 지문을 콘솔 앱 서명 키에 더해요.
- 심사용 데모 계정, 개인정보 라벨, 앱 안 계정 삭제는 제출 전에 따로 준비해요 (plan §5).
- Apple: enable Associated Domains on the App ID; Google: a public app; add its Play app-signing fingerprint to the console app signing keys. Demo account, privacy label and in-app account deletion are prepared before any submission.
