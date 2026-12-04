// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! The website's price cards, rendered from the live services table into the served home page (seller-info field
//! `price_grid`), so visitors without JavaScript and crawlers see the same cards and prices the console set.
//! The markup and rules mirror renderServices() in website/assets/site.js; website/tests/site.test.mjs checks both.

use crate::{
    error::ApiResult,
    seo::{escape_html, localized},
};
use domain::catalog::Pricing;
use serde_json::Value;
use sqlx::PgPool;

const GENERIC: &str = "청소 서비스";
/// Tile tints per service: HUES in site.js.
const HUES: [(&str, &str); 11] = [
    ("studio", "#1E9EBA"),
    ("kitchen", "#FF7A59"),
    ("bathroom", "#19C39A"),
    ("mattress", "#8B5CF6"),
    ("aircon", "#0EA5E9"),
    ("sofa", "#E11D74"),
    ("move_out", "#F59E0B"),
    ("move_in", "#10B981"),
    ("whole_home", "#3B82F6"),
    ("window", "#06B6D4"),
    ("disinfection", "#65A30D"),
];
/// Services that share one art (else svc_<code>): ART in site.js.
const ART: [(&str, &str); 2] = [("move_in", "svc_move"), ("move_out", "svc_move")];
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

/// Every active service, in the console's order; a row that does not decode is left out, never the page.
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

/// One card: the from price with 부터, or 방문 견적 for a quote service.
pub fn card(code: &str, pricing: &Pricing, content: &Value, icon: &Value) -> String {
    let name = localized(&content["name"]);
    let desc = localized(if content["desc"].is_null() {
        &content["description"]
    } else {
        &content["desc"]
    });
    let hue = HUES.iter().find(|h| h.0 == code).map_or("var(--brand)", |h| h.1);
    let price = from_price(pricing).map_or_else(|| "방문 견적".to_string(), |p| format!("{} <small>부터</small>", won(p)));
    format!(
        "<article class=\"card reveal in\" style=\"--hue: {hue}\"><div class=\"shine\"></div>\n<div class=\"glyph\" aria-hidden=\"true\">\
         <img class=\"icon3d\" src=\"{}\" alt=\"\" width=\"72\" height=\"72\" loading=\"lazy\" decoding=\"async\"></div>\n<h3>{}</h3><p>{}</p>\
         <div class=\"price\">{price}</div></article>\n",
        escape_html(&icon_src(code, icon)),
        escape_html(if name.is_empty() { GENERIC } else { &name }),
        escape_html(&desc)
    )
}

/// A fixed price, or the cheapest option of a unit or counts service; None for a quote: fromPrice() in site.js.
pub(crate) fn from_price(p: &Pricing) -> Option<i64> {
    match p {
        Pricing::Fixed { price, .. } => Some(price.0),
        Pricing::Unit { units } | Pricing::Counts { units, .. } => units.iter().map(|u| u.price.0).min(),
        _ => None,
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
    let shared = ART.iter().find(|a| a.0 == code).map(|a| a.1);
    format!(
        "/assets/icons3d/{}.webp",
        shared.unwrap_or(if ICONS.contains(&own.as_str()) { own.as_str() } else { "svc_whole_home" })
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use domain::{catalog::UnitOption, money::Won};
    use serde_json::json;

    #[test]
    fn cards_show_the_from_price_or_an_on_site_quote() {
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
            fixed.contains("<h3>원룸</h3>") && fixed.contains("<div class=\"price\">₩45,000 <small>부터</small></div>"),
            "{fixed}"
        );
        assert!(fixed.contains("--hue: #1E9EBA") && fixed.contains("/assets/icons3d/svc_studio.webp") && !fixed.contains("no-extra"));
        let units = vec![
            UnitOption {
                label_key: "count_2".into(),
                minutes: 60,
                price: Won(52000),
            },
            UnitOption {
                label_key: "count_1".into(),
                minutes: 60,
                price: Won(39000),
            },
        ];
        let list = card("new_x", &Pricing::Unit { units }, &json!({"name": "새<b>"}), &Value::Null);
        assert!(
            list.contains("<div class=\"price\">₩39,000 <small>부터</small></div>") && list.contains("새&lt;b&gt;"),
            "{list}"
        );
        assert!(list.contains("var(--brand)") && list.contains("svc_whole_home"));
        let quote = card("move_in", &Pricing::Quote, &json!({}), &Value::Null);
        assert!(
            quote.contains("<div class=\"price\">방문 견적</div>") && quote.contains("--hue: #10B981") && quote.contains("svc_move.webp"),
            "{quote}"
        );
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
