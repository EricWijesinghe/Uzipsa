// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! The website's price cards, rendered from the live services table into the served home page (seller-info field
//! `price_grid`), so visitors without JavaScript and crawlers see the same cards and final prices the console set.
//! The markup and rules mirror renderServices() in website/assets/site.js; website/tests/site.test.mjs checks both.

use crate::{
    error::ApiResult,
    seo::{escape_html, localized, unit_name},
};
use domain::catalog::Pricing;
use serde_json::Value;
use sqlx::PgPool;

pub const NO_EXTRA: &str = "결제 후 추가 금액이 발생하지 않습니다.";
const GENERIC: &str = "청소 서비스";
/// Tile tints per service: HUES in site.js.
const HUES: [(&str, &str); 8] = [
    ("studio", "#1E9EBA"),
    ("kitchen", "#FF7A59"),
    ("bathroom", "#19C39A"),
    ("mattress", "#8B5CF6"),
    ("aircon", "#0EA5E9"),
    ("sofa", "#E11D74"),
    ("window", "#06B6D4"),
    ("disinfection", "#65A30D"),
];
/// Art that ships in website/assets/icons3d/: ICONS in site.js.
const ICONS: [&str; 10] = [
    "svc_aircon",
    "svc_bathroom",
    "svc_disinfection",
    "svc_kitchen",
    "svc_mattress",
    "svc_move",
    "svc_sofa",
    "svc_studio",
    "svc_whole_home",
    "svc_window",
];

/// Every active service with a fixed price, in the console's order; a row that does not decode is left out, never the page.
pub async fn html(db: &PgPool) -> ApiResult<String> {
    // to_jsonb(s)->>'icon' reads an icon column if one exists, else null; content.icon is the other place an icon can live.
    let rows: Vec<(String, Value, Value, Option<String>)> =
        sqlx::query_as("SELECT code, pricing, content, to_jsonb(s)->>'icon' FROM services s WHERE active ORDER BY sort_order, code")
            .fetch_all(db)
            .await?;
    let mut out = String::new();
    for (code, pricing, content, column) in rows {
        match serde_json::from_value::<Pricing>(pricing) {
            Ok(p) => {
                let icon = column.filter(|c| !c.trim().is_empty()).map_or_else(|| content["icon"].clone(), Value::String);
                out.push_str(&card(&code, &p, &content, &icon));
            }
            Err(e) => tracing::warn!(code, error = %e, "price grid skips a service whose row does not decode"),
        }
    }
    Ok(out)
}

/// One card, or "" for a service without a fixed price (quote services are never shown).
pub fn card(code: &str, pricing: &Pricing, content: &Value, icon: &Value) -> String {
    let rows = rows(pricing);
    if rows.is_empty() {
        return String::new();
    }
    let name = localized(&content["name"]);
    let desc = localized(if content["desc"].is_null() {
        &content["description"]
    } else {
        &content["desc"]
    });
    let hue = HUES.iter().find(|h| h.0 == code).map_or("var(--brand)", |h| h.1);
    let mut h = format!(
        "<article class=\"card reveal in\" style=\"--hue: {hue}\"><div class=\"shine\"></div>\n<div class=\"glyph\" aria-hidden=\"true\">\
         <img class=\"icon3d\" src=\"{}\" alt=\"\" width=\"72\" height=\"72\" loading=\"lazy\" decoding=\"async\"></div>\n<h3>{}</h3><p>{}</p>\
         <div class=\"price\">",
        escape_html(&icon_src(code, icon)),
        escape_html(if name.is_empty() { GENERIC } else { &name }),
        escape_html(&desc)
    );
    if rows.len() == 1 && rows[0].0.is_empty() {
        h.push_str(&rows[0].1);
    } else {
        h.push_str("<ul class=\"price-list\">");
        for (label, price) in &rows {
            h.push_str(&format!("<li><span>{}</span><b>{price}</b></li>", escape_html(label)));
        }
        h.push_str("</ul>");
    }
    h.push_str(&format!("</div><p class=\"no-extra\">{NO_EXTRA}</p></article>\n"));
    h
}

/// [label, price] rows: priceRows() in site.js, Korean labels.
fn rows(p: &Pricing) -> Vec<(String, String)> {
    match p {
        Pricing::Fixed { price, .. } => vec![(String::new(), won(price.0))],
        Pricing::Unit { units } | Pricing::Counts { units, .. } => units.iter().map(|u| (unit_name(&u.label_key), won(u.price.0))).collect(),
        _ => Vec::new(),
    }
}

/// Intl ko-KR KRW as the browser writes it: ₩45,000.
fn won(n: i64) -> String {
    let digits = n.unsigned_abs().to_string();
    let mut out = String::from(if n < 0 { "-₩" } else { "₩" });
    for (i, c) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            out.push(',');
        }
        out.push(c);
    }
    out
}

fn is_key(s: &str) -> bool {
    (2..=40).contains(&s.len()) && s.as_bytes()[0].is_ascii_lowercase() && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_')
}

/// Uploaded art (an https or same-origin address; a stored /files/ path is served under /v1), a bundled key with or
/// without its svc_ prefix, else the service's own art, else the generic house. art() in site.js.
pub fn icon_src(code: &str, icon: &Value) -> String {
    let v = if icon.is_object() {
        if icon["url"].is_null() { &icon["key"] } else { &icon["url"] }
    } else {
        icon
    };
    if let Some(s) = v.as_str().map(str::trim).filter(|s| !s.is_empty()) {
        if s.starts_with("/files/") {
            return format!("/v1{s}");
        }
        if s.starts_with("https://") || (s.starts_with('/') && !s.starts_with("//")) {
            return s.to_string();
        }
        if is_key(s) {
            if ICONS.contains(&s) {
                return format!("/assets/icons3d/{s}.webp");
            }
            let prefixed = format!("svc_{s}");
            if ICONS.contains(&prefixed.as_str()) {
                return format!("/assets/icons3d/{prefixed}.webp");
            }
        }
    }
    let own = format!("svc_{code}");
    format!(
        "/assets/icons3d/{}.webp",
        if ICONS.contains(&own.as_str()) { own.as_str() } else { "svc_whole_home" }
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use domain::{catalog::UnitOption, money::Won};
    use serde_json::json;

    #[test]
    fn a_fixed_service_is_one_price_and_options_are_a_list() {
        let fixed = card(
            "studio",
            &Pricing::Fixed {
                price: Won(45000),
                minutes: 120,
            },
            &json!({"name": {"ko": "원룸"}}),
            &Value::Null,
        );
        assert!(
            fixed.contains("<h3>원룸</h3>") && fixed.contains("<div class=\"price\">₩45,000</div>"),
            "{fixed}"
        );
        assert!(fixed.contains("--hue: #1E9EBA") && fixed.contains("/assets/icons3d/svc_studio.webp") && fixed.contains(NO_EXTRA));
        let units = vec![UnitOption {
            label_key: "count_1".into(),
            minutes: 60,
            price: Won(39000),
        }];
        let list = card("new_x", &Pricing::Unit { units }, &json!({"name": "새<b>"}), &Value::Null);
        assert!(
            list.contains("<li><span>1곳</span><b>₩39,000</b></li>") && list.contains("새&lt;b&gt;"),
            "{list}"
        );
        assert!(list.contains("var(--brand)") && list.contains("svc_whole_home"));
        assert_eq!(card("move_in", &Pricing::Quote, &json!({}), &Value::Null), "");
        assert_eq!(won(1_234_567), "₩1,234,567");
    }

    #[test]
    fn icons_take_a_key_or_an_upload_and_never_a_script_address() {
        assert_eq!(icon_src("x", &json!("svc_sofa")), "/assets/icons3d/svc_sofa.webp");
        assert_eq!(icon_src("x", &json!("aircon")), "/assets/icons3d/svc_aircon.webp");
        assert_eq!(icon_src("x", &json!("/files/ab.png")), "/v1/files/ab.png");
        assert_eq!(icon_src("x", &json!({"url": "https://cdn.example/a.webp"})), "https://cdn.example/a.webp");
        assert_eq!(icon_src("window", &json!("javascript:alert(1)")), "/assets/icons3d/svc_window.webp");
        assert_eq!(icon_src("x", &json!("//evil.example/a.png")), "/assets/icons3d/svc_whole_home.webp");
    }
}
