# 앱 화면 무선 업데이트 (OTA) / Over-the-air screen updates

화면·문구 같은 앱의 JavaScript 부분은 스토어 심사 없이 우리 서버에서 보낼 수 있어요. 새 네이티브 기능(모듈, SDK, 권한, 아이콘)은 여전히 스토어 빌드가 필요해요. 만드는 법과 올리는 법은 `backend-java/docs/app-updates.md` 에 있어요. 이 문서는 사장님이 한 번 넣어야 하는 값과, 이미 깔린 앱에 업데이트가 닿는지를 적어요.
Screens and copy (the app's JavaScript) can be sent from our own server without a store review. New native parts (modules, SDK, permissions, icons) still need a store build. How an update is made and published: `backend-java/docs/app-updates.md`. This page lists the values the owner enters once, and whether updates reach the apps already installed.

## 1. 지금 깔린 3.0.0 앱에도 닿아요 / Installed 3.0.0 apps can receive updates

| | Android 3.0.0 | iOS 3.0.0 |
|---|---|---|
| 업데이트 주소 / Update URL | `https://uzipsa.co.kr/v1/app-updates/manifest` | 같음 / same |
| 서명 인증서 / Signing certificate | CN=Uzipsa, SHA-256 `FC:97:DC:C7:82:F2:B6:2D:39:44:E1:7F:04:05:EE:C3:0F:4A:35:2D:3E:26:60:70:21:D9:CE:4C:D5:19:B3:EB`, 2036-11-29 까지 / valid to 2036-11-29 | 같음 / same |
| 런타임 버전 / Runtime version | `2336cae77fe513e1c685583c8267e851c6f4fca0` | `564fd62de61e74c4c1c218c6112c73ff616c1e49` |
| 확인 방법 / How checked | Play 에 올린 AAB 안의 `AndroidManifest.xml`, `assets/app.config`, `assets/fingerprint` 를 읽음 / read from the uploaded AAB | 같은 EAS 프로젝트·같은 인증서 변수로 빌드됨. 스토어 빌드는 주소·인증서 없이는 만들어지지 않아요 (`app.config.ts` `updatesConfig`). IPA 자체는 열어 보지 않았어요 / built from the same EAS project and certificate variables; a store build cannot be made without them. The IPA itself was not opened |

그래서 3.0.0 을 위해 스토어 빌드를 새로 낼 필요는 없어요. 막혀 있는 건 GitHub `store` 환경의 값 3개뿐이에요 (아래 3항).
So no new store build is needed for 3.0.0. What blocks the `app-update` workflow is only three values in the GitHub `store` environment (section 3).

3.1.0 스토어 빌드도 같은 주소와 인증서를 넣어요: `app.config.ts` 의 `updatesConfig` 가 스토어 빌드에서 `EXPO_PUBLIC_API_BASE` 와 `UPDATES_CERT` 가 없으면 빌드를 멈춰요. EAS 변수 `EXPO_PUBLIC_API_BASE`, `UPDATES_CERT`, `UPDATES_CERT_FILE` 은 3.0.0 때 그대로 두세요.
The 3.1.0 store build carries the same URL and certificate: `updatesConfig` in `app.config.ts` stops a store build without `EXPO_PUBLIC_API_BASE` and `UPDATES_CERT`. Leave the EAS variables `EXPO_PUBLIC_API_BASE`, `UPDATES_CERT` and `UPDATES_CERT_FILE` as they were for 3.0.0.

## 2. 인증서와 개인 키 / The certificate and its private key

- 공개 인증서: 2026-11-29 iOS 준비 때 한 번 만든 `certificate.pem` (전달 폴더 `ios/ota/certificate.pem`). 공개 파일이라 보여 줘도 돼요. 저장소에는 없어요 (설치마다 달라요).
  Public certificate: the `certificate.pem` made once during the 2026-11-29 iOS setup (delivery folder `ios/ota/certificate.pem`). It is public; it is not in git (each install has its own).
- 개인 키: 같은 날 만든 `private-key.pem`. 사장님이 앱 서명 키(업로드 키스토어)와 함께 보관해요. 개발자 PC나 저장소에 두지 않아요. 깔린 앱은 이 키로 서명된 업데이트만 받아요.
  Private key: the `private-key.pem` made the same day. The owner keeps it with the app upload keystore, never on a developer PC or in git. Installed apps accept only updates signed with this key.
- **새 키를 만들지 마세요.** 새 키로 서명하면 3.0.0 과 3.1.0 앱이 업데이트를 거절해요. 키를 잃어버리면 그 앱들은 스토어 업데이트로만 바꿀 수 있어요 (5항).
  **Never make a new pair.** Apps built with this certificate refuse anything signed by another key. If the key is lost, those apps can only change through a store update (section 5).

## 3. 사장님이 한 번 넣는 값 / What the owner enters once

GitHub 저장소 → Settings → Environments → `store`:
GitHub repository → Settings → Environments → `store`:

| 이름 / Name | 종류 / Kind | 값 / Value |
|---|---|---|
| `API_BASE` | Environment variable | `https://uzipsa.co.kr` (앱이 빌드된 주소, 끝에 / 없이 / the address the store build was made with, no trailing /) |
| `UPDATES_CERT_PEM` | Environment variable | `certificate.pem` 파일 전체 (`-----BEGIN CERTIFICATE-----` 부터 `-----END CERTIFICATE-----` 까지) / the whole file |
| `UPDATES_PRIVATE_KEY` | **Environment secret** | `private-key.pem` 파일 전체 / the whole file |

- 개인 키는 꼭 **secret** 으로 넣어요. variable 은 저장소를 볼 수 있는 사람 누구나 읽어요. variable 로 넣으면 워크플로가 멈추고, 그 키는 새는 것으로 보고 5항대로 바꿔야 해요.
  The private key goes in as a **secret** only. Variables are readable by anyone who can read the repository; the workflow refuses to run when it finds one, and that key must then be treated as leaked (section 5).
- 넣은 뒤 Actions → `app-update` → Run workflow 를 돌리면 첫 단계가 값을 확인해요. 빠졌거나 틀린 값은 이름과 넣을 곳을 하나씩 알려 줘요. 통과하면 요약에 인증서 SHA-256 이 나와요. 1항의 `FC:97:…:B3:EB` 와 같아야 해요.
  Then Actions → `app-update` → Run workflow: the first step checks the values and names each missing or wrong one and where it goes. When it passes, the run summary shows the certificate's SHA-256; it must equal `FC:97:…:B3:EB` from section 1.
- `API_BASE` 는 `store-apps` 워크플로도 같은 값으로 써요. `API_BASE` is shared with `store-apps`, same value.

## 4. 업데이트 보내기 / Sending an update

1. `app-update` 를 플랫폼마다 한 번씩 돌려요. `runtime_version` 은 그 스토어 빌드의 값이에요 (3.0.0 은 1항 표, 3.1.0 은 EAS 빌드 페이지). 채널은 `default` (스토어 앱은 채널을 보내지 않아요).
   Run `app-update` once per platform. `runtime_version` is that store build's (3.0.0: the table in section 1; 3.1.0: its EAS build page). Channel `default` (store apps send none).
2. 산출물 `update-<platform>.zip` 을 `backend-java/docs/app-updates.md` 순서대로 올리고 게시해요. 문제가 있으면 되돌리기로 앱이 스토어 빌드 화면으로 돌아가요.
   Upload and publish the artifact `update-<platform>.zip` as in `backend-java/docs/app-updates.md`. Rollback sends apps back to their store build's screens.
3. **주의:** 앱은 런타임 버전만 보고 업데이트를 받아요. 워크플로는 실행한 커밋의 JavaScript 를 그대로 보내요. 3.0.0 앱에 보낼 때는 3.0.0 에 없는 네이티브 모듈을 쓰는 화면이 들어가면 안 돼요. 3.1.0 이 나온 뒤에는 3.1.0 런타임으로 보내는 게 안전해요.
   **Caution:** apps take an update by runtime version alone, and the workflow sends the JavaScript of the commit it runs on. An update for 3.0.0 apps must not use a native module 3.0.0 lacks. Once 3.1.0 is out, target its runtime.
4. 3.2.0 스토어 빌드에는 실시간 블러와 Liquid Glass(`expo-blur`, `expo-glass-effect`)가 들어가서 런타임 버전이 3.1.0 과 달라요. 3.1.0 앱에 보내는 업데이트는 계속 1항 표의 런타임으로 보내고, 3.2.0 앱에는 3.2.0 EAS 빌드 페이지의 런타임으로 따로 보내요.
   The 3.2.0 store build adds live blur and Liquid Glass (`expo-blur`, `expo-glass-effect`), so its runtime version differs from 3.1.0's. Updates for 3.1.0 apps keep targeting the runtimes in the section 1 table; 3.2.0 apps get their own run with the runtime from the 3.2.0 EAS build page.

## 5. 키를 잃어버렸거나 샜을 때 / If the key is lost or leaked

1. `store` 의 `UPDATES_PRIVATE_KEY` 를 지우고 (샌 경우) 그 키로는 더 보내지 않아요. Delete `UPDATES_PRIVATE_KEY` from `store` (if leaked) and send nothing more with it.
2. 사장님 PC 에서 새 쌍을 만들어요 (개발자가 대신 만들지 않아요). The owner makes a new pair on their own PC (the developer does not):
   ```sh
   openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/CN=Uzipsa" -keyout private-key.pem -out certificate.pem
   ```
3. EAS 변수 `UPDATES_CERT_FILE` 을 새 `certificate.pem` 으로 바꾸고 새 스토어 빌드를 내요. 새 빌드부터 새 키로 업데이트를 받아요. 이전 빌드는 스토어 업데이트로만 바뀌어요.
   Replace the EAS variable `UPDATES_CERT_FILE` with the new `certificate.pem` and ship a new store build; only builds from then on accept the new key, older ones change through the store only.
4. 3항의 `UPDATES_CERT_PEM` 과 `UPDATES_PRIVATE_KEY` 도 새 쌍으로 바꿔요. Replace `UPDATES_CERT_PEM` and `UPDATES_PRIVATE_KEY` from section 3 with the new pair.
