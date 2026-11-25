// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

use super::*;

fn obj(v: Value) -> Map<String, Value> {
    v.as_object().cloned().unwrap()
}

const KEY: [u8; 32] = [7; 32];

#[test]
fn solapi_sender_is_normalised_to_digits() {
    let v = json!({"api_key": "k", "api_secret": "s", "sender": "02-1234-5678"});
    let out = apply(&Integrations::default(), Section::Solapi, &obj(v)).unwrap();
    assert_eq!(out.solapi.unwrap().sender, "0212345678");
    let short = json!({"api_key": "k", "api_secret": "s", "sender": "12"});
    assert_eq!(
        apply(&Integrations::default(), Section::Solapi, &obj(short)).unwrap_err(),
        Invalid("invalid_sender")
    );
}

#[test]
fn solapi_template_keys_must_be_known_alert_keys() {
    let ok = json!({"api_key": "k", "api_secret": "s", "sender": "0212345678", "templates": {"booking.arrival": "T1"}});
    assert!(apply(&Integrations::default(), Section::Solapi, &obj(ok)).is_ok());
    let typo = json!({"api_key": "k", "api_secret": "s", "sender": "0212345678", "templates": {"booking.arival": "T1"}});
    assert_eq!(
        apply(&Integrations::default(), Section::Solapi, &obj(typo)).unwrap_err(),
        Invalid("unknown_template_key")
    );
}

#[test]
fn push_needs_a_real_key_file() {
    let bad = json!({"service_account": "{\"project_id\":\"p\",\"client_email\":\"e\",\"private_key\":\"x\"}"});
    assert_eq!(
        apply(&Integrations::default(), Section::Push, &obj(bad)).unwrap_err(),
        Invalid("invalid_service_account")
    );
    let good = json!({"service_account": {"project_id": "p", "client_email": "a@p.iam", "private_key": "-----BEGIN PRIVATE KEY-----\nx"}});
    assert!(apply(&Integrations::default(), Section::Push, &obj(good)).unwrap().fcm.is_some());
}

#[test]
fn google_accepts_comma_list_or_array() {
    let out = apply(&Integrations::default(), Section::Google, &obj(json!({"client_ids": "a.apps, b.apps"}))).unwrap();
    assert_eq!(out.google_client_ids, vec!["a.apps", "b.apps"]);
    let out = apply(&Integrations::default(), Section::Apple, &obj(json!({"client_ids": ["com.x"]}))).unwrap();
    assert_eq!(out.apple_client_ids, vec!["com.x"]);
    assert!(out.apple_signin.is_none(), "key fields are optional");
}

#[test]
fn apple_key_fields_go_together_and_must_parse() {
    let pem = include_str!("../providers/testdata/test_only_ec.p8");
    let full = json!({"client_ids": "com.x", "team_id": "TEAM123456", "key_id": "KEY1234567", "private_key": pem});
    let out = apply(&Integrations::default(), Section::Apple, &obj(full.clone())).unwrap();
    assert_eq!(out.apple_signin.as_ref().map(|k| k.key_id.as_str()), Some("KEY1234567"));
    let mut partial = full.clone();
    partial["private_key"] = json!("");
    assert_eq!(
        apply(&Integrations::default(), Section::Apple, &obj(partial)).unwrap_err(),
        Invalid("missing_field")
    );
    let mut bad = full;
    bad["private_key"] = json!("-----BEGIN PRIVATE KEY-----\nnot a key\n-----END PRIVATE KEY-----");
    assert_eq!(
        apply(&Integrations::default(), Section::Apple, &obj(bad)).unwrap_err(),
        Invalid("invalid_private_key")
    );
    let kakao = apply(&Integrations::default(), Section::Kakao, &obj(json!({"app_id": "1", "admin_key": "adm"}))).unwrap();
    assert_eq!(kakao.kakao_admin_key.as_deref(), Some("adm"));
}

#[test]
fn merge_keeps_blank_secrets_clears_null_and_drops_unknown() {
    let current = obj(json!({"api_key": "k", "api_secret": "old", "sender": "0212345678", "pf_id": "pf"}));
    let incoming = obj(json!({"api_secret": "", "pf_id": null, "sender": "0298765432", "evil": "x"}));
    let out = merge(Section::Solapi, &current, &incoming);
    assert_eq!(out.get("api_secret"), Some(&json!("old")));
    assert_eq!(out.get("sender"), Some(&json!("0298765432")));
    assert!(!out.contains_key("pf_id"));
    assert!(!out.contains_key("evil"));
}

#[test]
fn saving_one_template_keeps_the_others() {
    let current = obj(json!({"api_key": "k", "api_secret": "s", "sender": "0212345678", "templates": {"booking.arrival": "T1", "booking.cancel": "T2"}}));
    let text = obj(json!({"templates": "{\"booking.status\":\"T4\"}"}));
    let out = merge(Section::Solapi, &current, &text);
    assert_eq!(
        out.get("templates").and_then(Value::as_object).map(|m| m.len()),
        Some(3),
        "a JSON text map merges too"
    );
    let removed = obj(json!({"templates": {"booking.arrival": null}}));
    let out = merge(Section::Solapi, &current, &removed);
    assert_eq!(out.get("templates"), Some(&json!({"booking.cancel": "T2"})), "null removes one entry");
    let blank = obj(json!({"templates": {}}));
    assert_eq!(merge(Section::Solapi, &current, &blank).get("templates"), current.get("templates"));
    let bad = obj(json!({"templates": "not json"}));
    assert_eq!(
        merge(Section::Solapi, &current, &bad).get("templates"),
        Some(&json!("not json")),
        "apply refuses it"
    );
}

#[test]
fn sms_templates_keep_the_other_alert_ids() {
    let current = obj(json!({"api_key": "k", "api_secret": "s", "sender": "0212345678", "templates": {"booking.arrival": "T1", "booking.cancel": "T2"}}));
    let incoming = obj(json!({"templates": {"booking.arrival": "T3"}}));
    let out = merge(Section::Solapi, &current, &incoming);
    assert_eq!(out.get("templates"), Some(&json!({"booking.arrival": "T3", "booking.cancel": "T2"})));
}

#[test]
fn preview_masks_secrets_and_shows_key_file_email() {
    assert_eq!(preview(Kind::Secret, &json!("abcdef123456")), json!("••••"), "no part of a secret shows");
    assert_eq!(preview(Kind::Secret, &json!("ab")), json!("••••"));
    assert_eq!(preview(Kind::File, &json!({"client_email": "push@p.iam"})), json!("push@p.iam"));
    assert_eq!(
        preview(Kind::Text, &json!("store-00000000-0000-0000-0000-000000000000")),
        json!("store-00000000-0000-0000-0000-000000000000")
    );
    assert_eq!(preview(Kind::Text, &json!("test")), json!("test"), "a switch value shows in full");
    assert_eq!(preview(Kind::Text, &Value::Null), Value::Null);
    assert_eq!(preview(Kind::Map, &json!({"booking.status": "T1234"})), json!({"booking.status": "••••"}));
}

#[test]
fn backup_endpoint_must_be_a_public_host() {
    for bad in [
        "https://127.0.0.1",
        "https://10.0.0.5:9000",
        "https://169.254.169.254/latest",
        "https://[::1]",
        "https://localhost",
        "https://minio.internal",
    ] {
        assert!(!public_host(bad), "{bad}");
    }
    for good in [
        "https://acc.r2.cloudflarestorage.com",
        "https://kr.object.ncloudstorage.com",
        "https://s3.ap-northeast-2.amazonaws.com:443",
    ] {
        assert!(public_host(good), "{good}");
    }
}

#[test]
fn backup_section_validates_endpoint_bucket_and_retention() {
    let good =
        json!({"endpoint": "https://acc.r2.cloudflarestorage.com/", "region": "auto", "bucket": "malkkeum-backup", "access_key": "AK", "secret_key": "SK"});
    let out = apply(&Integrations::default(), Section::Backup, &obj(good.clone())).unwrap();
    let cfg = out.backup.clone().expect("backup configured");
    assert_eq!(cfg.endpoint, "https://acc.r2.cloudflarestorage.com");
    assert_eq!(cfg.retention_days, 30);
    assert!(out.has(Section::Backup));
    let mut insecure = good.clone();
    insecure["endpoint"] = json!("http://plain.example");
    assert_eq!(
        apply(&Integrations::default(), Section::Backup, &obj(insecure)).unwrap_err(),
        Invalid("invalid_endpoint")
    );
    let mut bucket = good.clone();
    bucket["bucket"] = json!("Bad_Bucket");
    assert_eq!(
        apply(&Integrations::default(), Section::Backup, &obj(bucket)).unwrap_err(),
        Invalid("invalid_bucket")
    );
    let mut keep = good;
    keep["retention_days"] = json!("0");
    assert_eq!(
        apply(&Integrations::default(), Section::Backup, &obj(keep)).unwrap_err(),
        Invalid("invalid_retention")
    );
}

#[test]
fn payout_defaults_to_manual_and_toss_is_refused() {
    let base = Integrations::default();
    assert!(base.payout.is_none(), "no section means manual");
    let manual = apply(&base, Section::Payout, &obj(json!({"mode": "manual"}))).unwrap();
    assert_eq!(manual.payout.map(|p| p.mode), Some(PayoutMode::Manual));
    assert_eq!(
        apply(&base, Section::Payout, &obj(json!({"mode": "toss"}))).unwrap_err(),
        Invalid("missing_field")
    );
    let keys = json!({"mode": "toss", "secret_key": "test_sk_x", "security_key": "0123456789abcdef".repeat(4)});
    assert_eq!(
        apply(&base, Section::Payout, &obj(keys.clone())).unwrap_err(),
        Invalid("toss_unverified"),
        "gate closed without env and test"
    );
    let ready = Integrations {
        payout_toss_ready: true,
        ..Integrations::default()
    };
    assert_eq!(
        apply(&ready, Section::Payout, &obj(keys)).unwrap().payout.map(|p| p.mode),
        Some(PayoutMode::Toss)
    );
    let bad_key = json!({"mode": "toss", "secret_key": "test_sk_x", "security_key": "xyz"});
    assert_eq!(apply(&ready, Section::Payout, &obj(bad_key)).unwrap_err(), Invalid("invalid_security_key"));
    assert_eq!(
        apply(&base, Section::Payout, &obj(json!({"mode": "bank"}))).unwrap_err(),
        Invalid("invalid_mode")
    );
}

#[test]
fn toss_gate_accepts_live_keys_only_with_a_live_pass() {
    let live_ok = json!({"ok": true, "code": "live_connected", "key_fp": key_fingerprint(&KEY, "live_sk_a")});
    assert!(toss_ready(true, Some(&live_ok), &KEY, "live_sk_a"), "live key passed in live mode");
    assert!(!toss_ready(true, Some(&live_ok), &KEY, "live_sk_b"), "other live key");
    let sandbox_ok = json!({"ok": true, "code": "sandbox_connected", "key_fp": key_fingerprint(&KEY, "live_sk_a")});
    assert!(!toss_ready(true, Some(&sandbox_ok), &KEY, "live_sk_a"), "a test pass never unlocks a live key");
    let live_pass_for_test_key = json!({"ok": true, "code": "live_connected", "key_fp": key_fingerprint(&KEY, "test_sk_a")});
    assert!(
        !toss_ready(true, Some(&live_pass_for_test_key), &KEY, "test_sk_a"),
        "live pass never unlocks a test key"
    );
    assert!(!toss_ready(true, Some(&live_ok), &KEY, "sk_unknown"), "unknown prefix never ready");
}

#[test]
fn toss_secret_must_carry_a_known_prefix() {
    let base = Integrations::default();
    let keys = json!({"mode": "toss", "secret_key": "sk_plain", "security_key": "0123456789abcdef".repeat(4)});
    assert_eq!(apply(&base, Section::Payout, &obj(keys)).unwrap_err(), Invalid("invalid_secret_key"));
    assert_eq!(connected_code("live_sk_x"), Some("live_connected"));
    assert_eq!(connected_code("test_sk_x"), Some("sandbox_connected"));
    assert_eq!(connected_code("abc"), None);
    assert_eq!(toss_key_mode("live_sk_x"), Some("live"));
    assert_eq!(toss_key_mode("test_sk_x"), Some("test"));
    assert_eq!(toss_key_mode("abc"), None);
}

#[test]
fn toss_gate_needs_env_and_a_passing_test_for_this_key() {
    let ok = json!({"ok": true, "code": "sandbox_connected", "key_fp": key_fingerprint(&KEY, "test_sk_a")});
    assert!(toss_ready(true, Some(&ok), &KEY, "test_sk_a"));
    assert!(!toss_ready(false, Some(&ok), &KEY, "test_sk_a"), "env switch off");
    assert!(!toss_ready(true, Some(&ok), &KEY, "test_sk_b"), "key changed since the test");
    assert!(!toss_ready(true, None, &KEY, "test_sk_a"), "never tested");
    let failed = json!({"ok": false, "code": "unreachable", "key_fp": key_fingerprint(&KEY, "test_sk_a")});
    assert!(!toss_ready(true, Some(&failed), &KEY, "test_sk_a"));
}

#[test]
fn juso_key_is_a_required_console_secret() {
    let base = Integrations::default();
    assert_eq!(apply(&base, Section::Juso, &obj(json!({}))).unwrap_err(), Invalid("missing_field"));
    let out = apply(&base, Section::Juso, &obj(json!({"confm_key": "U01TX"}))).unwrap();
    assert_eq!(out.juso_confm_key.as_deref(), Some("U01TX"));
    assert!(out.has(Section::Juso));
}

#[test]
fn every_section_code_round_trips() {
    for s in Section::ALL {
        assert_eq!(Section::parse(s.code()), Some(s));
        assert!(s.fields().iter().any(|f| f.required));
    }
    assert_eq!(Section::parse("nope"), None);
}

#[test]
fn saved_console_value_beats_env_value() {
    let env = Integrations {
        kakao_app_id: Some("env-app".into()),
        ..Integrations::default()
    };
    let out = apply(&env, Section::Kakao, &obj(json!({"app_id": "db-app"}))).unwrap();
    assert_eq!(out.kakao_app_id.as_deref(), Some("db-app"));
}

#[test]
fn a_toss_switch_takes_a_bool_only() {
    let mut text = obj(toss_card());
    text.insert("active".into(), json!("on"));
    assert_eq!(
        apply(&Integrations::default(), Section::TossPayments, &text).unwrap_err(),
        Invalid("invalid_toggle")
    );
}

#[test]
fn portone_is_no_setup_card_and_a_saved_row_is_ignored() {
    assert_eq!(Section::parse("portone"), None, "an older release's PortOne row is skipped by load");
    assert!(Section::ALL.iter().all(|s| s.code() != "portone"));
}

const HEX64: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

fn toss_card() -> Value {
    json!({"client_key": "test_ck_w", "secret_key": "test_sk_w", "billing_client_key": "test_ck_b", "billing_secret_key": "test_sk_b", "security_key": HEX64, "active": true})
}

#[test]
fn toss_payments_card_checks_prefixes_pairs_modes_and_the_switch() {
    let base = Integrations::default();
    let t = apply(&base, Section::TossPayments, &obj(toss_card())).unwrap().toss_payments.unwrap();
    assert_eq!(t.billing, Some(("test_ck_b".into(), "test_sk_b".into())));
    assert!(t.active);
    let with = |field: &str, v: Value| {
        let mut c = toss_card();
        c[field] = v;
        apply(&base, Section::TossPayments, &obj(c)).map(|i| i.toss_payments.unwrap())
    };
    assert_eq!(
        with("client_key", json!("test_gck_widget")).unwrap_err(),
        Invalid("invalid_client_key"),
        "widget keys refused"
    );
    assert_eq!(with("secret_key", json!("test_gsk_widget")).unwrap_err(), Invalid("invalid_secret_key"));
    assert_eq!(with("secret_key", json!("test_sk_")).unwrap_err(), Invalid("invalid_secret_key"));
    assert_eq!(with("client_key", json!("test_ck_a b")).unwrap_err(), Invalid("invalid_client_key"));
    assert_eq!(with("billing_client_key", json!("live_ck_b")).unwrap_err(), Invalid("key_mode_mismatch"));
    assert_eq!(
        with("billing_secret_key", Value::Null).unwrap_err(),
        Invalid("missing_field"),
        "both or neither"
    );
    assert_eq!(with("security_key", json!("abc")).unwrap_err(), Invalid("invalid_security_key"));
    assert_eq!(with("active", json!("yes")).unwrap_err(), Invalid("invalid_toggle"));
    assert_eq!(with("client_key", Value::Null).unwrap_err(), Invalid("missing_field"));
    let mut bare = toss_card();
    for k in ["billing_client_key", "billing_secret_key", "security_key", "active"] {
        bare.as_object_mut().unwrap().remove(k);
    }
    let t = apply(&base, Section::TossPayments, &obj(bare)).unwrap().toss_payments.unwrap();
    assert_eq!(
        (t.billing, t.security_key, t.active),
        (None, None, false),
        "optional fields; test keys stay off"
    );
    let live = json!({"client_key": "live_ck_w", "secret_key": "live_sk_w"});
    let t = apply(&base, Section::TossPayments, &obj(live)).unwrap().toss_payments.unwrap();
    assert!(t.active, "live keys saved without the switch take payments");
}

fn toss(active: Option<bool>, pair: bool) -> Option<TossPayments> {
    let mut c = toss_card();
    let m = c.as_object_mut().unwrap();
    match active {
        Some(a) => m.insert("active".into(), json!(a)),
        None => m.remove("active"),
    };
    if !pair {
        m.remove("billing_client_key");
        m.remove("billing_secret_key");
    }
    apply(&Integrations::default(), Section::TossPayments, m).unwrap().toss_payments
}

#[test]
fn every_method_goes_to_toss_while_it_is_offered() {
    use Gateway::TossPayments as T;
    let all: Vec<String> = ["card", "kakaopay", "transfer"].map(String::from).to_vec();
    let integ = Integrations::default();
    assert_eq!((integ.gateway_for("card"), integ.billing_gateway()), (None, None), "nothing set up");
    assert!(integ.payment_gateways(&all).is_empty());

    let untouched = Integrations {
        toss_payments: toss(None, true),
        ..Integrations::default()
    };
    assert_eq!(
        (untouched.gateway_for("card"), untouched.billing_gateway()),
        (None, None),
        "test keys saved without the switch take no payments"
    );
    let only = Integrations {
        toss_payments: toss(Some(true), true),
        ..Integrations::default()
    };
    assert!(
        crate::routes::payments::METHODS.iter().all(|m| only.gateway_for(m.0) == Some(T)),
        "Toss serves every catalogue method"
    );
    assert_eq!(only.gateway_for("bitcoin"), None, "an unknown method is not served");
    assert_eq!(only.payment_gateways(&all), vec![T]);
    assert_eq!(only.billing_gateway(), Some(T));
    let no_pair = Integrations {
        toss_payments: toss(Some(true), false),
        ..Integrations::default()
    };
    assert_eq!((no_pair.gateway_for("card"), no_pair.billing_gateway()), (Some(T), None));
    let off = Integrations {
        toss_payments: toss(Some(false), true),
        ..Integrations::default()
    };
    assert_eq!((off.gateway_for("card"), off.billing_gateway()), (None, None), "사용 off hides Toss");
    assert!(off.payment_gateways(&all).is_empty());

    let mut bad = toss_card();
    bad["secret_key"] = json!("nope");
    assert!(
        apply(&Integrations::default(), Section::TossPayments, &obj(bad)).is_err(),
        "an invalid card is skipped by load: Toss is not set up"
    );
    assert!(toggle_default(Section::TossPayments, "active"), "the switch shows on");
}

#[test]
fn toss_payments_save_stores_the_switch_live_keys_on_test_keys_off() {
    let none = Map::new();
    let keys = |sk: &str| obj(json!({"client_key": sk.replace("_sk_", "_ck_"), "secret_key": sk}));
    assert_eq!(merge(Section::TossPayments, &none, &keys("test_sk_w"))["active"], json!(false));
    assert_eq!(merge(Section::TossPayments, &none, &keys("live_sk_w"))["active"], json!(true));
    let mut on = keys("test_sk_w");
    on.insert("active".into(), json!(true));
    assert_eq!(merge(Section::TossPayments, &none, &on)["active"], json!(true), "a switch the owner set wins");
    let saved = merge(Section::TossPayments, &none, &on);
    assert_eq!(
        merge(Section::TossPayments, &saved, &keys("live_sk_w"))["active"],
        json!(true),
        "kept on later saves"
    );
    let mut untouched = obj(toss_card());
    untouched.remove("active");
    assert_eq!(
        merge(Section::TossPayments, &untouched, &Map::new())["active"],
        json!(false),
        "an older card saved without it"
    );
    assert!(!merge(Section::Solapi, &none, &obj(json!({"api_key": "x"}))).contains_key("active"));
}

#[test]
fn toss_payments_merge_keeps_secrets_and_preview_masks_them() {
    let saved = obj(toss_card());
    let merged = merge(
        Section::TossPayments,
        &saved,
        &obj(json!({"secret_key": "", "billing_secret_key": "", "active": false})),
    );
    assert_eq!(merged["secret_key"], json!("test_sk_w"), "a blank secret keeps the saved one");
    assert_eq!(merged["active"], json!(false));
    let kinds: Vec<(&str, Kind)> = Section::TossPayments.fields().iter().map(|f| (f.name, f.kind)).collect();
    for (name, kind) in kinds {
        let shown = preview(kind, &saved[name]);
        match name {
            "client_key" | "billing_client_key" => assert_eq!(shown, saved[name], "client keys are public"),
            "secret_key" | "billing_secret_key" | "security_key" => assert_eq!(shown, json!(MASK)),
            _ => assert_eq!(shown, json!(true)),
        }
    }
}
