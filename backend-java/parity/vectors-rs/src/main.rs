//! Golden vectors for the Java port, computed by the Rust `api` crate itself.
//! `gen <dir>` writes one JSON file per area; `check <file>` verifies artefacts the Java side produced.

use aes_gcm::{
    Aes256Gcm, Key, Nonce,
    aead::{Aead, Payload},
};
use api::{auth, backup, crypto, keys_bundle, lockout, owner, ratelimit, routes::uploads};
use base64::{
    Engine,
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
};
use hmac::{Hmac, KeyInit, Mac};
use serde_json::{Value, json};
use std::net::IpAddr;
use uuid::Uuid;

const K7: [u8; 32] = [7; 32];
const K9: [u8; 32] = [9; 32];

fn kseq() -> [u8; 32] {
    std::array::from_fn(|i| i as u8)
}

fn hmac256(key: &[u8], msg: &[u8]) -> [u8; 32] {
    let mut mac = <Hmac<sha2::Sha256> as KeyInit>::new_from_slice(key).expect("hmac");
    mac.update(msg);
    mac.finalize().into_bytes().into()
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    match (args.get(1).map(String::as_str), args.get(2)) {
        (Some("gen"), Some(dir)) => gen_all(dir),
        (Some("check"), Some(file)) => std::process::exit(check(file)),
        _ => {
            eprintln!("usage: uzipsa-vectors gen <out-dir> | check <java-artifacts.json>");
            std::process::exit(2);
        }
    }
}

fn write(dir: &str, name: &str, v: Value) {
    let path = format!("{dir}/{name}.json");
    std::fs::write(&path, serde_json::to_string_pretty(&v).expect("json") + "\n").expect("write");
    println!("wrote {path}");
}

fn gen_all(dir: &str) {
    std::fs::create_dir_all(dir).expect("dir");
    write(dir, "crypto", crypto_vectors());
    write(dir, "argon2", argon2_vectors());
    write(dir, "jwt", jwt_vectors());
    write(dir, "auth", auth_vectors());
    write(dir, "uploads", upload_vectors());
    write(dir, "net", net_vectors());
    write(dir, "time", time_vectors());
    write(dir, "backup", backup_vectors());
    write(dir, "keys", keys_vectors());
    write(dir, "money", money_vectors());
}

/// Toss payouts: JWE bodies sealed by the Rust adapter (fixed iat and nonce), its verdicts on damaged ones, webhook
/// signature verdicts, payout response parsing, bank codes and account fingerprints.
fn money_vectors() -> Value {
    use api::providers::{payout, toss_jwe, toss_webhook};
    const SEC: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    let key = toss_jwe::key_bytes(SEC).expect("key");
    let bodies = [
        json!([{"refPayoutId": "p-1", "destination": "seller-7", "scheduleType": "EXPRESS", "amount": {"currency": "KRW", "value": 120000}, "transactionDescription": "다해 정산"}]),
        json!({"refSellerId": "mk0123456789abr1", "businessType": "INDIVIDUAL", "individual": {"name": "홍길동", "email": "a@b.kr", "phone": "01000000000"}}),
        json!({"entityBody": {"id": "FPA_1", "status": "COMPLETED"}}),
        json!(null),
        json!("text with \u{0001} control and \"quotes\""),
    ];
    let sealed: Vec<Value> = bodies
        .iter()
        .map(|b| {
            let jwe = toss_jwe::seal_with(&key, b.to_string().as_bytes(), "2026-11-11T10:00:00+00:00", "00112233445566778899aabbccddeeff");
            json!({"key": SEC, "plaintext": b.to_string(), "jwe": jwe})
        })
        .collect();
    let good = toss_jwe::seal_with(&key, br#"{"x":1}"#, "2026-11-11T10:00:00+00:00", "n");
    let parts: Vec<&str> = good.split('.').collect();
    let flip = |i: usize| {
        let mut p: Vec<String> = parts.iter().map(|s| s.to_string()).collect();
        let mut b = URL_SAFE_NO_PAD.decode(&p[i]).expect("b64");
        b[0] ^= 1;
        p[i] = URL_SAFE_NO_PAD.encode(b);
        p.join(".")
    };
    let raw_header = |h: &str| URL_SAFE_NO_PAD.encode(h);
    let not_json = toss_jwe::seal_with(&key, b"not json", "t", "n");
    let opened_cases = vec![
        good.clone(),
        format!(" {good}\n"),
        flip(0),
        flip(2),
        flip(3),
        flip(4),
        format!("{}..{}.{}.{}", raw_header(r#"{"alg":"RSA-OAEP","enc":"A256GCM"}"#), parts[2], parts[3], parts[4]),
        format!("{}..{}.{}.{}", raw_header(r#"{"alg":"dir","enc":"A128GCM"}"#), parts[2], parts[3], parts[4]),
        format!("{}..{}.{}.{}", raw_header("[1]"), parts[2], parts[3], parts[4]),
        format!("{}..{}.{}.{}", raw_header("\u{feff}{}"), parts[2], parts[3], parts[4]),
        format!("{}.x.{}.{}.{}", parts[0], parts[2], parts[3], parts[4]),
        format!("{}..{}.{}", parts[0], parts[2], parts[3]),
        format!("{}..{}=.{}.{}", parts[0], parts[2], parts[3], parts[4]),
        format!("{}..{}.{}.{}.", parts[0], parts[2], parts[3], parts[4]),
        not_json,
        "a..b.c.d".into(),
        String::new(),
    ];
    let opened: Vec<Value> = opened_cases
        .iter()
        .map(|c| match toss_jwe::open(&key, c) {
            Ok(v) => json!({"jwe": c, "ok": v.to_string()}),
            Err(e) => json!({"jwe": c, "err": e}),
        })
        .collect();
    let zz = "zz".repeat(32);
    let long = "00".repeat(33);
    let keys: Vec<Value> = [SEC, " 0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef ", "abcd", "zz", zz.as_str(), long.as_str(), ""]
        .iter()
        .map(|k| json!({"key": k, "ok": toss_jwe::key_bytes(k).is_ok()}))
        .collect();
    let body = r#"{"eventType":"payout.changed","data":{"id":"p1"}}"#;
    let sign = |k: &str, t: &str, b: &str| {
        let mut m = Vec::new();
        m.extend_from_slice(b.as_bytes());
        m.push(b':');
        m.extend_from_slice(t.as_bytes());
        format!("v1:{}", STANDARD.encode(hmac256(k.as_bytes(), &m)))
    };
    let sig = sign(SEC, "1800000000", body);
    let hooks: Vec<Value> = [
        (SEC, "1800000000", sig.clone(), body),
        (SEC, "1800000000", format!("v1:bogus {sig}"), body),
        (SEC, "1800000000", format!("v1:bogus,{sig}"), body),
        (SEC, "1800000000", format!("v1:bogus\u{3000}{sig}"), body),
        (SEC, "1800000000", format!("v2:x {}", &sig[3..]), body),
        (SEC, "1800000001", sig.clone(), body),
        (SEC, "1800000000", sig.clone(), r#"{"eventType":"payout.changed"}"#),
        ("another-key", "1800000000", sig.clone(), body),
        (SEC, "", sig.clone(), body),
        (SEC, "1800000000", String::new(), body),
        ("", "1800000000", sign("", "1800000000", body), body),
        (SEC, "1800000000", format!(" {sig} "), body),
        (SEC, "1800000000", sig.to_uppercase(), body),
    ]
    .into_iter()
    .map(|(k, t, h, b)| json!({"key": k, "time": t, "header": h, "body": b, "ok": toss_webhook::verify(k, t, &h, b.as_bytes())}))
    .collect();
    let status = |s: payout::TransferStatus| match s {
        payout::TransferStatus::Pending => json!({"kind": "pending"}),
        payout::TransferStatus::Paid => json!({"kind": "paid"}),
        payout::TransferStatus::Failed(r) => json!({"kind": "failed", "reason": r}),
    };
    let perr = |e: api::providers::ProviderError| e.to_string();
    let responses = [
        json!({"id": "tp_1"}),
        json!({"payoutId": "tp_1"}),
        json!({"entityBody": {"items": [{"id": "tp_2"}]}}),
        json!({"entityBody": {"id": "tp_3"}}),
        json!({"entityBody": {"items": []}}),
        json!({"entityBody": {"items": ["x"], "id": "tp_4"}}),
        json!({"entityBody": null}),
        json!({"id": "", "status": "APPROVED"}),
        json!({"id": "s_1", "status": "KYC_REQUIRED"}),
        json!({"id": "s_1"}),
        json!({"status": "COMPLETED"}),
        json!({"status": "FAILED", "error": {"message": "잔액 부족"}}),
        json!({"status": "REJECTED", "error": "계좌 오류"}),
        json!({"status": "FAILED"}),
        json!({"status": "CANCELED"}),
        json!({"status": "DELETED"}),
        json!({"status": "IN_PROGRESS"}),
        json!({"entityType": "payout", "entityBody": {"status": "COMPLETED"}}),
        json!({"status": 3}),
        json!([1]),
        json!(null),
    ];
    let parsed: Vec<Value> = responses
        .iter()
        .map(|r| {
            json!({
                "body": r,
                "sent": payout::parse_sent(r).map_err(perr).map_or_else(|e| json!({"err": e}), |v| json!({"ok": v})),
                "seller": payout::parse_seller(r).map_err(perr).map_or_else(|e| json!({"err": e}), |(i, s)| json!({"ok": [i, s]})),
                "status": status(payout::parse_status(r)),
            })
        })
        .collect();
    let lists = [
        json!({"entityBody": {"hasMore": false, "items": [{"id": "FPA_1", "refPayoutId": "other", "status": "COMPLETED"}, {"id": "FPA_2", "refPayoutId": "ours", "status": "IN_PROGRESS"}, {"refPayoutId": "ours", "status": "FAILED"}]}}),
        json!({"entityBody": {"hasMore": false, "items": [{"id": "FPA_2", "refPayoutId": "ours", "status": "FAILED", "error": {"message": "x"}}, {"id": "FPA_3", "refPayoutId": "ours"}]}}),
        json!({"entityBody": {"hasMore": true, "items": []}}),
        json!({"hasMore": false, "items": []}),
        json!({"items": []}),
        json!({"entityBody": {"hasMore": "false", "items": []}}),
        json!({"entityBody": {"hasMore": false, "items": {}}}),
    ];
    let found: Vec<Value> = lists
        .iter()
        .map(|l| match payout::find_in_list(l, "ours") {
            Ok(v) => json!({"body": l, "ok": v.into_iter().map(|(i, s)| json!([i, status(s)])).collect::<Vec<_>>()}),
            Err(e) => json!({"body": l, "err": perr(e)}),
        })
        .collect();
    let classified: Vec<Value> = [
        (400, json!({"message": "계좌 오류"})),
        (400, json!({})),
        (404, json!({"code": "PAYOUT_NOT_FOUND"})),
        (408, json!({})),
        (409, json!({})),
        (413, json!({})),
        (422, json!({"message": 1})),
        (429, json!({})),
        (401, json!({})),
        (403, json!({})),
        (500, json!({})),
        (502, json!({})),
        (503, json!({})),
        (599, json!({})),
        (302, json!({})),
    ]
    .into_iter()
    .map(|(c, b)| {
        let s = reqwest::StatusCode::from_u16(c).expect("status");
        json!({"status": c, "body": b, "err": perr(payout::classify(s, &b)), "lookup": perr(payout::lookup_error(payout::classify(s, &b)))})
    })
    .collect();
    let jwe2 = sealed[2]["jwe"].as_str().expect("jwe").to_string();
    let read: Vec<Value> = ["", "  ", r#"{"id":"plain"}"#, "{bad", "[1]", "x.y", jwe2.as_str()]
        .iter()
        .map(|t| match payout::read_body(t, Some(&key)) {
            Ok(v) => json!({"text": t, "ok": v}),
            Err(e) => json!({"text": t, "err": perr(e)}),
        })
        .collect();
    let banks: Vec<Value> = ["국민은행", "KB국민", "카카오뱅크", "신 한 은행", "없는은행", "IBK기업은행", "SC제일", "K뱅크", "토스뱅크", "농협", "NH농협", "우리", "", "카카오", "ibk"]
        .iter()
        .map(|b| json!({"name": b, "code": payout::bank_code(b)}))
        .collect();
    let fps: Vec<Value> = [("004", "12345678901", "홍길동"), ("090", "3333-00-0000000", "김 철수"), ("", "", "")]
        .iter()
        .map(|(b, a, h)| json!({"bank": b, "account": a, "holder": h, "fp": payout::account_fingerprint(b, a, h)}))
        .collect();
    json!({
        "jwe_sealed": sealed,
        "jwe_open": opened,
        "jwe_keys": keys,
        "webhook": hooks,
        "parse": parsed,
        "find_in_list": found,
        "classify": classified,
        "read_body": read,
        "banks": banks,
        "fingerprints": fps,
    })
}


/// chrono's DateTime::parse_from_rfc3339 verdicts (routes/setup.rs review_account expires_at): unix seconds and nanos, or null.
fn time_vectors() -> Value {
    let inputs = [
        "2099-01-01T00:00:00Z",
        "2099-01-01t00:00:00z",
        "2099-01-01 00:00:00Z",
        "2099-01-01T00:00:00+09:00",
        "2099-01-01T00:00:00-09:30",
        "2099-01-01T00:00:00\u{2212}01:00",
        "2099-01-01T00:00:00+23:59",
        "2099-01-01T00:00:00+24:00",
        "2099-01-01T00:00:00+09:60",
        "2099-01-01T00:00:00+0900",
        "2099-01-01T00:00:00+09",
        "2099-01-01T00:00:00+09:00:00",
        "2099-01-01T00:00:00",
        "2099-01-01T00:00Z",
        "2099-01-01T00:00:00.Z",
        "2099-01-01T00:00:00.1Z",
        "2099-01-01T00:00:00.123456789Z",
        "2099-01-01T00:00:00.1234567891234Z",
        "2099-01-01T00:00:00.000000000000000000000000001Z",
        "2098-12-31T23:59:60Z",
        "2098-12-31T23:59:60.5Z",
        "2098-12-31T23:58:60Z",
        "2099-01-01T00:00:61Z",
        "2099-01-01T24:00:00Z",
        "2099-01-01T23:60:00Z",
        "2099-02-29T00:00:00Z",
        "2096-02-29T00:00:00Z",
        "2099-13-01T00:00:00Z",
        "2099-00-01T00:00:00Z",
        "0000-01-01T00:00:00Z",
        "9999-12-31T23:59:59.999999999Z",
        "+2099-01-01T00:00:00Z",
        "2099-1-01T00:00:00Z",
        " 2099-01-01T00:00:00Z",
        "2099-01-01T00:00:00Z ",
        "2099-01-01X00:00:00Z",
        "2099-01-01T00:00:00ZZ",
        "2099-01-01T00:00:00.5+09:00",
        "2099-01-01T00:00:00,5Z",
        "",
        "2099",
        "2099-01-01T00:00:00\u{ff11}Z",
    ];
    let out: Vec<Value> = inputs
        .iter()
        .map(|t| {
            let r = chrono::DateTime::parse_from_rfc3339(t).ok().map(|d| json!({"secs": d.timestamp(), "nanos": d.timestamp_subsec_nanos()}));
            json!({"input": t, "result": r})
        })
        .collect();
    json!({"rfc3339": out})
}

// ---------------------------------------------------------------- field encryption and digests

const LABELS: [&str; 8] = [
    crypto::aad::PAYOUT_ACCOUNT,
    crypto::aad::RECEIPT_IDENTITY,
    crypto::aad::ACCESS_CODE,
    crypto::aad::SOCIAL_TOKEN,
    crypto::aad::INTEGRATION,
    crypto::aad::BILLING_KEY,
    crypto::aad::PRO_EMERGENCY_CONTACT,
    crypto::aad::PRO_PAYEE_IDENTIFIER,
];

fn gcm(key: &[u8; 32], nonce: &[u8; 12], aad: &[u8], pt: &[u8]) -> String {
    let cipher = <Aes256Gcm as aes_gcm::KeyInit>::new(Key::<Aes256Gcm>::from_slice(key));
    let ct = cipher.encrypt(Nonce::from_slice(nonce), Payload { msg: pt, aad }).expect("gcm");
    STANDARD.encode([nonce.to_vec(), ct].concat())
}

fn crypto_vectors() -> Value {
    let plaintexts = ["", "110-123-456789", "한글 출입번호 #1234 🔑", "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", &"x".repeat(1000)];
    let nonce: [u8; 12] = std::array::from_fn(|i| i as u8);
    let mut fixed = vec![];
    for key in [K7, kseq()] {
        for pt in ["110-123-456789", "old-value", ""] {
            fixed.push(json!({"key": hex::encode(key), "nonce": hex::encode(nonce), "aad": null, "plaintext": pt,
                "encoded": gcm(&key, &nonce, b"", pt.as_bytes())}));
            for label in LABELS {
                fixed.push(json!({"key": hex::encode(key), "nonce": hex::encode(nonce), "aad": label, "plaintext": pt,
                    "encoded": format!("v1:{}", gcm(&key, &nonce, label.as_bytes(), pt.as_bytes()))}));
            }
        }
    }
    let mut rust_encrypt = vec![];
    for key in [K7, kseq()] {
        for label in LABELS {
            for pt in plaintexts {
                let enc = crypto::encrypt(&key, label, pt);
                assert_eq!(crypto::decrypt(&key, label, &enc).as_deref(), Some(pt));
                rust_encrypt.push(json!({"key": hex::encode(key), "aad": label, "plaintext": pt, "encoded": enc}));
            }
        }
    }
    // A body with '+' and '/' in it, to pin the alphabet.
    let mut alpha_nonce = [0u8; 12];
    let mut alpha_body = String::new();
    for i in 0..=255u8 {
        alpha_nonce = [i; 12];
        alpha_body = gcm(&K7, &alpha_nonce, crypto::aad::ACCESS_CODE.as_bytes(), b"door 4321");
        if alpha_body.contains('+') && alpha_body.contains('/') {
            break;
        }
    }
    let v1 = format!("v1:{}", gcm(&K7, &nonce, crypto::aad::ACCESS_CODE.as_bytes(), b"door 4321"));
    let legacy = gcm(&K7, &nonce, b"", b"old-value");
    let non_utf8 = format!("v1:{}", gcm(&K7, &nonce, crypto::aad::ACCESS_CODE.as_bytes(), &[0xff, 0xfe, 0x41]));
    let legacy_non_utf8 = gcm(&K7, &nonce, b"", &[0xc3, 0x28]);
    let unpadded = legacy.trim_end_matches('=').to_string();
    let mut bad_trailing = legacy.clone();
    {
        // Flip the low bits of the last data character before the padding (non-canonical encoding).
        let pos = bad_trailing.trim_end_matches('=').len() - 1;
        let c = bad_trailing.as_bytes()[pos];
        let alphabet = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let idx = alphabet.iter().position(|a| *a == c).expect("b64 char");
        let flipped = alphabet[idx ^ 1] as char;
        bad_trailing.replace_range(pos..pos + 1, &flipped.to_string());
    }
    let url_safe = format!("v1:{}", alpha_body.replace('+', "-").replace('/', "_"));
    let mut cases: Vec<(String, &str, String)> = vec![
        ("v1 right label".into(), crypto::aad::ACCESS_CODE, v1.clone()),
        ("v1 wrong label".into(), crypto::aad::PAYOUT_ACCOUNT, v1.clone()),
        ("v1 alphabet".into(), crypto::aad::ACCESS_CODE, format!("v1:{alpha_body}")),
        ("v1 url-safe alphabet".into(), crypto::aad::ACCESS_CODE, url_safe),
        ("legacy any label".into(), crypto::aad::PAYOUT_ACCOUNT, legacy.clone()),
        ("legacy with v1 prefix".into(), crypto::aad::PAYOUT_ACCOUNT, format!("v1:{legacy}")),
        ("v1 without prefix".into(), crypto::aad::ACCESS_CODE, v1[3..].to_string()),
        ("uppercase prefix".into(), crypto::aad::ACCESS_CODE, format!("V1:{}", &v1[3..])),
        ("empty".into(), crypto::aad::ACCESS_CODE, String::new()),
        ("prefix only".into(), crypto::aad::ACCESS_CODE, "v1:".into()),
        ("malformed".into(), crypto::aad::ACCESS_CODE, "v1:!!".into()),
        ("nonce only".into(), crypto::aad::ACCESS_CODE, STANDARD.encode([0u8; 12])),
        ("nonce plus one".into(), crypto::aad::ACCESS_CODE, STANDARD.encode([0u8; 13])),
        ("trailing A".into(), crypto::aad::ACCESS_CODE, format!("{v1}A")),
        ("unpadded".into(), crypto::aad::PAYOUT_ACCOUNT, unpadded),
        ("non-canonical trailing bits".into(), crypto::aad::PAYOUT_ACCOUNT, bad_trailing),
        ("inner space".into(), crypto::aad::ACCESS_CODE, format!("{} {}", &v1[..10], &v1[10..])),
        ("trailing newline".into(), crypto::aad::ACCESS_CODE, format!("{v1}\n")),
        ("non-utf8 plaintext".into(), crypto::aad::ACCESS_CODE, non_utf8),
        ("legacy non-utf8".into(), crypto::aad::ACCESS_CODE, legacy_non_utf8),
        ("plaintext value".into(), crypto::aad::ACCESS_CODE, "1234".into()),
    ];
    let _ = alpha_nonce;
    let mut decrypt = vec![];
    for (name, label, enc) in cases.drain(..) {
        for key in [K7, K9] {
            decrypt.push(json!({"name": name, "key": hex::encode(key), "aad": label, "encoded": enc,
                "result": crypto::decrypt(&key, label, &enc)}));
        }
    }
    let (sealed, digest) = crypto::seal_billing_key(&K7, "bk_live_1");
    let mut billing_open = vec![];
    for (name, stored) in [
        ("sealed", sealed.clone()),
        ("plaintext", "bk_live_1".to_string()),
        ("legacy", gcm(&K7, &nonce, b"", b"bk_legacy")),
        ("payout column", crypto::encrypt(&K7, crypto::aad::PAYOUT_ACCOUNT, "bk_live_1")),
        ("fixed v1", format!("v1:{}", gcm(&K7, &nonce, crypto::aad::BILLING_KEY.as_bytes(), b"bk_fixed"))),
    ] {
        billing_open.push(json!({"name": name, "key": hex::encode(K7), "stored": stored, "result": crypto::open_billing_key(&K7, &stored)}));
    }
    let inputs = ["", "pay_key_test_123", "01012345678", "billing_key_abc", "한글", "a\u{0}b", &"z".repeat(300)];
    let mut digests = vec![];
    for key in [K7, K9, kseq()] {
        for msg in inputs {
            digests.push(json!({"key": hex::encode(key), "msg": msg,
                "secret_digest": crypto::secret_digest(&key, msg),
                "phone_digest": crypto::phone_digest(&key, msg),
                "billing_key_digest": crypto::billing_key_digest(&key, msg)}));
        }
    }
    json!({
        "fixed": fixed,
        "rust_encrypt": rust_encrypt,
        "decrypt": decrypt,
        "billing_seal": {"key": hex::encode(K7), "plaintext": "bk_live_1", "sealed": sealed, "digest": digest},
        "billing_open": billing_open,
        "digests": digests,
    })
}

// ---------------------------------------------------------------- Argon2id

fn argon2_vectors() -> Value {
    use argon2::{Algorithm, Argon2, AssociatedData, KeyId, ParamsBuilder, PasswordHasher, Version, password_hash::SaltString};
    let passwords = ["correct horse battery", "", "한글 비밀번호입니다 1234", &"p".repeat(256)];
    let rust_hashes: Vec<Value> = passwords
        .iter()
        .map(|pw| json!({"password": pw, "phc": auth::hash_password(pw).expect("hash")}))
        .collect();
    let salt16: Vec<u8> = (0..16).collect();
    let custom = |alg: Algorithm, ver: Version, m: u32, t: u32, p: u32, len: usize, salt: &[u8], pw: &str| -> String {
        let params = ParamsBuilder::new().m_cost(m).t_cost(t).p_cost(p).output_len(len).build().expect("params");
        Argon2::new(alg, ver, params)
            .hash_password(pw.as_bytes(), &SaltString::encode_b64(salt).expect("salt"))
            .expect("hash")
            .to_string()
    };
    let d = argon2::Params::DEFAULT_M_COST;
    let fixed = vec![
        ("default", Algorithm::Argon2id, Version::V0x13, d, 2, 1, 32, salt16.clone()),
        ("argon2i", Algorithm::Argon2i, Version::V0x13, d, 2, 1, 32, salt16.clone()),
        ("argon2d", Algorithm::Argon2d, Version::V0x13, d, 2, 1, 32, salt16.clone()),
        ("version 16", Algorithm::Argon2id, Version::V0x10, d, 2, 1, 32, salt16.clone()),
        ("small cost", Algorithm::Argon2id, Version::V0x13, 4096, 3, 2, 32, salt16.clone()),
        ("output 16", Algorithm::Argon2id, Version::V0x13, 1024, 1, 1, 16, salt16.clone()),
        ("output 64", Algorithm::Argon2id, Version::V0x13, 1024, 1, 1, 64, salt16.clone()),
        ("salt 8", Algorithm::Argon2id, Version::V0x13, 1024, 1, 1, 32, (0..8).collect()),
        ("salt 32", Algorithm::Argon2id, Version::V0x13, 1024, 1, 1, 32, (0..32).collect()),
        ("p 4", Algorithm::Argon2id, Version::V0x13, 1024, 2, 4, 32, salt16.clone()),
    ];
    let fixed: Vec<Value> = fixed
        .into_iter()
        .map(|(name, alg, ver, m, t, p, len, salt)| {
            let phc = custom(alg, ver, m, t, p, len, &salt, "correct horse battery");
            json!({"name": name, "password": "correct horse battery", "salt": hex::encode(&salt), "phc": phc})
        })
        .collect();
    let base = custom(Algorithm::Argon2id, Version::V0x13, 1024, 1, 1, 32, &salt16, "pw-123456789012");
    let with_data = {
        let params = ParamsBuilder::new().m_cost(1024).t_cost(1).p_cost(1).data(AssociatedData::new(&[1, 2, 3]).expect("ad")).build().expect("p");
        Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
            .hash_password(b"pw-123456789012", &SaltString::encode_b64(&salt16).expect("salt"))
            .expect("hash")
            .to_string()
    };
    let with_keyid = {
        let params = ParamsBuilder::new().m_cost(1024).t_cost(1).p_cost(1).keyid(KeyId::new(&[9, 9]).expect("kid")).build().expect("p");
        Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
            .hash_password(b"pw-123456789012", &SaltString::encode_b64(&salt16).expect("salt"))
            .expect("hash")
            .to_string()
    };
    let parts: Vec<&str> = base.split('$').collect(); // ["", "argon2id", "v=19", "m=1024,t=1,p=1", salt, hash]
    let (salt_b64, hash_b64) = (parts[4], parts[5]);
    let mut tweaked_hash_bits = hash_b64.to_string();
    {
        let last = tweaked_hash_bits.pop().expect("char");
        let alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let idx = alphabet.find(last).expect("b64");
        tweaked_hash_bits.push(alphabet.as_bytes()[idx ^ 1] as char);
    }
    let pw = "pw-123456789012";
    let mut verify: Vec<(String, String, String)> = vec![
        ("base".into(), pw.into(), base.clone()),
        ("base wrong password".into(), "pw-123456789013".into(), base.clone()),
        ("no version".into(), pw.into(), base.replace("$v=19", "")),
        ("version 16 label on v19 hash".into(), pw.into(), base.replace("v=19", "v=16")),
        ("version 18".into(), pw.into(), base.replace("v=19", "v=18")),
        ("params reordered".into(), pw.into(), base.replace("m=1024,t=1,p=1", "p=1,t=1,m=1024")),
        ("unknown param".into(), pw.into(), base.replace("m=1024,t=1,p=1", "m=1024,t=1,p=1,x=1")),
        ("leading zero param".into(), pw.into(), base.replace("m=1024", "m=01024")),
        ("m below 8p".into(), pw.into(), base.replace("m=1024,t=1,p=1", "m=7,t=1,p=1")),
        ("t zero".into(), pw.into(), base.replace("t=1", "t=0")),
        ("uppercase alg".into(), pw.into(), base.replace("argon2id", "ARGON2ID")),
        ("unknown alg".into(), pw.into(), base.replace("argon2id", "argon2x")),
        ("argon2i label on id hash".into(), pw.into(), base.replace("argon2id", "argon2i")),
        ("salt padded".into(), pw.into(), base.replace(salt_b64, &format!("{salt_b64}=="))),
        ("hash padded".into(), pw.into(), format!("{base}=")),
        ("hash trailing bits".into(), pw.into(), base.replace(hash_b64, &tweaked_hash_bits)),
        ("hash truncated to 8 bytes".into(), pw.into(), base.replace(hash_b64, &hash_b64[..11])),
        ("salt too short".into(), pw.into(), base.replace(salt_b64, "AAAA")),
        ("salt 3 chars".into(), pw.into(), base.replace(salt_b64, "AAA")),
        ("no hash".into(), pw.into(), base.rsplit_once('$').expect("$").0.to_string()),
        ("no salt".into(), pw.into(), parts[..4].join("$")),
        ("trailing dollar".into(), pw.into(), format!("{base}$")),
        ("empty".into(), pw.into(), String::new()),
        ("garbage".into(), pw.into(), "not a hash".into()),
        ("with data".into(), pw.into(), with_data.clone()),
        ("with data wrong password".into(), "nope".into(), with_data),
        ("with keyid".into(), pw.into(), with_keyid.clone()),
        ("with keyid wrong password".into(), "nope".into(), with_keyid),
        ("dummy".into(), "anything at all".into(), "$argon2id$v=19$m=19456,t=2,p=1$c2FsdHNhbHRzYWx0$0000000000000000000000000000000000000000000".into()),
        ("dummy empty".into(), String::new(), "$argon2id$v=19$m=19456,t=2,p=1$c2FsdHNhbHRzYWx0$0000000000000000000000000000000000000000000".into()),
    ];
    for f in &fixed {
        verify.push((format!("fixed {}", f["name"].as_str().expect("n")), "correct horse battery".into(), f["phc"].as_str().expect("phc").into()));
    }
    let verify: Vec<Value> = verify
        .into_iter()
        .map(|(name, pw, phc)| json!({"name": name, "password": pw, "phc": phc, "result": auth::verify_password(&pw, &phc)}))
        .collect();
    json!({"rust_hashes": rust_hashes, "fixed": fixed, "verify": verify})
}

// ---------------------------------------------------------------- JWT

const NEW: &[u8] = b"new-key-new-key-new-key-new-key-11";
const OLD: &[u8] = b"old-key-old-key-old-key-old-key-00";
const FAR: i64 = 4_102_444_800;

fn raw_token(header: &str, payload: &str, secret: &[u8]) -> String {
    let msg = format!("{}.{}", URL_SAFE_NO_PAD.encode(header), URL_SAFE_NO_PAD.encode(payload));
    let sig = URL_SAFE_NO_PAD.encode(hmac256(secret, msg.as_bytes()));
    format!("{msg}.{sig}")
}

fn hdr(kid: &str) -> String {
    format!(r#"{{"typ":"JWT","alg":"HS256","kid":"{kid}"}}"#)
}

fn access_result(keys: &[&[u8]], token: &str) -> Value {
    match (auth::verify_access(keys, token), auth::token_epoch(keys, token)) {
        (Ok(a), Ok(ep)) => json!({"sub": a.id.to_string(), "role": a.role.as_str(), "ep": ep}),
        (Err(_), Err(_)) => Value::Null,
        _ => panic!("verify_access and token_epoch disagree"),
    }
}

fn jwt_vectors() -> Value {
    let sub = "0190f3a2-7b1c-7cde-8f00-112233445566";
    let kid_new = auth::key_id(NEW);
    let kid_old = auth::key_id(OLD);
    let claims = |extra: &str| -> String {
        let base = format!(r#""sub":"{sub}","role":"pro","exp":{FAR},"iat":1700000000,"iss":"malkkeum-api","aud":"malkkeum-api","ep":3"#);
        if extra.is_empty() { format!("{{{base}}}") } else { format!("{{{base},{extra}}}") }
    };
    let without = |field: &str| -> String {
        let all = [
            ("sub", format!(r#""sub":"{sub}""#)),
            ("role", r#""role":"pro""#.to_string()),
            ("exp", format!(r#""exp":{FAR}"#)),
            ("iat", r#""iat":1700000000"#.to_string()),
            ("iss", r#""iss":"malkkeum-api""#.to_string()),
            ("aud", r#""aud":"malkkeum-api""#.to_string()),
            ("ep", r#""ep":3"#.to_string()),
        ];
        let kept: Vec<String> = all.into_iter().filter(|(k, _)| *k != field).map(|(_, v)| v).collect();
        format!("{{{}}}", kept.join(","))
    };
    let with = |field: &str, value: &str| -> String {
        let p = without(field);
        format!("{{\"{field}\":{value},{}", &p[1..])
    };
    let good = claims("");
    let h = hdr(&kid_new);
    let hk = |extra: &str| -> String { format!(r#"{{"typ":"JWT","alg":"HS256","kid":"{kid_new}",{extra}}}"#) };
    let valid = raw_token(&h, &good, NEW);
    let mut tampered = valid.clone();
    let last = tampered.pop().expect("char");
    tampered.push(if last == 'A' { 'B' } else { 'A' });
    let mut bad_bits = valid.clone();
    {
        let last = bad_bits.pop().expect("c");
        let alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        let idx = alphabet.find(last).expect("b64url");
        bad_bits.push(alphabet.as_bytes()[idx ^ 1] as char);
    }
    let segs: Vec<&str> = valid.split('.').collect();
    let step_claims = format!(r#"{{"sub":"{sub}","exp":{FAR},"iat":1700000000,"iss":"malkkeum-api","aud":"malkkeum-stepup","ep":4,"jti":"0190c1d2-3e4f-7a6b-8c9d-0e1f2a3b4c5d"}}"#);
    let q = claims(r#""x":"???""#); // its base64url form carries '_'
    let q_token = raw_token(&h, &q, NEW);
    let q_std = {
        let s: Vec<&str> = q_token.split('.').collect();
        format!("{}.{}.{}", s[0], s[1].replace('_', "/").replace('-', "+"), s[2])
    };
    let cases: Vec<(&str, Vec<&[u8]>, String)> = vec![
        ("valid", vec![NEW], valid.clone()),
        ("valid with previous listed", vec![NEW, OLD], valid.clone()),
        ("previous key during rotation", vec![NEW, OLD], raw_token(&hdr(&kid_old), &good, OLD)),
        ("previous key after rotation", vec![NEW], raw_token(&hdr(&kid_old), &good, OLD)),
        ("kid names new key, signed with old", vec![NEW, OLD], raw_token(&h, &good, OLD)),
        ("no kid", vec![NEW], raw_token(r#"{"typ":"JWT","alg":"HS256"}"#, &good, NEW)),
        ("unknown kid", vec![NEW], raw_token(&hdr("0000000000000000"), &good, NEW)),
        ("kid null", vec![NEW], raw_token(r#"{"typ":"JWT","alg":"HS256","kid":null}"#, &good, NEW)),
        ("kid number", vec![NEW], raw_token(r#"{"typ":"JWT","alg":"HS256","kid":5}"#, &good, NEW)),
        ("kid uppercase", vec![NEW], raw_token(&hdr(&kid_new.to_uppercase()), &good, NEW)),
        ("no typ", vec![NEW], raw_token(&format!(r#"{{"alg":"HS256","kid":"{kid_new}"}}"#), &good, NEW)),
        ("odd typ", vec![NEW], raw_token(&format!(r#"{{"typ":"xyz","alg":"HS256","kid":"{kid_new}"}}"#), &good, NEW)),
        ("unknown header field", vec![NEW], raw_token(&format!(r#"{{"typ":"JWT","alg":"HS256","kid":"{kid_new}","foo":[1]}}"#), &good, NEW)),
        ("alg HS384", vec![NEW], raw_token(&format!(r#"{{"typ":"JWT","alg":"HS384","kid":"{kid_new}"}}"#), &good, NEW)),
        ("alg none", vec![NEW], format!("{}.{}.", URL_SAFE_NO_PAD.encode(format!(r#"{{"alg":"none","kid":"{kid_new}"}}"#)), URL_SAFE_NO_PAD.encode(&good))),
        ("alg lowercase", vec![NEW], raw_token(&format!(r#"{{"typ":"JWT","alg":"hs256","kid":"{kid_new}"}}"#), &good, NEW)),
        ("alg missing", vec![NEW], raw_token(&format!(r#"{{"typ":"JWT","kid":"{kid_new}"}}"#), &good, NEW)),
        ("header not json", vec![NEW], format!("{}.{}.{}", URL_SAFE_NO_PAD.encode("nope"), segs[1], segs[2])),
        ("wrong iss", vec![NEW], raw_token(&h, &with("iss", r#""evil""#), NEW)),
        ("iss array", vec![NEW], raw_token(&h, &with("iss", r#"["malkkeum-api"]"#), NEW)),
        ("wrong aud", vec![NEW], raw_token(&h, &with("aud", r#""other-svc""#), NEW)),
        ("aud array", vec![NEW], raw_token(&h, &with("aud", r#"["malkkeum-api"]"#), NEW)),
        ("stepup aud", vec![NEW], raw_token(&h, &with("aud", r#""malkkeum-stepup""#), NEW)),
        ("expired", vec![NEW], raw_token(&h, &with("exp", "1000"), NEW)),
        ("exp negative", vec![NEW], raw_token(&h, &with("exp", "-5"), NEW)),
        ("exp float", vec![NEW], raw_token(&h, &with("exp", "4102444800.0"), NEW)),
        ("exp exponent", vec![NEW], raw_token(&h, &with("exp", "4.1024448e9"), NEW)),
        ("exp string", vec![NEW], raw_token(&h, &with("exp", r#""4102444800""#), NEW)),
        ("exp huge", vec![NEW], raw_token(&h, &with("exp", "100000000000000000000"), NEW)),
        ("exp missing", vec![NEW], raw_token(&h, &without("exp"), NEW)),
        ("iat missing", vec![NEW], raw_token(&h, &without("iat"), NEW)),
        ("iat float", vec![NEW], raw_token(&h, &with("iat", "1.5"), NEW)),
        ("iss missing", vec![NEW], raw_token(&h, &without("iss"), NEW)),
        ("aud missing", vec![NEW], raw_token(&h, &without("aud"), NEW)),
        ("sub missing", vec![NEW], raw_token(&h, &without("sub"), NEW)),
        ("role missing", vec![NEW], raw_token(&h, &without("role"), NEW)),
        ("ep missing", vec![NEW], raw_token(&h, &without("ep"), NEW)),
        ("ep negative", vec![NEW], raw_token(&h, &with("ep", "-1"), NEW)),
        ("ep max", vec![NEW], raw_token(&h, &with("ep", "2147483647"), NEW)),
        ("ep overflow", vec![NEW], raw_token(&h, &with("ep", "2147483648"), NEW)),
        ("ep float", vec![NEW], raw_token(&h, &with("ep", "1.0"), NEW)),
        ("ep null", vec![NEW], raw_token(&h, &with("ep", "null"), NEW)),
        ("role staff_admin", vec![NEW], raw_token(&h, &with("role", r#""staff_admin""#), NEW)),
        ("role staff_consultant", vec![NEW], raw_token(&h, &with("role", r#""staff_consultant""#), NEW)),
        ("role member", vec![NEW], raw_token(&h, &with("role", r#""member""#), NEW)),
        ("role customer", vec![NEW], raw_token(&h, &with("role", r#""customer""#), NEW)),
        ("role unknown", vec![NEW], raw_token(&h, &with("role", r#""admin""#), NEW)),
        ("role uppercase", vec![NEW], raw_token(&h, &with("role", r#""Pro""#), NEW)),
        ("sub simple form", vec![NEW], raw_token(&h, &with("sub", &format!("\"{}\"", sub.replace('-', ""))), NEW)),
        ("sub uppercase", vec![NEW], raw_token(&h, &with("sub", &format!("\"{}\"", sub.to_uppercase())), NEW)),
        ("sub braced", vec![NEW], raw_token(&h, &with("sub", &format!("\"{{{sub}}}\"")), NEW)),
        ("sub urn", vec![NEW], raw_token(&h, &with("sub", &format!("\"urn:uuid:{sub}\"")), NEW)),
        ("sub invalid", vec![NEW], raw_token(&h, &with("sub", r#""abc""#), NEW)),
        ("sub empty", vec![NEW], raw_token(&h, &with("sub", r#""""#), NEW)),
        ("sub number", vec![NEW], raw_token(&h, &with("sub", "5"), NEW)),
        ("nbf in future ignored", vec![NEW], raw_token(&h, &claims(r#""nbf":4102444800"#), NEW)),
        ("extra claim", vec![NEW], raw_token(&h, &claims(r#""foo":{"a":[1,2]}"#), NEW)),
        ("duplicate sub", vec![NEW], raw_token(&h, &claims(&format!(r#""sub":"{sub}""#)), NEW)),
        ("escaped iss", vec![NEW], raw_token(&h, &with("iss", r#""malkkeum-api""#), NEW)),
        ("whitespace json", vec![NEW], raw_token(&format!(" {{ \"typ\" : \"JWT\" , \"alg\":\"HS256\",\"kid\":\"{kid_new}\" }} "), &format!(" {good} "), NEW)),
        ("payload array", vec![NEW], raw_token(&h, "[1,2]", NEW)),
        ("payload not json", vec![NEW], raw_token(&h, "hello", NEW)),
        ("tampered signature", vec![NEW], tampered),
        ("signature trailing bits", vec![NEW], bad_bits),
        ("padded header", vec![NEW], format!("{}=.{}.{}", segs[0], segs[1], segs[2])),
        ("padded signature", vec![NEW], format!("{valid}=")),
        ("standard alphabet payload", vec![NEW], q_std),
        ("url-safe payload", vec![NEW], q_token),
        ("two segments", vec![NEW], format!("{}.{}", segs[0], segs[1])),
        ("four segments", vec![NEW], format!("{valid}.x")),
        ("empty", vec![NEW], String::new()),
        ("header cty number", vec![NEW], raw_token(&hk(r##""cty":5"##), &good, NEW)),
        ("header cty string", vec![NEW], raw_token(&hk(r##""cty":"JWT""##), &good, NEW)),
        ("header cty null", vec![NEW], raw_token(&hk(r##""cty":null"##), &good, NEW)),
        ("header jku number", vec![NEW], raw_token(&hk(r##""jku":5"##), &good, NEW)),
        ("header x5u object", vec![NEW], raw_token(&hk(r##""x5u":{}"##), &good, NEW)),
        ("header x5t array", vec![NEW], raw_token(&hk(r##""x5t":["a"]"##), &good, NEW)),
        ("header x5t#S256 number", vec![NEW], raw_token(&hk(r##""x5t#S256":1"##), &good, NEW)),
        ("header x5t#S256 string", vec![NEW], raw_token(&hk(r##""x5t#S256":"t""##), &good, NEW)),
        ("header jwk string", vec![NEW], raw_token(&hk(r##""jwk":"x""##), &good, NEW)),
        ("header jwk empty object", vec![NEW], raw_token(&hk(r##""jwk":{}"##), &good, NEW)),
        ("header jwk null", vec![NEW], raw_token(&hk(r##""jwk":null"##), &good, NEW)),
        ("header jwk array", vec![NEW], raw_token(&hk(r##""jwk":[]"##), &good, NEW)),
        ("header jwk kty number", vec![NEW], raw_token(&hk(r##""jwk":{"kty":5}"##), &good, NEW)),
        ("header jwk alg number", vec![NEW], raw_token(&hk(r##""jwk":{"alg":5}"##), &good, NEW)),
        ("header jwk alg any string", vec![NEW], raw_token(&hk(r##""jwk":{"use":"sig","alg":"whatever","kid":"k"}"##), &good, NEW)),
        ("header jwk key_ops strings", vec![NEW], raw_token(&hk(r##""jwk":{"key_ops":["sign","x"]}"##), &good, NEW)),
        ("header jwk key_ops string", vec![NEW], raw_token(&hk(r##""jwk":{"key_ops":"sign"}"##), &good, NEW)),
        ("header jwk x5c numbers", vec![NEW], raw_token(&hk(r##""jwk":{"x5c":[1]}"##), &good, NEW)),
        ("header jwk x5t null", vec![NEW], raw_token(&hk(r##""jwk":{"x5t":null}"##), &good, NEW)),
        ("header jwk use number", vec![NEW], raw_token(&hk(r##""jwk":{"use":1}"##), &good, NEW)),
        ("header x5c string", vec![NEW], raw_token(&hk(r##""x5c":"x""##), &good, NEW)),
        ("header x5c numbers", vec![NEW], raw_token(&hk(r##""x5c":[5]"##), &good, NEW)),
        ("header x5c strings", vec![NEW], raw_token(&hk(r##""x5c":["a","b"]"##), &good, NEW)),
        ("header crit string", vec![NEW], raw_token(&hk(r##""crit":"exp""##), &good, NEW)),
        ("header crit strings", vec![NEW], raw_token(&hk(r##""crit":["exp"]"##), &good, NEW)),
        ("header enc number", vec![NEW], raw_token(&hk(r##""enc":5"##), &good, NEW)),
        ("header enc any string", vec![NEW], raw_token(&hk(r##""enc":"whatever""##), &good, NEW)),
        ("header zip bool", vec![NEW], raw_token(&hk(r##""zip":true"##), &good, NEW)),
        ("header url number", vec![NEW], raw_token(&hk(r##""url":5"##), &good, NEW)),
        ("header nonce array", vec![NEW], raw_token(&hk(r##""nonce":[]"##), &good, NEW)),
        ("header typ number", vec![NEW], raw_token(&hk(r##""typ":5"##), &good, NEW)),
        ("header with byte order mark", vec![NEW], raw_token(&format!("\u{feff}{h}"), &good, NEW)),
        ("payload with byte order mark", vec![NEW], raw_token(&h, &format!("\u{feff}{good}"), NEW)),
        ("stepup token as access", vec![NEW], raw_token(&h, &step_claims, NEW)),
        ("issued stepup as access", vec![NEW], auth::issue_stepup(NEW, Uuid::parse_str(sub).expect("uuid"), 4).expect("stepup")),
    ];
    let access: Vec<Value> = cases
        .iter()
        .map(|(name, keys, token)| {
            let keys_hex: Vec<String> = keys.iter().map(|k| hex::encode(k)).collect();
            json!({"name": name, "keys": keys_hex, "token": token, "result": access_result(keys, token)})
        })
        .collect();
    let sc = |from: &str, to: &str| step_claims.replace(from, to);
    let step_cases: Vec<(&str, Vec<&[u8]>, String)> = vec![
        ("stepup valid", vec![NEW], raw_token(&h, &step_claims, NEW)),
        ("stepup previous key", vec![NEW, OLD], raw_token(&hdr(&kid_old), &step_claims, OLD)),
        ("stepup previous key after rotation", vec![NEW], raw_token(&hdr(&kid_old), &step_claims, OLD)),
        ("stepup with role", vec![NEW], raw_token(&h, &sc("\"exp\"", "\"role\":\"staff_admin\",\"exp\""), NEW)),
        ("stepup no kid", vec![NEW], raw_token(r#"{"alg":"HS256"}"#, &step_claims, NEW)),
        ("access token as stepup", vec![NEW], valid.clone()),
        ("staff access token as stepup", vec![NEW], raw_token(&h, &with("role", r#""staff_admin""#), NEW)),
        ("stepup wrong iss", vec![NEW], raw_token(&h, &sc("\"iss\":\"malkkeum-api\"", "\"iss\":\"evil\""), NEW)),
        ("stepup aud api", vec![NEW], raw_token(&h, &sc("malkkeum-stepup", "malkkeum-api"), NEW)),
        ("stepup old mfa aud", vec![NEW], raw_token(&h, &sc("malkkeum-stepup", "malkkeum-mfa"), NEW)),
        ("stepup aud array", vec![NEW], raw_token(&h, &sc("\"malkkeum-stepup\"", "[\"malkkeum-stepup\"]"), NEW)),
        ("stepup expired", vec![NEW], raw_token(&h, &sc(&FAR.to_string(), "1000"), NEW)),
        ("stepup sub invalid", vec![NEW], raw_token(&h, &sc(sub, "nope"), NEW)),
        ("stepup sub missing", vec![NEW], raw_token(&h, &sc(&format!(r#""sub":"{sub}","#), ""), NEW)),
        ("stepup sub simple form", vec![NEW], raw_token(&h, &sc(sub, &sub.replace('-', "")), NEW)),
        ("stepup iat missing", vec![NEW], raw_token(&h, &sc(",\"iat\":1700000000", ""), NEW)),
        ("stepup iat float", vec![NEW], raw_token(&h, &sc("\"iat\":1700000000", "\"iat\":1.5"), NEW)),
        ("stepup ep missing", vec![NEW], raw_token(&h, &sc(",\"ep\":4", ""), NEW)),
        ("stepup ep null", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":null"), NEW)),
        ("stepup ep negative", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":-3"), NEW)),
        ("stepup ep overflow", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":2147483648"), NEW)),
        ("stepup ep float", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":4.0"), NEW)),
        ("stepup ep string", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":\"4\""), NEW)),
        ("stepup exp float", vec![NEW], raw_token(&h, &sc(&FAR.to_string(), "4102444800.0"), NEW)),
        ("stepup extra claim", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":4,\"x\":[1]"), NEW)),
        ("stepup duplicate ep", vec![NEW], raw_token(&h, &sc("\"ep\":4", "\"ep\":4,\"ep\":5"), NEW)),
        ("stepup header cty number", vec![NEW], raw_token(&hk(r##""cty":5"##), &step_claims, NEW)),
        ("stepup header jwk string", vec![NEW], raw_token(&hk(r##""jwk":"x""##), &step_claims, NEW)),
        ("stepup header x5c string", vec![NEW], raw_token(&hk(r##""x5c":"x""##), &step_claims, NEW)),
        ("stepup payload with byte order mark", vec![NEW], raw_token(&h, &format!("\u{feff}{step_claims}"), NEW)),
        ("stepup jti missing", vec![NEW], raw_token(&h, &sc(",\"jti\":\"0190c1d2-3e4f-7a6b-8c9d-0e1f2a3b4c5d\"", ""), NEW)),
        ("stepup jti invalid", vec![NEW], raw_token(&h, &sc("0190c1d2-3e4f-7a6b-8c9d-0e1f2a3b4c5d", "nope"), NEW)),
        ("stepup jti number", vec![NEW], raw_token(&h, &sc("\"0190c1d2-3e4f-7a6b-8c9d-0e1f2a3b4c5d\"", "7"), NEW)),
        ("stepup jti null", vec![NEW], raw_token(&h, &sc("\"0190c1d2-3e4f-7a6b-8c9d-0e1f2a3b4c5d\"", "null"), NEW)),
        ("stepup jti simple form", vec![NEW], raw_token(&h, &sc("0190c1d2-3e4f-7a6b-8c9d-0e1f2a3b4c5d", "0190c1d23e4f7a6b8c9d0e1f2a3b4c5d"), NEW)),
        ("stepup tampered", vec![NEW], {
            let mut t = raw_token(&h, &step_claims, NEW);
            let last = t.pop().expect("char");
            t.push(if last == 'A' { 'B' } else { 'A' });
            t
        }),
        ("issued stepup", vec![NEW], auth::issue_stepup(NEW, Uuid::parse_str(sub).expect("uuid"), 9).expect("stepup")),
        ("issued access as stepup", vec![NEW], auth::issue_access_epoch(NEW, Uuid::parse_str(sub).expect("uuid"), auth::Role::StaffAdmin, 9).expect("access")),
    ];
    let stepup: Vec<Value> = step_cases
        .iter()
        .map(|(name, keys, token)| {
            let keys_hex: Vec<String> = keys.iter().map(|k| hex::encode(k)).collect();
            let result = auth::verify_stepup(keys, token).ok().map(|(u, ep, jti)| json!({"sub": u.to_string(), "ep": ep, "jti": jti.to_string()}));
            json!({"name": name, "keys": keys_hex, "token": token, "result": result})
        })
        .collect();
    let mut issued = vec![];
    for (role, ep) in [(auth::Role::Customer, 0), (auth::Role::Pro, 0), (auth::Role::Member, 0), (auth::Role::StaffAdmin, 7), (auth::Role::StaffConsultant, -2)] {
        let id = Uuid::now_v7();
        let token = auth::issue_access_epoch(NEW, id, role, ep).expect("issue");
        issued.push(json!({"kind": "access", "secret": hex::encode(NEW), "sub": id.to_string(), "role": role.as_str(), "ep": ep, "token": token}));
    }
    let plain = auth::issue_access(b"jwt-secret-for-tests-0000000000000000", Uuid::now_v7(), auth::Role::Pro).expect("issue");
    issued.push(json!({"kind": "access", "secret": hex::encode(b"jwt-secret-for-tests-0000000000000000"), "role": "pro", "ep": 0, "token": plain}));
    let id = Uuid::now_v7();
    issued.push(json!({"kind": "stepup", "secret": hex::encode(NEW), "sub": id.to_string(), "ep": 6, "token": auth::issue_stepup(NEW, id, 6).expect("stepup")}));
    let kids: Vec<Value> = [&b"jwt-secret-for-tests-0000000000000000"[..], NEW, OLD, "비밀키-비밀키-비밀키-비밀키-비밀키".as_bytes()]
        .iter()
        .map(|s| json!({"secret": hex::encode(s), "kid": auth::key_id(s)}))
        .collect();
    json!({"kids": kids, "issued": issued, "access": access, "stepup": stepup})
}

// ---------------------------------------------------------------- hashes, OTP, phone, password policy, owner codes

fn auth_vectors() -> Value {
    let sha: Vec<Value> = ["", "refresh-token-sample", "한글", &"a".repeat(1000)]
        .iter()
        .map(|s| json!({"input": s, "hex": auth::sha256_hex(s.as_bytes())}))
        .collect();
    let refresh: Vec<Value> = (0..3)
        .map(|_| {
            let (t, h) = auth::new_refresh_token();
            json!({"token": t, "hash": h})
        })
        .collect();
    let mut otp = vec![];
    for key in [&b"pppppppppppppppppppppppppppppppp"[..], b"serversecret", "페퍼".as_bytes(), b""] {
        for (phone, code) in [("01012345678", "123456"), ("0101234567", "000000"), ("", ""), ("01099998888", "999999")] {
            otp.push(json!({"key": hex::encode(key), "phone": phone, "code": code, "hash": auth::otp_hash(key, phone, code)}));
        }
    }
    let phones: Vec<Value> = [
        "010-1234-5678", "+82 10 1234 5678", "02-123-4567", "0101234", "01012345678", "0161234567", "0121234567",
        "8201012345678", "82-10-1234-5678", "011 123 4567", "010123456789", "", "abc", "０１０１２３４５６７８", "01912345678",
        "01512345678", "8282101234567", "82", "8210", "010-1234-567８",
    ]
    .iter()
    .map(|p| json!({"input": p, "result": auth::normalize_phone(p)}))
    .collect();
    let names: Vec<Value> = ["김지은", "남궁민수", "이준", "김", "", "John Smith", "😀😀😀"]
        .iter()
        .map(|n| json!({"input": n, "result": auth::mask_name(n)}))
        .collect();
    let breached: Vec<&str> = include_str!("../../../../backend/crates/api/src/data/breached_passwords.txt").lines().filter(|l| l.len() >= 12).take(5).collect();
    let mut pw_inputs: Vec<String> = vec![
        "short-pass1", "Password", "MasterBaiting", "contortionists", "correct horse battery", "aaaaaaaaaaaaaaaa",
        "123456789012", "12345678901", "가나다라마바사아자차카타", "가나다라마바사아자차카", "ΣΑΣΑΣΑΣΑΣΑΣΑ", "İİİİİİİİİİİİ",
        "😀😀😀😀😀😀😀😀😀😀😀😀", "😀😀😀😀😀😀😀😀😀😀😀",
    ]
    .into_iter()
    .map(String::from)
    .collect();
    pw_inputs.push("가".repeat(100));
    pw_inputs.push("a".repeat(256));
    pw_inputs.push("a".repeat(257));
    pw_inputs.push("가".repeat(85));
    pw_inputs.push("가".repeat(86));
    for b in breached {
        pw_inputs.push(b.to_string());
        pw_inputs.push(b.to_uppercase());
    }
    let policy: Vec<Value> = pw_inputs
        .iter()
        .map(|p| json!({"input": p, "result": auth::check_password_policy(p).err().unwrap_or("ok")}))
        .collect();
    let codes: Vec<Value> = (0..5)
        .map(|_| {
            let c = owner::new_code();
            json!({"code": c, "hash": owner::code_hash(&c)})
        })
        .collect();
    let normalize: Vec<Value> = ["abcd-efgh-ijkl-mnop", "ABCD EFGH IJKL MNOP", " a-b_c.d ", "ä1ß2", "", "ＡＢ12"]
        .iter()
        .map(|c| json!({"input": c, "normalized": owner::normalize_code(c), "hash": owner::code_hash(c)}))
        .collect();
    let masks: Vec<Value> = ["01012345678", "0101", "0101234567", "010123456789", "01012345６78", "abcdefghij"]
        .iter()
        .map(|p| json!({"input": p, "result": owner::mask_phone(p)}))
        .collect();
    json!({"sha256": sha, "refresh": refresh, "otp_hash": otp, "phones": phones, "mask_name": names,
        "password_policy": policy, "owner_codes": codes, "code_normalize": normalize, "mask_phone": masks})
}

// ---------------------------------------------------------------- signed file URLs

fn upload_vectors() -> Value {
    let url_keys: Vec<Value> = [K7, K9, kseq()]
        .iter()
        .map(|k| json!({"data_key": hex::encode(k), "url_key": hex::encode(hmac256(k, b"malkkeum/file-urls/v1"))}))
        .collect();
    let key: [u8; 32] = hmac256(&K7, b"malkkeum/file-urls/v1");
    let name = "0123456789abcdef0123456789abcdef.jpg";
    let mut signs = vec![];
    for (n, exp) in [(name, 1_800_003_600i64), (name, 0), (name, -3600), ("a.png", 1_800_007_200), ("한글.jpg", 5)] {
        signs.push(json!({"key": hex::encode(key), "name": n, "exp": exp, "sig": uploads::sign(&key, n, exp)}));
    }
    let good = uploads::sign(&key, name, 1_800_003_600);
    let verify_cases: Vec<(&str, i64, String, i64)> = vec![
        ("valid", 1_800_003_600, good.clone(), 1_800_000_000),
        ("at expiry", 1_800_003_600, good.clone(), 1_800_003_600),
        ("past expiry", 1_800_003_600, good.clone(), 1_800_003_601),
        ("uppercase hex", 1_800_003_600, good.to_uppercase(), 1_800_000_000),
        ("wrong exp", 1_800_007_200, good.clone(), 1_800_000_000),
        ("truncated", 1_800_003_600, good[..62].to_string(), 1_800_000_000),
        ("odd length", 1_800_003_600, good[..63].to_string(), 1_800_000_000),
        ("not hex", 1_800_003_600, "zz".repeat(32), 1_800_000_000),
        ("empty", 1_800_003_600, String::new(), 1_800_000_000),
        ("flipped", 1_800_003_600, format!("{}{}", &good[..63], if good.ends_with('0') { '1' } else { '0' }), 1_800_000_000),
    ];
    let verify: Vec<Value> = verify_cases
        .into_iter()
        .map(|(n, exp, sig, now)| json!({"name": n, "key": hex::encode(key), "file": name, "exp": exp, "sig": sig, "now": now,
            "result": uploads::verify(&key, name, exp, &sig, now)}))
        .collect();
    let buckets: Vec<Value> = [0i64, 1, 3599, 3600, 3601, 1_800_000_000, -1, -3600, -3601]
        .iter()
        .map(|n| json!({"now": n, "exp": uploads::expiry_bucket(*n)}))
        .collect();
    let names: Vec<Value> = [
        name, "a.png", "a.webp", "a.heic", "a.gif", "a.JPG", ".jpg", "a..jpg", "a/b.jpg", "a\\b.jpg", "a b.jpg", "a-b_c.d.jpg",
        "jpg", "", "한글.jpg", &format!("{}.jpg", "a".repeat(96)), &format!("{}.jpg", "a".repeat(97)), "a.jpg.", "..jpg",
    ]
    .iter()
    .map(|n| json!({"name": n, "result": uploads::safe_name(n)}))
    .collect();
    // sign_urls over a JSON document, with a Config read from env.
    // SAFETY: single-threaded at this point; nothing else reads the environment concurrently.
    unsafe {
        std::env::set_var("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x");
        std::env::set_var("JWT_SECRET", "jwt-secret-for-tests-0000000000000000");
        std::env::set_var("DATA_KEY", hex::encode(K7));
        std::env::set_var("PUBLIC_BASE_URL", "https://api.example.kr");
    }
    let config = api::config::Config::from_env().expect("config");
    let doc = json!({
        "url": "/files/0123456789abcdef0123456789abcdef.jpg",
        "image_url": "https://api.example.kr/files/0123456789abcdef0123456789abcdef.png",
        "logo_url": "https://other.example/files/0123456789abcdef0123456789abcdef.png",
        "photo": "/files/../etc/passwd.jpg",
        "photos": ["/files/a.webp", "/files/b.gif", 5, null, {"url": "/files/c.jpg"}],
        "before": ["/files/d.heic"],
        "after": "/files/e.png?x=1",
        "before_photos": [["/files/f.jpg"]],
        "after_photos": {"nested": "/files/g.jpg", "photo": "/files/h.jpg"},
        "note": "/files/i.jpg",
        "items": [{"photo": "/files/j.jpg", "text": "/files/k.jpg"}],
        "url_list": "/files/l.jpg",
        "URL": "/files/m.jpg",
        "image": "/files/n.jpg"
    });
    let (now, out) = loop {
        let before = chrono::Utc::now().timestamp();
        let mut v = doc.clone();
        uploads::sign_urls(&config, &mut v);
        let after = chrono::Utc::now().timestamp();
        if uploads::expiry_bucket(before) == uploads::expiry_bucket(after) {
            break (before, v);
        }
    };
    json!({"url_keys": url_keys, "sign": signs, "verify": verify, "expiry": buckets, "safe_name": names,
        "sign_urls": {"data_key": hex::encode(K7), "public_base_url": "https://api.example.kr", "now": now, "input": doc, "output": out}})
}

// ---------------------------------------------------------------- IP text forms, rate-limit buckets, lockout keys

fn net_vectors() -> Value {
    let inputs = [
        "1.2.3.4", "01.2.3.4", "1.2.3", "1.2.3.4.5", "256.1.1.1", "0.0.0.0", "255.255.255.255", "1.2.3.4 ", " 1.2.3.4", "1.2.3.-4",
        "1.2.3.+4", "1..3.4", "::", "::1", "0:0:0:0:0:0:0:1", "::ffff:1.2.3.4", "::ffff:0102:0304", "::1.2.3.4", "2001:db8::1",
        "2001:DB8::1", "2001:0db8:0000:0000:0000:0000:0000:0001", "2001:db8:0:0:1:0:0:1", "2001:db8:0:1:1:1:1:1",
        "2001:0:0:1:0:0:0:1", "fe80::1%eth0", "[::1]", "::ffff:127.0.0.1", "1::", "1:2:3:4:5:6:7::", "::2:3:4:5:6:7:8",
        "1:2:3:4:5:6:7:8", "1:2:3:4:5:6:7:8:9", "1::2::3", "", ":", ":::", "::ffff:1.2.3.04", "64:ff9b::1.2.3.4", "::ffff:ffff:1.2.3.4",
        "1:2:3:4:5:6:1.2.3.4", "1:2:3:4:5:6:7:1.2.3.4", "0000:0000::1", "00000::1", "::ffff:0:1.2.3.4", "::0:ffff:1.2.3.4",
        "1:2:3:4:5:6::8", "1:0:0:0:0:0:0:0", "0:0:0:0:0:0:0:0", "::ffff:0.0.0.0", "::ffff:abcd", "abcd::ef01:2345",
        "ABCD:EF01::", "1.2.3.4/24", "localhost", "0x7f.0.0.1", "127.1", "::ffff:1.2.3", "1:2:3:4:5:6:7:8:", ":1:2:3:4:5:6:7",
        "::fffe:1.2.3.4", "0:0:0:0:0:ffff:102:304", "::1:0:0:0", "1:0:0:2:0:0:0:3", "1:0:0:0:2:0:0:3",
    ];
    let ips: Vec<Value> = inputs
        .iter()
        .map(|s| match s.parse::<IpAddr>() {
            Ok(ip) => json!({"input": s, "display": ip.to_string(), "canonical": ip.to_canonical().to_string(), "network": ratelimit::network_of(ip)}),
            Err(_) => json!({"input": s, "display": null}),
        })
        .collect();
    let fwd: Vec<Value> = [
        "203.0.113.9", "1.1.1.1, 10.2.3.4", "2001:db8::1", "1.1.1.1, not-an-ip", "", " , ", "1.1.1.1,", "1.1.1.1 ,  2.2.2.2  ",
        "[2001:db8::1]", "1.2.3.4:80", "\t1.2.3.4", "1.2.3.4\t", "1.1.1.1,::ffff:1.2.3.4", "a,b,,", "1.2.3.4\u{a0}", "\u{3000}1.2.3.4",
    ]
    .iter()
    .map(|h| json!({"header": h, "result": ratelimit::forwarded_ip(h).map(|ip| ip.to_string())}))
    .collect();
    let peer4: IpAddr = "10.0.0.7".parse().expect("ip");
    let peer6: IpAddr = "::ffff:10.0.0.8".parse().expect("ip");
    let mut client = vec![];
    for peer in [Some(peer4), Some(peer6), None] {
        for xff in [Some("198.51.100.4"), Some("junk"), None, Some("1.1.1.1, 2001:db8::5")] {
            for trusted in [true, false] {
                client.push(json!({"peer": peer.map(|p| p.to_string()), "xff": xff, "trusted": trusted,
                    "result": ratelimit::client_ip(peer, xff, trusted).to_string()}));
            }
        }
    }
    let buckets: Vec<Value> = [
        "/v1/auth/otp", "/v1/auth/social", "/v1/auth", "/v1/authors", "/v1/auth/", "/v1/uploads", "/v1/uploads/extra", "/v1/uploads/",
        "/v1/bookings", "/health", "/v1/client-errors", "/v1/events", "/v1/address/search", "/v1/webhooks/toss",
        "/v1/webhooks/tosspayments", "/v1/webhooks/portone", "/v1/events/extra", "/V1/AUTH/otp", "/v1/auth%2Fotp", "",
    ]
    .iter()
    .map(|p| json!({"path": p, "bucket": format!("{:?}", ratelimit::bucket_for(p))}))
    .collect();
    let mut keys = vec![];
    let ips_for_keys: Vec<IpAddr> = ["10.0.0.1", "2001:db8::1", "::ffff:10.0.0.1", "::1"].iter().map(|s| s.parse().expect("ip")).collect();
    for kind in ["otp", "staff", "owner", "member"] {
        for ip in &ips_for_keys {
            for account in [
                "  Mixed@X.test ", "ÄÖÜ@X.TEST", "İstanbul", "ΣΑΣ", "\u{a0}a\u{a0}", "\u{200b}a", "\u{3000}a\u{3000}", "\u{85}a\u{1680}", "",
                "0190F3A2-7B1C-7CDE-8F00-112233445566", "ǅ", "ẞ", "\tTab\n",
            ] {
                let ks: Vec<Value> = lockout::keys(kind, *ip, account)
                    .into_iter()
                    .map(|k| json!({"name": k.name, "free": k.free, "refuse": k.refuse}))
                    .collect();
                keys.push(json!({"kind": kind, "ip": ip.to_string(), "account": account, "keys": ks}));
            }
        }
    }
    let mut backoff = vec![];
    for free in [0u32, 5, 15] {
        for fails in (0..=40u32).chain([u32::MAX - 1, u32::MAX]) {
            backoff.push(json!({"fails": fails, "free": free, "secs": lockout::backoff(fails, free).as_secs()}));
        }
    }
    // The sign-in code budget keys (routes/auth.rs::otp_network_admit): the canonical address and its network.
    let otp_keys: Vec<Value> = inputs
        .iter()
        .filter_map(|s| s.parse::<IpAddr>().ok())
        .map(|ip| {
            let c = ip.to_canonical();
            json!({"ip": ip.to_string(), "ip_key": format!("{}ip:{c}", ratelimit::OTP_KEY_PREFIX),
                "net_key": format!("{}net:{}", ratelimit::OTP_KEY_PREFIX, ratelimit::network_of(c))})
        })
        .collect();
    json!({"ips": ips, "forwarded": fwd, "client_ip": client, "buckets": buckets, "lockout_keys": keys, "backoff": backoff, "otp_keys": otp_keys})
}

// ---------------------------------------------------------------- check artefacts made by Java

// ---- phase 8: MKB1 backup stream, SigV4, S3 listing, MKK1 keys bundle ----

/// The drill plaintext of `len` bytes: (i % 251).
fn pattern(len: usize) -> Vec<u8> {
    (0..len).map(|i| (i % 251) as u8).collect()
}

fn mkb1_open(key: &[u8; 32], data: &[u8]) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    backup::decrypt_stream(key, data, &mut out).ok().map(|()| out)
}

/// Applies one mutation the Java test replays on the same base file.
fn mutate(base: &[u8], op: &Value) -> Vec<u8> {
    let mut b = base.to_vec();
    let at = |k: &str| op[k].as_u64().expect("int") as usize;
    match op["op"].as_str().expect("op") {
        "flip" => b[at("at")] ^= 1,
        "set" => b[at("at")] = op["byte"].as_u64().expect("byte") as u8,
        "truncate" => b.truncate(at("len")),
        "append" => b.push(op["byte"].as_u64().expect("byte") as u8),
        "swap_frames" => {
            // the first two frames: header 12 bytes, each frame 5 + len
            let f0 = 5 + u32::from_be_bytes(base[13..17].try_into().expect("len")) as usize;
            let f1 = 5 + u32::from_be_bytes(base[12 + f0 + 1..12 + f0 + 5].try_into().expect("len")) as usize;
            b = [&base[..12], &base[12 + f0..12 + f0 + f1], &base[12..12 + f0], &base[12 + f0 + f1..]].concat();
        }
        other => panic!("unknown op {other}"),
    }
    b
}

type SigCase<'a> = (&'a str, &'a str, &'a str, &'a str, &'a str, &'a str, &'a str, &'a str, Vec<(&'a str, &'a str)>, &'a str, &'a str);

fn backup_vectors() -> Value {
    let file_keys: Vec<Value> = [K7, K9, kseq()]
        .iter()
        .map(|k| json!({"data_key": hex::encode(k), "file_key": hex::encode(backup::file_key(k))}))
        .collect();
    let key = backup::file_key(&K9);
    let mut sealed = vec![];
    for len in [0usize, 1, 5, 65_535, 65_536, 65_537, 2 * 65_536 + 17] {
        let mut out = Vec::new();
        backup::encrypt_stream(&key, pattern(len).as_slice(), &mut out).expect("seal");
        assert_eq!(mkb1_open(&key, &out).expect("open"), pattern(len));
        sealed.push(json!({"data_key": hex::encode(K9), "len": len, "sealed": STANDARD.encode(&out)}));
    }
    // Verdicts on damaged copies of a three-frame file (2 * 64 KiB + 17 bytes).
    let mut base = Vec::new();
    backup::encrypt_stream(&key, pattern(2 * 65_536 + 17).as_slice(), &mut base).expect("seal");
    let n = base.len() as u64;
    let ops = [
        json!({"op": "flip", "at": 0}),
        json!({"op": "flip", "at": 5}),
        json!({"op": "flip", "at": 12}),
        json!({"op": "flip", "at": 14}),
        json!({"op": "flip", "at": 20}),
        json!({"op": "flip", "at": n - 1}),
        json!({"op": "set", "at": 12, "byte": 2}),
        json!({"op": "set", "at": 12, "byte": 1}),
        json!({"op": "set", "at": 13, "byte": 1}),
        json!({"op": "truncate", "len": 0}),
        json!({"op": "truncate", "len": 11}),
        json!({"op": "truncate", "len": 12}),
        json!({"op": "truncate", "len": 16}),
        json!({"op": "truncate", "len": n - 40}),
        json!({"op": "truncate", "len": n - 1}),
        json!({"op": "append", "byte": 0}),
        json!({"op": "swap_frames"}),
    ];
    let damaged: Vec<Value> = ops
        .iter()
        .map(|op| json!({"mutation": op, "opens": mkb1_open(&key, &mutate(&base, op)).is_some()}))
        .collect();
    let wrong_key = mkb1_open(&backup::file_key(&K7), &base).is_some();

    // SigV4: the AWS documented cases plus the request shapes the backup client sends.
    let empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    let body = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
    let cases: Vec<SigCase> = vec![
        ("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "us-east-1", "service", "GET", "/", "", "20150830T123600Z",
            vec![("host", "example.amazonaws.com"), ("x-amz-date", "20150830T123600Z")], empty, "aws get-vanilla"),
        ("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "us-east-1", "s3", "GET", "/test.txt", "", "20130524T000000Z",
            vec![("host", "examplebucket.s3.amazonaws.com"), ("range", "bytes=0-9"), ("x-amz-content-sha256", empty), ("x-amz-date", "20130524T000000Z")],
            empty, "aws s3 get object"),
        ("AKIAKEYS", "secret/with+chars", "auto", "s3", "PUT", "/bkt/malkkeum/db-20261126-033000.sql.gz.enc", "", "20261126T033012Z",
            vec![("content-length", "1048576"), ("host", "acc.r2.cloudflarestorage.com"), ("x-amz-content-sha256", body), ("x-amz-date", "20261126T033012Z")],
            body, "static key put"),
        ("ASIAROLE", "role-secret", "ap-northeast-2", "s3", "PUT", "/dahae-bkt/malkkeum/db%201.enc", "", "20261126T033012Z",
            vec![("content-length", "4"), ("host", "s3.ap-northeast-2.amazonaws.com"), ("if-none-match", "*"), ("x-amz-content-sha256", empty),
                ("x-amz-date", "20261126T033012Z"), ("x-amz-security-token", "  session/token+== ")],
            empty, "role create-only put with token"),
        ("AKIAKEYS", "secret", "kr-standard", "s3", "GET", "/bkt", "list-type=2&prefix=malkkeum%2F", "20261126T000000Z",
            vec![("host", "kr.object.ncloudstorage.com"), ("x-amz-content-sha256", empty), ("x-amz-date", "20261126T000000Z")], empty, "listing"),
        ("AKIAKEYS", "secret", "us-west-004", "s3", "PUT", "/bkt/malkkeum/uploads-1.tar.gz.enc", "partNumber=3&uploadId=VXBs.a_1-2%2Fx%2B", "20261126T000000Z",
            vec![("content-length", "67108864"), ("host", "s3.us-west-004.backblazeb2.com"), ("x-amz-content-sha256", empty), ("x-amz-date", "20261126T000000Z")],
            empty, "multipart part"),
        ("AKIAKEYS", "secret", "us-east-1", "s3", "POST", "/bkt/malkkeum/uploads-1.tar.gz.enc", "uploads=", "20261126T000000Z",
            vec![("host", "s3.amazonaws.com"), ("x-amz-content-sha256", empty), ("x-amz-date", "20261126T000000Z")], empty, "multipart start"),
        ("AKIAKEYS", "비밀", "us-east-1", "s3", "DELETE", "/bkt/malkkeum/%ED%95%9C.enc", "", "20261126T000000Z",
            vec![("host", "\tspaced.example.com  "), ("x-amz-content-sha256", empty), ("x-amz-date", "20261126T000000Z")], empty, "trimmed values, utf-8 secret"),
    ];
    let sigv4: Vec<Value> = cases
        .into_iter()
        .map(|(access, secret, region, service, method, uri, query, date, headers, hash, what)| {
            let c = backup::Sigv4 { access, secret, region, service };
            let auth = backup::authorization(&c, method, uri, query, &headers, hash, date);
            json!({"what": what, "access": access, "secret": secret, "region": region, "service": service, "method": method,
                "canonical_uri": uri, "query": query, "amz_date": date, "payload_hash": hash,
                "headers": headers.iter().map(|(k, v)| json!([k, v])).collect::<Vec<_>>(), "authorization": auth})
        })
        .collect();
    let signing_keys: Vec<Value> = [
        ("wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "20120215", "us-east-1", "iam"),
        ("secret", "20261126", "ap-northeast-2", "s3"),
    ]
    .iter()
    .map(|(s, d, r, v)| json!({"secret": s, "date": d, "region": r, "service": v, "key": hex::encode(backup::signing_key(s, d, r, v))}))
    .collect();

    let listings = [
        "<ListBucketResult><Contents><Key>malkkeum/a.enc</Key><LastModified>2026-11-10T18:30:00.000Z</LastModified></Contents></ListBucketResult>",
        "<ListBucketResult></ListBucketResult>",
        "",
        "<ListBucketResult><Contents><Key>malkkeum/a.enc</Key></Contents></ListBucketResult>",
        "<ListBucketResult><Contents><Key>malkkeum/a.enc</Key><LastModified>not a time</LastModified></Contents></ListBucketResult>",
        "<Contents><Key>malkkeum/x&amp;y.enc</Key><LastModified>2026-11-10T18:30:00+09:00</LastModified></Contents><Contents><Key>b</Key><LastModified>2026-01-01T00:00:00.123456789Z</LastModified></Contents>",
        "<ListBucketResult><Contents><Key>malkkeum/a.enc</Key><LastModified>2026-11-10T18:30:00Z</LastModified></Contents><Contents>",
        "<Contents><LastModified>2026-11-10T18:30:00Z</LastModified><Key>k</Key></Contents>",
    ];
    let parsed: Vec<Value> = listings
        .iter()
        .map(|x| {
            let r = backup::parse_listing(x)
                .map(|v| v.iter().map(|(k, at)| json!([k, at.timestamp(), at.timestamp_subsec_nanos()])).collect::<Vec<_>>());
            json!({"xml": x, "parsed": r})
        })
        .collect();
    json!({"file_keys": file_keys, "sealed": sealed, "damaged": damaged, "damaged_wrong_key_opens": wrong_key,
        "sigv4": sigv4, "signing_keys": signing_keys, "listings": parsed})
}

/// PBKDF2-HMAC-SHA256, one block, 600 000 rounds over the canonical passphrase (keys_bundle.rs::derive is private;
/// this builds bundles with crafted plaintexts so the Rust `open` verdict on each can be recorded).
fn pbkdf2_600k(pass: &str, salt: &[u8]) -> [u8; 32] {
    let canonical: String = pass.chars().filter(char::is_ascii_alphanumeric).map(|c| c.to_ascii_uppercase()).collect();
    let base = <Hmac<sha2::Sha256> as KeyInit>::new_from_slice(canonical.as_bytes()).expect("hmac");
    let mut first = base.clone();
    first.update(salt);
    first.update(&1u32.to_be_bytes());
    let mut u: [u8; 32] = first.finalize().into_bytes().into();
    let mut out = u;
    for _ in 1..600_000 {
        let mut mac = base.clone();
        mac.update(&u);
        u = mac.finalize().into_bytes().into();
        for (o, b) in out.iter_mut().zip(u) {
            *o ^= b;
        }
    }
    out
}

fn mkk1_with(key: &[u8; 32], salt: &[u8; 16], nonce: &[u8; 12], plain: &[u8]) -> Vec<u8> {
    let ct = <Aes256Gcm as aes_gcm::KeyInit>::new(Key::<Aes256Gcm>::from_slice(key))
        .encrypt(Nonce::from_slice(nonce), Payload { msg: plain, aad: b"MKK1" })
        .expect("gcm");
    [b"MKK1".as_slice(), salt, nonce, &ct].concat()
}

fn keys_vectors() -> Value {
    const PASS: &str = "ABCD-EFGH-JKLM-NPQR-STUV";
    let salt: [u8; 16] = std::array::from_fn(|i| i as u8);
    let nonce: [u8; 12] = std::array::from_fn(|i| (i + 100) as u8);
    let derived = pbkdf2_600k(PASS, &salt);
    let secrets: [&[u8]; 3] = [b"jwt-secret-for-tests-0000000000000000", "한글 비밀 🔑 with spaces ".as_bytes(), b"x"];
    let mut sealed = vec![];
    for (i, secret) in secrets.iter().enumerate() {
        let data_key = if i == 0 { K7 } else { kseq() };
        let keys = keys_bundle::Keys::from_parts(data_key, secret).expect("keys");
        let pass = keys_bundle::new_passphrase();
        let bundle = keys_bundle::seal(&keys, &pass).expect("seal");
        sealed.push(json!({"passphrase": pass, "bundle": STANDARD.encode(&bundle), "lines": keys.lines()}));
    }
    let hexk = hex::encode(K7);
    let plains: Vec<String> = vec![
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":"abc"}}"#),
        format!(r#"{{"JWT_SECRET":"abc","DATA_KEY":"{hexk}"}}"#),
        format!(r#" {{ "DATA_KEY" : "{hexk}" , "JWT_SECRET" : "abc" }} "#),
        format!(r#"["{hexk}","abc"]"#),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":"abc","EXTRA":1}}"#),
        format!(r#"{{"DATA_KEY":"{hexk}","DATA_KEY":"{hexk}","JWT_SECRET":"abc"}}"#),
        format!(r#"{{"DATA_KEY":"{hexk}"}}"#),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":null}}"#),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":"a\nb"}}"#),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":""}}"#),
        format!(r#"{{"DATA_KEY":"{}","JWT_SECRET":"abc"}}"#, hexk.to_uppercase()),
        format!(r#"{{"DATA_KEY":"{}","JWT_SECRET":"abc"}}"#, &hexk[..62]),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":"abc"}} x"#),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":"é🔑"}}"#),
        format!(r#"["{hexk}","abc","more"]"#),
        format!(r#"{{"data_key":"{hexk}","jwt_secret":"abc"}}"#),
        format!(r#"{{"DATA_KEY":"{hexk}","JWT_SECRET":"abc"}}"#).replace("abc", "\\ud83d"),
    ];
    let crafted: Vec<Value> = plains
        .iter()
        .map(|p| {
            let bundle = mkk1_with(&derived, &salt, &nonce, p.as_bytes());
            let r = keys_bundle::open(&bundle, PASS).ok().map(|k| k.lines());
            json!({"plaintext": p, "bundle": STANDARD.encode(&bundle), "lines": r})
        })
        .collect();
    // The first plaintext in other byte encodings: from_slice takes UTF-8 without a byte order mark only.
    let utf16 = |be: bool| -> Vec<u8> { plains[0].encode_utf16().flat_map(|u| if be { u.to_be_bytes() } else { u.to_le_bytes() }).collect() };
    let utf32 = |be: bool| -> Vec<u8> { plains[0].chars().flat_map(|c| if be { (c as u32).to_be_bytes() } else { (c as u32).to_le_bytes() }).collect() };
    let encodings: Vec<(&str, Vec<u8>)> = vec![
        ("utf-8", plains[0].as_bytes().to_vec()),
        ("utf-8 with bom", [b"\xEF\xBB\xBF".as_slice(), plains[0].as_bytes()].concat()),
        ("utf-16le", utf16(false)),
        ("utf-16be", utf16(true)),
        ("utf-16le with bom", [[0xFF, 0xFE].as_slice(), &utf16(false)].concat()),
        ("utf-32le", utf32(false)),
        ("utf-32be", utf32(true)),
        ("invalid utf-8 in secret", plains[0].replace("abc", "a#c").bytes().map(|b| if b == b'#' { 0xC3 } else { b }).collect()),
        ("utf-8 encoded surrogate in secret", plains[0].replace("abc", "a#c").bytes().flat_map(|b| if b == b'#' { vec![0xED, 0xA0, 0xBD] } else { vec![b] }).collect()),
    ];
    let crafted_bytes: Vec<Value> = encodings
        .iter()
        .map(|(what, p)| {
            let bundle = mkk1_with(&derived, &salt, &nonce, p);
            let r = keys_bundle::open(&bundle, PASS).ok().map(|k| k.lines());
            json!({"what": what, "bundle": STANDARD.encode(&bundle), "lines": r})
        })
        .collect();
    let good = mkk1_with(&derived, &salt, &nonce, plains[0].as_bytes());
    let mut too_big = good.clone();
    too_big.resize(4097, 0);
    let mut flipped = good.clone();
    let last = flipped.len() - 1;
    flipped[last] ^= 1;
    let mut magic = good.clone();
    magic[0] = b'X';
    let verdict = |what: &str, b: &[u8], p: &str| json!({"what": what, "bundle": STANDARD.encode(b), "passphrase": p, "opens": keys_bundle::open(b, p).is_ok()});
    let verdicts = vec![
        verdict("loose passphrase", &good, "abcd efgh-jklm-npqr-stuv"),
        verdict("wrong passphrase", &good, "ABCD-EFGH-JKLM-NPQR-STUW"),
        verdict("non-ascii ignored", &good, "ÀBCD-EFGH-JKLM-NPQR-STUV한"),
        verdict("flipped tag", &flipped, PASS),
        verdict("bad magic", &magic, PASS),
        verdict("header only", &good[..32], PASS),
        verdict("over 4096", &too_big, PASS),
    ];
    json!({"kat": {"passphrase": PASS, "salt": hex::encode(salt), "key": hex::encode(derived)}, "sealed": sealed, "crafted": crafted, "crafted_bytes": crafted_bytes, "verdicts": verdicts})
}

fn check(file: &str) -> i32 {
    let v: Value = serde_json::from_str(&std::fs::read_to_string(file).expect("read")).expect("json");
    let mut failed = 0;
    let mut ok = 0;
    let mut expect = |cond: bool, what: String| {
        if cond {
            ok += 1;
        } else {
            failed += 1;
            eprintln!("FAIL {what}");
        }
    };
    let keys_of = |e: &Value| -> Vec<Vec<u8>> { e["keys"].as_array().expect("keys").iter().map(|k| hex::decode(k.as_str().expect("k")).expect("hex")).collect() };
    for e in v["jwt_access"].as_array().into_iter().flatten() {
        let keys = keys_of(e);
        let refs: Vec<&[u8]> = keys.iter().map(Vec::as_slice).collect();
        let r = access_result(&refs, e["token"].as_str().expect("t"));
        expect(r["sub"] == e["sub"] && r["role"] == e["role"] && r["ep"] == e["ep"], format!("jwt access {e}"));
    }
    for e in v["jwt_stepup"].as_array().into_iter().flatten() {
        let keys = keys_of(e);
        let refs: Vec<&[u8]> = keys.iter().map(Vec::as_slice).collect();
        let token = e["token"].as_str().expect("t");
        // A Java-made token must carry a jti Rust decodes (required since 96425955); the id itself is random.
        let r = auth::verify_stepup(&refs, token).ok().map(|(u, ep, _jti)| json!({"sub": u.to_string(), "ep": ep}));
        expect(r == Some(json!({"sub": e["sub"], "ep": e["ep"]})), format!("jwt stepup {e}"));
        expect(auth::verify_access(&refs, token).is_err(), format!("jwt stepup refused as access {e}"));
    }
    for e in v["argon2"].as_array().into_iter().flatten() {
        let (pw, phc) = (e["password"].as_str().expect("pw"), e["phc"].as_str().expect("phc"));
        expect(auth::verify_password(pw, phc), format!("argon2 {phc}"));
        expect(!auth::verify_password(&format!("{pw}x"), phc), format!("argon2 wrong pw {phc}"));
    }
    for e in v["field"].as_array().into_iter().flatten() {
        let key: [u8; 32] = hex::decode(e["key"].as_str().expect("k")).expect("hex").try_into().expect("32");
        let r = crypto::decrypt(&key, e["aad"].as_str().expect("aad"), e["encoded"].as_str().expect("enc"));
        expect(r.as_deref() == e["plaintext"].as_str(), format!("field {e}"));
    }
    for e in v["codes"].as_array().into_iter().flatten() {
        expect(owner::code_hash(e["code"].as_str().expect("c")) == e["hash"].as_str().expect("h"), format!("code {e}"));
    }
    for e in v["mkb1"].as_array().into_iter().flatten() {
        let key: [u8; 32] = hex::decode(e["data_key"].as_str().expect("k")).expect("hex").try_into().expect("32");
        let sealed = STANDARD.decode(e["sealed"].as_str().expect("sealed")).expect("b64");
        let len = e["len"].as_u64().expect("len") as usize;
        expect(mkb1_open(&backup::file_key(&key), &sealed) == Some(pattern(len)), format!("mkb1 len {len}"));
    }
    for e in v["mkk1"].as_array().into_iter().flatten() {
        let bundle = STANDARD.decode(e["bundle"].as_str().expect("bundle")).expect("b64");
        let r = keys_bundle::open(&bundle, e["passphrase"].as_str().expect("p")).ok().map(|k| k.lines());
        expect(r.as_deref() == e["lines"].as_str(), format!("mkk1 {}", e["passphrase"]));
    }
    for e in v["toss_jwe"].as_array().into_iter().flatten() {
        let key = api::providers::toss_jwe::key_bytes(e["key"].as_str().expect("k")).expect("key");
        let r = api::providers::toss_jwe::open(&key, e["jwe"].as_str().expect("jwe")).ok().map(|v| v.to_string());
        expect(r.as_deref() == e["plaintext"].as_str(), format!("toss jwe {e}"));
    }
    println!("checked {ok} ok, {failed} failed");
    i32::from(failed > 0)
}
