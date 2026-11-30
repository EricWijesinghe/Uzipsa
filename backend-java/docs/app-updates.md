# OTA app updates (M1.5)

The customer app asks `GET /v1/app-updates/manifest` on every launch and on return to the foreground (expo-updates
protocol v1, `apps-expo/apps/customer/app.config.ts` `updatesConfig`, `src/ota.ts`). The server answers per platform,
runtime version and channel (`expo-channel-name`; none sent = `default`):

| Newest served update there | App runs | Answer |
|---|---|---|
| none, or only staged ones | anything | 204: keep what it runs |
| live | another bundle | the signed manifest (multipart `manifest` part, `expo-signature`) |
| live | that update | 204 |
| rolled back | that update or an older OTA one | the signed `rollBackToEmbedded` directive: back to the store build's bundle |
| rolled back | its embedded bundle | 204 |

Assets come from `GET /v1/app-updates/assets/<sha256 base64url>`. Tables: `app_updates`, `app_update_assets`
(migration 9150). The server never holds the signing key: CI signs, the server checks shape and asset hashes and
serves the signed text byte for byte, and the app checks the signature against the certificate it was built with.

## Making an update (CI only)

1. One time, in the GitHub environment `store`: variable `UPDATES_CERT_PEM` = the certificate the store build carries
   (`UPDATES_CERT`), secret `UPDATES_PRIVATE_KEY` = its private key. The workflow stops if they do not match.
2. Actions → **app-update** → Run workflow, once per platform: platform, channel, and the runtime version of the store
   build on that platform, copied from its EAS build page (required; CI does not compute it, its app config differs
   from the EAS build's and a wrong value means apps silently get no update). The artifact `app-update` holds
   `update-<platform>.zip`. A JS-only change keeps the runtime version; a native change (new module, SDK, permissions)
   needs a store build, and its new runtime version.

## Publishing (developer, password step-up for each call)

```sh
API=https://<admin host>
TOKEN=$(curl -fsS "$API/v1/auth/staff/login" -H 'content-type: application/json' \
  -d '{"email":"<developer>","password":"<password>"}' | jq -r .access_token)
step() { curl -fsS "$API/v1/auth/staff/step-up" -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d '{"password":"<password>"}' | jq -r .stepup_token; }
curl -fsS "$API/v1/admin/app-updates" -H "authorization: Bearer $TOKEN" -H "x-step-up: $(step)"   -H 'content-type: application/zip' --data-binary @update-android.zip
curl -fsS -X POST "$API/v1/admin/app-updates/<id>/publish" -H "authorization: Bearer $TOKEN" -H "x-step-up: $(step)"
curl -fsS "$API/v1/admin/app-updates" -H "authorization: Bearer $TOKEN" -H "x-step-up: $(step)"   # list
```

- Upload stores the update as `staged` (nothing is served yet). A zip is at most 12 MiB (the server's body limit).
- Publish makes it `live` for its platform, runtime version and channel; the previous live one becomes `superseded`.
  It must be newer than every update served there before (`409 app_update_not_newer`): apps keep the newest update
  they hold. To go back to an older version, run the workflow on that commit and publish the new bundle.
- Rollback (`POST /v1/admin/app-updates/<id>/rollback`, live updates only) sends apps back to the store build's
  embedded bundle on their next check. A newer publish after it replaces the rollback.

Every upload, publish and rollback is in the audit log (`app_update.*`). A crash at launch of a new bundle is also
caught on the device: expo-updates falls back to the previous bundle by itself.
