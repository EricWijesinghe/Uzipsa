// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Public SEO pages, rendered per request from live data (per-owner, so no build step at install):
//! one page per active service under `/c/{service}` and one per service x region under `/c/{service}/{region}` (the
//! console's regions, else the business address's province), `sitemap.xml`, `robots.txt`, the notices RSS feed, and
//! Search Console / Search Advisor verification files. No page depends on partners. Every business fact comes from the
//! `business` setting or the DB. The English pages (/en/) are on the Java server only.

use crate::{
    error::{ApiError, ApiResult},
    seo_guide::guide_ko,
    state::AppState,
};
use axum::{
    Router,
    extract::{Path, State},
    http::header,
    response::{IntoResponse, Response},
    routing::get,
};
use chrono::{DateTime, Utc};
use domain::{catalog::Pricing, growth::mask_name, growth::redact_contacts};
use serde_json::{Value, json};
use sqlx::PgPool;
use std::collections::BTreeMap;
use uuid::Uuid;

const BUSINESS_KEY: &str = "business";
const DEFAULT_COLOR: &str = "#187A8F";
/// The site's built-in share card (website/assets), for pages without a region card or an uploaded one.
const DEFAULT_OG: &str = "/assets/og-image.png";
const CACHE_CONTROL: &str = "public, max-age=600";
const DESCRIPTION_CHARS: usize = 150;
const FAQ_LIMIT: usize = 10;
const REVIEW_SNIPPETS: i64 = 3;
const SNIPPET_CHARS: i32 = 200;
const NOTICE_ITEMS: i64 = 50;
/// Keyword pages: service code, Korean search term, English name. A service not listed uses its console name.
pub const KEYWORDS: [(&str, &str, &str); 11] = [
    ("move_in", "입주청소", "Move-in cleaning"),
    ("move_out", "이사청소", "Move-out cleaning"),
    ("studio", "원룸청소", "Studio cleaning"),
    ("kitchen", "주방청소", "Kitchen cleaning"),
    ("bathroom", "욕실청소", "Bathroom cleaning"),
    ("whole_home", "집전체청소", "Whole-home cleaning"),
    ("window", "창문청소", "Window cleaning"),
    ("mattress", "매트리스청소", "Mattress cleaning"),
    ("aircon", "에어컨청소", "Air conditioner cleaning"),
    ("sofa", "소파청소", "Sofa cleaning"),
    ("disinfection", "방역소독", "Pest control and disinfection"),
];
/// Provinces and metropolitan cities: page code, short name (what people search), long-form prefix (전라남도).
const PROVINCES: [(&str, &str, &str); 17] = [
    ("seoul", "서울", "서울"),
    ("busan", "부산", "부산"),
    ("daegu", "대구", "대구"),
    ("incheon", "인천", "인천"),
    ("gwangju", "광주", "광주"),
    ("daejeon", "대전", "대전"),
    ("ulsan", "울산", "울산"),
    ("sejong", "세종", "세종"),
    ("gyeonggi", "경기", "경기"),
    ("gangwon", "강원", "강원"),
    ("chungbuk", "충북", "충청북"),
    ("chungnam", "충남", "충청남"),
    ("jeonbuk", "전북", "전라북"),
    ("jeonnam", "전남", "전라남"),
    ("gyeongbuk", "경북", "경상북"),
    ("gyeongnam", "경남", "경상남"),
    ("jeju", "제주", "제주"),
];
/// Seoul districts: legal-dong code (what partners and bookings store), Korean and English names. Demo data and
/// address names use it.
pub const SEOUL_DISTRICTS: [(&str, &str, &str); 25] = [
    ("11680", "강남구", "Gangnam-gu"),
    ("11650", "서초구", "Seocho-gu"),
    ("11710", "송파구", "Songpa-gu"),
    ("11740", "강동구", "Gangdong-gu"),
    ("11440", "마포구", "Mapo-gu"),
    ("11560", "영등포구", "Yeongdeungpo-gu"),
    ("11170", "용산구", "Yongsan-gu"),
    ("11200", "성동구", "Seongdong-gu"),
    ("11215", "광진구", "Gwangjin-gu"),
    ("11590", "동작구", "Dongjak-gu"),
    ("11620", "관악구", "Gwanak-gu"),
    ("11500", "강서구", "Gangseo-gu"),
    ("11470", "양천구", "Yangcheon-gu"),
    ("11530", "구로구", "Guro-gu"),
    ("11545", "금천구", "Geumcheon-gu"),
    ("11410", "서대문구", "Seodaemun-gu"),
    ("11380", "은평구", "Eunpyeong-gu"),
    ("11110", "종로구", "Jongno-gu"),
    ("11140", "중구", "Jung-gu"),
    ("11230", "동대문구", "Dongdaemun-gu"),
    ("11260", "중랑구", "Jungnang-gu"),
    ("11290", "성북구", "Seongbuk-gu"),
    ("11305", "강북구", "Gangbuk-gu"),
    ("11320", "도봉구", "Dobong-gu"),
    ("11350", "노원구", "Nowon-gu"),
];
const COMPANY_LABELS: [(&str, &str); 6] = [
    ("legal_name", "상호"),
    ("ceo", "대표자"),
    ("registration_no", "사업자등록번호"),
    ("mail_order_no", "통신판매업 신고번호"),
    ("address", "주소"),
    // 전자상거래법 시행규칙 제7조: the mall operator names its hosting provider.
    ("hosting_provider", "호스팅 제공자"),
];
/// The consultation-first flow (consult_first), as the customer goes through it.
const STEPS_KO: &str = "<section><h2>상담 예약 순서</h2><ol><li>앱이나 웹에서 원하는 청소와 날짜로 상담을 요청해요.</li>\
<li>담당자가 채팅이나 전화로 집 상태와 일정을 확인해요.</li><li>금액과 방문 시간을 안내받고 결제하면 예약이 확정돼요.</li>\
<li>전문 팀이 방문해 청소하고 전후 사진으로 확인해요.</li></ol></section>\n";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/c/{service}", get(service_page))
        .route("/c/{service}/{district}", get(place_page))
        .route("/c/{service}/{district}/og.svg", get(og_image))
        .route("/sitemap.xml", get(sitemap))
        .route("/robots.txt", get(robots))
        .route("/notices.xml", get(notices_feed))
        // Search Console / Search Advisor HTML-file verification at the site root.
        .route("/{file}", get(verification_file))
}

/// Verification tokens are pasted from the engines' consoles: letters, digits, `-` and `_`.
pub fn is_verification_token(s: &str) -> bool {
    !s.is_empty() && s.len() <= 128 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

pub fn escape_html(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(c),
        }
    }
    out
}

/// Thousands separators, then the currency suffix: 45000 -> "45,000원".
pub fn krw(n: i64) -> String {
    let digits = n.to_string();
    let mut out = String::new();
    for (i, c) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            out.push(',');
        }
        out.push(c);
    }
    format!("{out}원")
}

/// The from price with 부터, or 방문 견적 for a quote service: the price is final only after the consultation.
fn price_text(from: Option<i64>) -> String {
    match from {
        None => "방문 견적".into(),
        Some(n) => format!("{}부터", krw(n)),
    }
}

/// Text of a localized JSON value: a plain string, or `{ "ko": .., "en": .. }` (Korean first).
pub(crate) fn localized(v: &Value) -> String {
    if let Some(s) = v.as_str() {
        return s.trim().to_string();
    }
    ["ko", "en"]
        .iter()
        .find_map(|k| v[*k].as_str().map(|s| s.trim().to_string()))
        .unwrap_or_default()
}

fn text(v: &Value, key: &str) -> Option<String> {
    v.get(key)?.as_str().map(str::trim).filter(|s| !s.is_empty()).map(String::from)
}

fn clip(s: &str, max: usize) -> String {
    s.chars().take(max).collect()
}

/// JSON for a `<script>` element: `<` is escaped so no value can close the element.
fn script_json(v: &Value) -> String {
    serde_json::to_string(v).unwrap_or_default().replace('<', "\\u003c")
}

/// Business facts from the `business` setting. `name` is required: without it there is no page.
pub struct Brand {
    pub name: String,
    pub phone: Option<String>,
    pub address: Option<String>,
    pub logo: Option<String>,
    /// The console-made 1200x630 share card (`og_1200`), absolute. Link previews ignore the SVG fallback.
    pub og: Option<String>,
    /// Brand colour for generated images; the console validates it as #RRGGBB.
    pub color: String,
    pub company: Vec<(&'static str, String)>,
}

impl Brand {
    pub fn from_value(base: &str, v: &Value) -> Option<Brand> {
        let name = text(v, "name")?;
        let company = COMPANY_LABELS
            .iter()
            .filter_map(|(k, label)| text(&v["company"], k).map(|t| (*label, t)))
            .collect();
        Some(Brand {
            name,
            phone: text(v, "support_phone"),
            address: text(&v["company"], "address"),
            // Brand files are public at /v1/files/<name> (routes/uploads.rs); /files/ is not served at all.
            logo: text(v, "logo_url").map(|l| crate::routes::setup::brand::public_url(base, &l)),
            og: v["brand_assets"]["og_1200"].as_str().map(|p| crate::routes::setup::brand::public_url(base, p)),
            color: text(v, "primary_color")
                .filter(|c| crate::routes::setup::is_hex_color(c))
                .unwrap_or_else(|| DEFAULT_COLOR.into()),
            company,
        })
    }
}

/// One active service as the pages name it.
#[derive(Clone, Debug, PartialEq)]
pub struct SeoService {
    pub code: String,
    /// The Korean search term, or the console name for a service without one.
    pub keyword: String,
    pub english: String,
    /// The from price; None for a quote service (방문 견적).
    pub from: Option<i64>,
    pub desc: String,
    pub desc_en: String,
    /// The row's last change, YYYY-MM-DD (UTC).
    pub lastmod: String,
}

/// A place a page names: a console region, or the business address's province when the console has none.
#[derive(Clone, Debug, PartialEq)]
pub struct Place {
    pub code: String,
    pub name: String,
}

pub struct Review {
    pub rating: i16,
    pub body: String,
    pub name: String,
}

fn keyword(code: &str) -> Option<(&'static str, &'static str)> {
    KEYWORDS.iter().find(|k| k.0 == code).map(|k| (k.1, k.2))
}

/// The page entry of one services row; None when it has neither a known search term nor a console name.
pub fn seo_service(code: &str, pricing: &Pricing, content: &Value, lastmod: &str) -> Option<SeoService> {
    let kw = keyword(code);
    let name_v = &content["name"];
    let keyword = kw.map_or_else(|| localized(name_v), |k| k.0.to_string());
    if keyword.is_empty() {
        return None;
    }
    let desc_v = if content["desc"].is_null() {
        &content["description"]
    } else {
        &content["desc"]
    };
    Some(SeoService {
        code: code.to_string(),
        english: kw.map(|k| k.1.to_string()).or_else(|| text(name_v, "en")).unwrap_or_else(|| keyword.clone()),
        keyword,
        from: crate::routes::seller::price_grid::from_price(pricing),
        desc: localized(desc_v),
        desc_en: text(desc_v, "en").unwrap_or_default(),
        lastmod: lastmod.to_string(),
    })
}

/// Every active service in the console's order; a row that does not decode is left out (logged), never the page.
pub async fn services(db: &PgPool) -> ApiResult<Vec<SeoService>> {
    let rows: Vec<(String, Value, Value, String)> = sqlx::query_as(
        "SELECT code, pricing, content, to_char(updated_at AT TIME ZONE 'UTC', 'YYYY-MM-DD')
           FROM services WHERE active ORDER BY sort_order, code",
    )
    .fetch_all(db)
    .await?;
    let mut out = Vec::new();
    for (code, pricing, content, lastmod) in rows {
        match serde_json::from_value::<Pricing>(pricing) {
            Ok(p) => out.extend(seo_service(&code, &p, &content, &lastmod)),
            Err(e) => tracing::warn!(code, error = %e, "seo pages skip a service whose row does not decode"),
        }
    }
    Ok(out)
}

/// The province an address starts with (광주광역시 …, 전라남도 …); None when it names none.
pub fn address_place(address: Option<&str>) -> Option<Place> {
    let first = address?.split_whitespace().next()?;
    PROVINCES.iter().find(|p| first.starts_with(p.1) || first.starts_with(p.2)).map(|p| Place {
        code: p.0.into(),
        name: p.1.into(),
    })
}

/// The console's active regions in its order, else the business address's province, else none.
async fn places(db: &PgPool, business: &Value) -> ApiResult<Vec<Place>> {
    let rows: Vec<(String, String)> = sqlx::query_as("SELECT code, name FROM regions WHERE active ORDER BY sort, code")
        .fetch_all(db)
        .await?;
    if !rows.is_empty() {
        return Ok(rows
            .into_iter()
            .map(|(code, name)| Place {
                code,
                name: name.trim().to_string(),
            })
            .collect());
    }
    Ok(address_place(text(&business["company"], "address").as_deref()).into_iter().collect())
}

/// The store links the owner saved (https only), as (label, url).
fn stores(business: &Value) -> Vec<(&'static str, String)> {
    [("app_store_url", "App Store"), ("play_store_url", "Google Play")]
        .into_iter()
        .filter_map(|(key, label)| text(business, key).filter(|u| u.starts_with("https://")).map(|u| (label, u)))
        .collect()
}

fn area(name: &str) -> Value {
    json!({ "@type": "AdministrativeArea", "name": name })
}

fn areas(places: &[Place]) -> Value {
    Value::Array(places.iter().map(|p| area(&p.name)).collect())
}

/// Everything one service page (place None) or service x place page shows. Built from the DB, rendered by
/// [`render_service_page`].
pub struct ServicePage {
    pub base: String,
    pub brand: Brand,
    pub svc: SeoService,
    pub place: Option<Place>,
    pub places: Vec<Place>,
    pub services: Vec<SeoService>,
    /// Owner FAQ (question, answer) from `content_items` kind `faq`.
    pub faqs: Vec<(String, String)>,
    pub review_count: i64,
    pub review_avg: f64,
    pub reviews: Vec<Review>,
    pub verify: Vec<(&'static str, String)>,
    pub stores: Vec<(&'static str, String)>,
}

impl ServicePage {
    /// The place name and a space, or nothing on the service page.
    fn place_prefix(&self) -> String {
        self.place.as_ref().map(|p| format!("{} ", p.name)).unwrap_or_default()
    }

    fn path(&self) -> String {
        match &self.place {
            Some(p) => format!("/c/{}/{}", self.svc.code, p.code),
            None => format!("/c/{}", self.svc.code),
        }
    }

    fn title(&self) -> String {
        format!("{}{} 가격·비용 상담 예약 | {}", self.place_prefix(), self.svc.keyword, self.brand.name)
    }

    fn description(&self) -> String {
        let kw = &self.svc.keyword;
        clip(
            &format!(
                "{}{kw} {}. 아파트·원룸 {kw}, 상담으로 집 상태를 확인하고 금액과 방문 일정을 안내해요.",
                self.place_prefix(),
                price_text(self.svc.from)
            ),
            DESCRIPTION_CHARS,
        )
    }

    fn og_url(&self) -> String {
        match (&self.brand.og, &self.place) {
            (Some(og), _) => og.clone(),
            (None, None) => format!("{}{DEFAULT_OG}", self.base),
            (None, Some(_)) => format!("{}{}/og.svg", self.base, self.path()),
        }
    }

    fn cta(&self) -> String {
        let place = self.place.as_ref().map(|p| format!("_{}", p.code)).unwrap_or_default();
        format!("{}/app/?utm_source=seo&utm_medium=organic&utm_campaign={}{place}", self.base, self.svc.code)
    }

    /// Generated answers use only the live price, the brand name and the regions; owner FAQ follows.
    fn faq_items(&self) -> Vec<(String, String)> {
        let w = format!("{}{}", self.place_prefix(), self.svc.keyword);
        let price = match self.svc.from {
            None => format!("{w} 가격은 방문 견적으로 안내해요. 집 크기와 상태를 확인한 뒤 상담에서 금액을 알려 드려요."),
            Some(n) => format!("{w} 가격은 {}부터예요. 집 크기와 상태를 확인한 뒤 상담에서 최종 금액을 안내해요.", krw(n)),
        };
        let mut out = vec![
            (format!("{w} 가격은 얼마인가요?"), price),
            (
                format!("{w} 예약은 어떻게 하나요?"),
                format!("{} 앱이나 웹에서 상담을 요청하면 담당자가 금액과 방문 일정을 안내해요.", self.brand.name),
            ),
        ];
        if !self.places.is_empty() {
            let names: Vec<&str> = self.places.iter().map(|p| p.name.as_str()).collect();
            out.push((
                format!("{} 가능한 지역은 어디인가요?", self.svc.keyword),
                format!("{}에서 이용할 수 있어요.", names.join(", ")),
            ));
        }
        if let Some((_, faq)) = guide_ko(&self.svc.code) {
            out.extend(faq.iter().map(|(q, a)| (q.to_string(), a.to_string())));
        }
        out.extend(self.faqs.iter().take(FAQ_LIMIT).cloned());
        out
    }

    fn json_ld(&self, faq: &[(String, String)]) -> Value {
        let business_id = format!("{}/#business", self.base);
        let mut local = json!({ "@type": "HomeAndConstructionBusiness", "@id": business_id, "name": self.brand.name, "url": self.base });
        if let Some(p) = &self.brand.phone {
            local["telephone"] = json!(p);
        }
        if let Some(a) = &self.brand.address {
            local["address"] = json!({ "@type": "PostalAddress", "streetAddress": a, "addressCountry": "KR" });
        }
        if let Some(l) = &self.brand.logo {
            local["image"] = json!(l);
        }
        if !self.places.is_empty() {
            local["areaServed"] = areas(&self.places);
        }
        if self.review_count > 0 {
            local["aggregateRating"] = json!({ "@type": "AggregateRating", "ratingValue": format!("{:.1}", self.review_avg), "reviewCount": self.review_count, "bestRating": 5, "worstRating": 1 });
        }
        let mut service = json!({
            "@type": "Service",
            "name": format!("{}{}", self.place_prefix(), self.svc.keyword),
            "serviceType": self.svc.keyword,
            "url": format!("{}{}", self.base, self.path()),
            "provider": { "@id": business_id },
        });
        if let Some(p) = &self.place {
            service["areaServed"] = area(&p.name);
        } else if !self.places.is_empty() {
            service["areaServed"] = areas(&self.places);
        }
        if !self.svc.desc.is_empty() {
            service["description"] = json!(self.svc.desc);
        }
        if let Some(n) = self.svc.from {
            service["offers"] = json!({ "@type": "AggregateOffer", "priceCurrency": "KRW", "lowPrice": n });
        }
        let questions: Vec<Value> = faq
            .iter()
            .map(|(q, a)| json!({ "@type": "Question", "name": q, "acceptedAnswer": { "@type": "Answer", "text": a } }))
            .collect();
        json!({ "@context": "https://schema.org", "@graph": [local, service, { "@type": "FAQPage", "mainEntity": questions }] })
    }
}

/// `<head>` up to the JSON-LD: title, description, canonical, share tags and the verification metas.
fn head(title: &str, desc: &str, canon: &str, brand: &str, og: &str, verify: &[(&'static str, String)]) -> String {
    let og = escape_html(og);
    let mut h = format!(
        "<!doctype html>\n<html lang=\"ko\">\n<head>\n<meta charset=\"utf-8\">\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n\
<title>{title}</title>\n<meta name=\"description\" content=\"{desc}\">\n<link rel=\"canonical\" href=\"{canon}\">\n\
<meta property=\"og:type\" content=\"website\">\n<meta property=\"og:site_name\" content=\"{brand}\">\n<meta property=\"og:title\" content=\"{title}\">\n\
<meta property=\"og:description\" content=\"{desc}\">\n<meta property=\"og:url\" content=\"{canon}\">\n<meta name=\"twitter:card\" content=\"summary_large_image\">\n\
<meta property=\"og:image\" content=\"{og}\">\n<meta name=\"twitter:image\" content=\"{og}\">\n"
    );
    for (name, token) in verify {
        h.push_str(&format!("<meta name=\"{name}\" content=\"{}\">\n", escape_html(token)));
    }
    h
}

/// The Korean and English addresses of one page to each other; x-default is the Korean one.
fn hreflang(base: &str, ko_path: &str, en_path: &str) -> String {
    let ko = escape_html(&format!("{base}{ko_path}"));
    let en = escape_html(&format!("{base}{en_path}"));
    format!(
        "<link rel=\"alternate\" hreflang=\"ko\" href=\"{ko}\">\n<link rel=\"alternate\" hreflang=\"en\" href=\"{en}\">\n\
<link rel=\"alternate\" hreflang=\"x-default\" href=\"{ko}\">\n"
    )
}

fn stores_html(stores: &[(&'static str, String)], label: &str) -> String {
    if stores.is_empty() {
        return String::new();
    }
    let links: Vec<String> = stores
        .iter()
        .map(|(name, url)| format!("<a href=\"{}\">{name}</a>", escape_html(url)))
        .collect();
    format!("<p>{label}: {}</p>\n", links.join(" · "))
}

/// Full HTML document for one service or service x place page.
pub fn render_service_page(p: &ServicePage) -> String {
    let brand = escape_html(&p.brand.name);
    let base = escape_html(&p.base);
    let kw = escape_html(&p.svc.keyword);
    let w = escape_html(&p.place_prefix());
    let faq = p.faq_items();
    let mut h = head(
        &escape_html(&p.title()),
        &escape_html(&p.description()),
        &escape_html(&format!("{}{}", p.base, p.path())),
        &brand,
        &p.og_url(),
        &p.verify,
    );
    if p.place.is_none() {
        h.push_str(&hreflang(&p.base, &p.path(), &format!("/en{}", p.path())));
    }
    h.push_str(&format!("<script type=\"application/ld+json\">{}</script>\n", script_json(&p.json_ld(&faq))));
    h.push_str(PAGE_STYLE);
    h.push_str(&format!("</head>\n<body>\n<header><a href=\"{base}/\">{brand}</a></header>\n<main>\n"));
    h.push_str(&format!("<h1>{w}{kw}</h1>\n"));
    if !p.svc.desc.is_empty() {
        h.push_str(&format!("<p>{}</p>\n", escape_html(&p.svc.desc)));
    }
    h.push_str(&format!(
        "<p>{w}아파트·원룸·빌라 {kw}, {brand}에서 상담으로 집 상태를 확인한 뒤 전문 팀이 방문해요.</p>\n"
    ));
    if let Some((intro, _)) = guide_ko(&p.svc.code) {
        h.push_str(&format!("<p>{}</p>\n", escape_html(intro)));
    }
    h.push_str(&format!(
        "<section><h2>가격</h2><p class=\"price\">{}</p><p>집 크기와 상태에 따라 상담 후 최종 금액을 안내해요.</p></section>\n",
        escape_html(&price_text(p.svc.from))
    ));
    h.push_str(STEPS_KO);
    h.push_str(&format!("<p><a class=\"cta\" href=\"{}\">{kw} 상담 예약하기</a></p>\n", escape_html(&p.cta())));
    h.push_str(&stores_html(&p.stores, "앱 내려받기"));
    let code = escape_html(&p.svc.code);
    if p.place.is_none() && !p.places.is_empty() {
        h.push_str(&format!("<section><h2>지역별 {kw}</h2><ul>\n"));
        for pl in &p.places {
            h.push_str(&format!(
                "<li><a href=\"{base}/c/{code}/{}\">{} {kw}</a></li>\n",
                escape_html(&pl.code),
                escape_html(&pl.name)
            ));
        }
        h.push_str("</ul></section>\n");
    }
    let at = p.place.as_ref().map(|pl| format!("/{}", escape_html(&pl.code))).unwrap_or_default();
    h.push_str("<section><h2>다른 청소 서비스</h2><ul>\n");
    for o in p.services.iter().filter(|o| o.code != p.svc.code) {
        h.push_str(&format!(
            "<li><a href=\"{base}/c/{}{at}\">{w}{}</a></li>\n",
            escape_html(&o.code),
            escape_html(&o.keyword)
        ));
    }
    h.push_str("</ul></section>\n");
    h.push_str(&reviews_html(p));
    h.push_str("<section><h2>자주 묻는 질문</h2>\n");
    for (q, a) in &faq {
        h.push_str(&format!("<details><summary>{}</summary><p>{}</p></details>\n", escape_html(q), escape_html(a)));
    }
    h.push_str("</section>\n</main>\n");
    h.push_str(&footer(&p.brand));
    h.push_str("</body>\n</html>\n");
    h
}

fn footer(brand: &Brand) -> String {
    let mut h = String::from("<footer>\n");
    if let Some(phone) = &brand.phone {
        h.push_str(&format!(
            "<p>고객센터 <a href=\"tel:{}\">{}</a></p>\n",
            escape_html(&phone.replace(|c: char| !c.is_ascii_digit() && c != '+', "")),
            escape_html(phone)
        ));
    }
    for (label, value) in &brand.company {
        h.push_str(&format!("<p>{label}: {}</p>\n", escape_html(value)));
    }
    h.push_str("</footer>\n");
    h
}

fn reviews_html(p: &ServicePage) -> String {
    if p.review_count == 0 {
        return "<section><h2>후기</h2><p>첫 후기를 기다리고 있어요.</p></section>\n".into();
    }
    let mut h = format!("<section><h2>후기</h2><p>평점 {:.1} ({}건)</p><ul>\n", p.review_avg, p.review_count);
    for r in &p.reviews {
        h.push_str(&format!("<li>★{} {} · {}</li>\n", r.rating, escape_html(&r.body), escape_html(&r.name)));
    }
    h.push_str("</ul></section>\n");
    h
}

const PAGE_STYLE: &str = "<style>body{margin:0;font:16px/1.6 system-ui,'Pretendard',sans-serif;color:#1d2433;background:#fff}\
header,footer,main{max-width:720px;margin:0 auto;padding:16px}header a{font-weight:700;color:inherit;text-decoration:none}\
h1{font-size:1.6rem;margin:8px 0}h2{font-size:1.1rem;margin:24px 0 8px}.price{font-size:1.4rem;font-weight:700}\
.cta{display:inline-block;padding:14px 20px;border-radius:12px;background:#2f6fed;color:#fff;font-weight:700;text-decoration:none}\
details{border-top:1px solid #e5e8ef;padding:10px 0}summary{cursor:pointer;font-weight:600}footer{font-size:.85rem;color:#5b6375}\
@media (prefers-color-scheme:dark){body{background:#0b1022;color:#e8ecf5}a{color:#8fb3ff}footer{color:#9aa3b8}}</style>\n";

/// Links to every service page, for the home page (seller-info field `seo_links`): crawlable without JavaScript.
pub fn seo_links(services: &[SeoService]) -> String {
    services
        .iter()
        .map(|s| format!("<li><a href=\"/c/{}\">{}</a></li>", escape_html(&s.code), escape_html(&s.keyword)))
        .collect()
}

/// Static website pages (website/*.html) listed next to the generated pages.
const STATIC_PAGES: [&str; 6] = [
    "/",
    "/partners.html",
    "/privacy.html",
    "/terms.html",
    "/location-terms.html",
    "/delete-account.html",
];

/// Every public page with its last change (None: not tracked), by path. The home pages change with the newest service.
pub fn sitemap_entries(services: &[SeoService], places: &[Place]) -> BTreeMap<String, Option<String>> {
    let mut out: BTreeMap<String, Option<String>> = STATIC_PAGES.iter().map(|p| ((*p).to_string(), None)).collect();
    let newest = services.iter().map(|s| s.lastmod.clone()).max();
    out.insert("/".into(), newest.clone());
    out.insert("/en/".into(), newest);
    for s in services {
        out.insert(format!("/c/{}", s.code), Some(s.lastmod.clone()));
        out.insert(format!("/en/c/{}", s.code), Some(s.lastmod.clone()));
        for pl in places {
            out.insert(format!("/c/{}/{}", s.code, pl.code), Some(s.lastmod.clone()));
        }
    }
    out
}

pub fn sitemap_xml(base: &str, entries: &BTreeMap<String, Option<String>>) -> String {
    let mut s = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
    for (p, lastmod) in entries {
        s.push_str(&format!("  <url><loc>{}</loc>", escape_html(&format!("{base}{p}"))));
        if let Some(d) = lastmod {
            s.push_str(&format!("<lastmod>{d}</lastmod>"));
        }
        s.push_str("</url>\n");
    }
    s.push_str("</urlset>\n");
    s
}

pub fn robots_txt(base: &str) -> String {
    let rules = "Allow: /\nDisallow: /admin/\nDisallow: /app/\nDisallow: /v1/\n";
    format!("User-agent: *\n{rules}\nUser-agent: Yeti\n{rules}\nSitemap: {base}/sitemap.xml\n")
}

pub struct Notice {
    pub id: Uuid,
    pub title: String,
    pub body: String,
    pub at: DateTime<Utc>,
}

pub fn rss_xml(base: &str, brand: &str, items: &[Notice]) -> String {
    let mut s = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<rss version=\"2.0\">\n<channel>\n<title>{}</title>\n<link>{}/</link>\n<description>{}</description>\n",
        escape_html(&format!("{brand} 공지")),
        escape_html(base),
        escape_html(&format!("{brand} 공지사항"))
    );
    for n in items {
        s.push_str(&format!(
            "<item>\n<title>{}</title>\n<link>{}/</link>\n<guid isPermaLink=\"false\">{}</guid>\n<pubDate>{}</pubDate>\n<description>{}</description>\n</item>\n",
            escape_html(&n.title), escape_html(base), n.id, n.at.to_rfc2822(), escape_html(&n.body)
        ));
    }
    s.push_str("</channel>\n</rss>\n");
    s
}

/// 1200x630 share card: brand colour, place and service, price. SVG, because a PNG encoder would be a new
/// dependency; crawlers that refuse SVG (some KakaoTalk previews) fall back to the page title and description.
pub fn og_svg(brand: &str, color: &str, title: &str, price: &str) -> String {
    format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1200\" height=\"630\" viewBox=\"0 0 1200 630\">\n\
<rect width=\"1200\" height=\"630\" fill=\"{}\"/>\n\
<text x=\"80\" y=\"120\" font-family=\"sans-serif\" font-size=\"36\" fill=\"#ffffff\" opacity=\"0.85\">{}</text>\n\
<text x=\"80\" y=\"330\" font-family=\"sans-serif\" font-size=\"84\" font-weight=\"700\" fill=\"#ffffff\">{}</text>\n\
<text x=\"80\" y=\"440\" font-family=\"sans-serif\" font-size=\"48\" fill=\"#ffffff\">{}</text>\n</svg>\n",
        escape_html(color),
        escape_html(brand),
        escape_html(title),
        escape_html(price)
    )
}

fn find_service(all: &[SeoService], code: &str) -> ApiResult<SeoService> {
    all.iter().find(|s| s.code == code).cloned().ok_or(ApiError::NotFound)
}

fn find_place(places: &[Place], code: &str) -> ApiResult<Place> {
    places.iter().find(|p| p.code == code).cloned().ok_or(ApiError::NotFound)
}

async fn og_image(State(s): State<AppState>, Path((service, district)): Path<(String, String)>) -> ApiResult<Response> {
    let business = business_value(&s.db).await?;
    let brand = Brand::from_value(&base_url(&s), &business).ok_or(ApiError::NotFound)?;
    let svc = find_service(&services(&s.db).await?, &service)?;
    let place = find_place(&places(&s.db, &business).await?, &district)?;
    let title = format!("{} {}", place.name, svc.keyword);
    let svg = og_svg(&brand.name, &brand.color, &title, &price_text(svc.from));
    Ok(([(header::CONTENT_TYPE, "image/svg+xml"), (header::CACHE_CONTROL, CACHE_CONTROL)], svg).into_response())
}

fn html(body: String) -> Response {
    (
        [(header::CONTENT_TYPE, "text/html; charset=utf-8"), (header::CACHE_CONTROL, CACHE_CONTROL)],
        body,
    )
        .into_response()
}

fn xml(body: String, content_type: &'static str) -> Response {
    ([(header::CONTENT_TYPE, content_type), (header::CACHE_CONTROL, CACHE_CONTROL)], body).into_response()
}

fn base_url(s: &AppState) -> String {
    s.config.public_base_url.trim_end_matches('/').to_string()
}

pub(crate) async fn business_value(db: &PgPool) -> ApiResult<Value> {
    let v: Option<Value> = sqlx::query_scalar("SELECT value FROM settings WHERE key = $1")
        .bind(BUSINESS_KEY)
        .fetch_optional(db)
        .await?;
    Ok(v.unwrap_or_else(|| json!({})))
}

async fn service_page(State(s): State<AppState>, Path(service): Path<String>) -> ApiResult<Response> {
    page(&s, &service, None).await
}

async fn place_page(State(s): State<AppState>, Path((service, district)): Path<(String, String)>) -> ApiResult<Response> {
    page(&s, &service, Some(&district)).await
}

async fn page(s: &AppState, service: &str, place: Option<&str>) -> ApiResult<Response> {
    let base = base_url(s);
    let business = business_value(&s.db).await?;
    let brand = Brand::from_value(&base, &business).ok_or(ApiError::NotFound)?;
    let all = services(&s.db).await?;
    let svc = find_service(&all, service)?;
    let places = places(&s.db, &business).await?;
    let place = place.map(|code| find_place(&places, code)).transpose()?;
    let page = ServicePage {
        faqs: owner_faqs(&s.db).await?,
        verify: verification_tokens(&business),
        stores: stores(&business),
        review_count: 0,
        review_avg: 0.0,
        reviews: Vec::new(),
        base,
        brand,
        svc,
        place,
        places,
        services: all,
    };
    let page = with_reviews(&s.db, page).await?;
    Ok(html(render_service_page(&page)))
}

fn verification_tokens(business: &Value) -> Vec<(&'static str, String)> {
    [
        ("google-site-verification", "google_site_verification"),
        ("naver-site-verification", "naver_site_verification"),
    ]
    .into_iter()
    .filter_map(|(meta, key)| text(business, key).map(|t| (meta, t)))
    .collect()
}

async fn owner_faqs(db: &PgPool) -> ApiResult<Vec<(String, String)>> {
    let rows: Vec<(Value, Value)> = sqlx::query_as("SELECT title, body FROM content_items WHERE kind = 'faq' AND active ORDER BY sort_order LIMIT $1")
        .bind(FAQ_LIMIT as i64)
        .fetch_all(db)
        .await?;
    Ok(rows
        .iter()
        .map(|(q, a)| (localized(q), localized(&a["text"])))
        .filter(|(q, a)| !q.is_empty() && !a.is_empty())
        .collect())
}

/// Reviews of the service anywhere: a region is a set of districts, and one region's few reviews would say little.
async fn with_reviews(db: &PgPool, mut page: ServicePage) -> ApiResult<ServicePage> {
    let (count, avg): (i64, Option<f64>) = sqlx::query_as(
        "SELECT count(*), avg(r.rating)::float8 FROM reviews r JOIN bookings b ON b.id = r.booking_id
         WHERE NOT r.hidden AND b.service_code = $1",
    )
    .bind(&page.svc.code)
    .fetch_one(db)
    .await?;
    let rows: Vec<(i16, String, String)> = sqlx::query_as(
        "SELECT r.rating, left(r.body, $2), u.name FROM reviews r JOIN bookings b ON b.id = r.booking_id JOIN users u ON u.id = r.user_id
         WHERE NOT r.hidden AND r.body <> '' AND b.service_code = $1
         ORDER BY r.created_at DESC LIMIT $3",
    )
    .bind(&page.svc.code)
    .bind(SNIPPET_CHARS)
    .bind(REVIEW_SNIPPETS)
    .fetch_all(db)
    .await?;
    page.review_count = count;
    page.review_avg = avg.unwrap_or(0.0);
    page.reviews = rows
        .into_iter()
        .map(|(rating, body, name)| Review {
            rating,
            body: redact_contacts(&body),
            name: mask_name(&name),
        })
        .collect();
    Ok(page)
}

async fn sitemap(State(s): State<AppState>) -> ApiResult<Response> {
    let business = business_value(&s.db).await?;
    let entries = sitemap_entries(&services(&s.db).await?, &places(&s.db, &business).await?);
    Ok(xml(sitemap_xml(&base_url(&s), &entries), "application/xml; charset=utf-8"))
}

async fn robots(State(s): State<AppState>) -> Response {
    xml(robots_txt(&base_url(&s)), "text/plain; charset=utf-8")
}

async fn notices_feed(State(s): State<AppState>) -> ApiResult<Response> {
    let base = base_url(&s);
    let business = business_value(&s.db).await?;
    let brand = text(&business, "name").ok_or(ApiError::NotFound)?;
    let rows: Vec<(Uuid, Value, Value, DateTime<Utc>)> = sqlx::query_as(
        "SELECT id, title, body, created_at FROM content_items
         WHERE kind = 'notice' AND active AND (starts_at IS NULL OR starts_at <= now()) AND (ends_at IS NULL OR ends_at > now())
         ORDER BY created_at DESC LIMIT $1",
    )
    .bind(NOTICE_ITEMS)
    .fetch_all(&s.db)
    .await?;
    let items: Vec<Notice> = rows
        .into_iter()
        .map(|(id, title, body, at)| Notice {
            id,
            title: localized(&title),
            body: localized(&body["text"]),
            at,
        })
        .collect();
    Ok(xml(rss_xml(&base, &brand, &items), "application/rss+xml; charset=utf-8"))
}

/// `googleTOKEN.html` / `naverTOKEN.html`, where TOKEN is the configured verification value. Anything else is 404.
async fn verification_file(State(s): State<AppState>, Path(file): Path<String>) -> ApiResult<Response> {
    if !file.ends_with(".html") {
        return Err(ApiError::NotFound);
    }
    let business = business_value(&s.db).await?;
    if let Some(token) = text(&business, "google_site_verification").filter(|t| file == format!("google{t}.html")) {
        return Ok((
            [(header::CONTENT_TYPE, "text/html; charset=utf-8")],
            format!("google-site-verification: google{}.html\n", escape_html(&token)),
        )
            .into_response());
    }
    if let Some(token) = text(&business, "naver_site_verification").filter(|t| file == format!("naver{t}.html")) {
        // Search Advisor's download is plain text naming the file, like Google's; it checks that content.
        return Ok((
            [(header::CONTENT_TYPE, "text/html; charset=utf-8")],
            format!("naver-site-verification: naver{}.html\n", escape_html(&token)),
        )
            .into_response());
    }
    Err(ApiError::NotFound)
}

#[cfg(test)]
mod tests {
    use super::*;
    use domain::{Won, catalog::UnitOption};

    fn brand() -> Brand {
        Brand {
            name: "테스트<청소>".into(),
            phone: Some("062-123-4567".into()),
            address: Some("광주광역시 북구 첨단과기로 1".into()),
            logo: Some("https://example.com/logo.png".into()),
            og: None,
            color: DEFAULT_COLOR.into(),
            company: vec![("상호", "테스트 주식회사".into())],
        }
    }

    fn svc(code: &str, keyword: &str, from: Option<i64>) -> SeoService {
        SeoService {
            code: code.into(),
            keyword: keyword.into(),
            english: "X".into(),
            from,
            desc: String::new(),
            desc_en: String::new(),
            lastmod: "2026-12-01".into(),
        }
    }

    fn places() -> Vec<Place> {
        vec![
            Place {
                code: "gwangju".into(),
                name: "광주".into(),
            },
            Place {
                code: "jeonnam".into(),
                name: "전남".into(),
            },
        ]
    }

    fn page(from: Option<i64>, place: Option<usize>, reviews: i64) -> ServicePage {
        let main = svc("move_in", "입주청소", from);
        ServicePage {
            base: "https://example.com".into(),
            brand: brand(),
            services: vec![main.clone(), svc("aircon", "에어컨청소", None)],
            svc: main,
            place: place.map(|i| places()[i].clone()),
            places: places(),
            faqs: vec![("환불은요?".into(), "방문 2일 전까지 전액 환불이에요.".into())],
            review_count: reviews,
            review_avg: 4.666,
            reviews: vec![Review {
                rating: 5,
                body: "좋아요 </script>".into(),
                name: "김*".into(),
            }],
            verify: vec![("google-site-verification", "abc123".into())],
            stores: vec![("App Store", "https://apps.apple.com/kr/app/id1".into())],
        }
    }

    fn json_ld_of(html: &str) -> Value {
        let start = html.find("application/ld+json\">").unwrap() + "application/ld+json\">".len();
        let end = start + html[start..].find("</script>").unwrap();
        serde_json::from_str(&html[start..end]).expect("valid JSON-LD")
    }

    #[test]
    fn from_price_follows_pricing_model() {
        let unit = Pricing::Unit {
            units: vec![
                UnitOption {
                    label_key: "a".into(),
                    minutes: 60,
                    price: Won(99_000),
                },
                UnitOption {
                    label_key: "b".into(),
                    minutes: 90,
                    price: Won(59_000),
                },
            ],
        };
        let s = seo_service("move_in", &unit, &json!({}), "2026-12-04").unwrap();
        assert_eq!((s.keyword.as_str(), s.from), ("입주청소", Some(59_000)));
        assert_eq!(seo_service("aircon", &Pricing::Quote, &json!({}), "x").unwrap().from, None);
        let own = seo_service(
            "cafe",
            &Pricing::Quote,
            &json!({"name": {"ko": " 카페 청소 ", "en": "Cafe"}, "desc": "매장"}),
            "x",
        )
        .unwrap();
        assert_eq!((own.keyword.as_str(), own.english.as_str(), own.desc.as_str()), ("카페 청소", "Cafe", "매장"));
        assert!(seo_service("nameless", &Pricing::Quote, &json!({}), "x").is_none());
        assert_eq!(price_text(None), "방문 견적");
        assert_eq!(price_text(Some(45_000)), "45,000원부터");
    }

    #[test]
    fn krw_groups_thousands() {
        assert_eq!(krw(0), "0원");
        assert_eq!(krw(999), "999원");
        assert_eq!(krw(45_000), "45,000원");
        assert_eq!(krw(1_234_567), "1,234,567원");
    }

    #[test]
    fn region_page_has_keywords_and_escapes_brand() {
        let h = render_service_page(&page(Some(45_000), Some(0), 0));
        assert!(h.contains("<title>광주 입주청소 가격·비용 상담 예약 | 테스트&lt;청소&gt;</title>"));
        assert!(h.contains("<link rel=\"canonical\" href=\"https://example.com/c/move_in/gwangju\">"));
        assert!(h.contains("<h1>광주 입주청소</h1>"));
        assert!(h.contains("utm_source=seo&amp;utm_medium=organic&amp;utm_campaign=move_in_gwangju"));
        assert!(h.contains("<meta name=\"google-site-verification\" content=\"abc123\">"));
        assert!(h.contains("<p class=\"price\">45,000원부터</p>"));
        assert!(h.contains("<a href=\"https://example.com/c/aircon/gwangju\">광주 에어컨청소</a>"));
        assert!(!h.contains("hreflang") && !h.contains("추가 금액") && !h.contains("1분"));
        assert_eq!(h.matches("</head>").count(), 1);
    }

    #[test]
    fn service_page_links_regions_and_english() {
        let h = render_service_page(&page(Some(45_000), None, 0));
        assert!(h.contains("<link rel=\"alternate\" hreflang=\"en\" href=\"https://example.com/en/c/move_in\">"));
        assert!(h.contains("<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://example.com/c/move_in\">"));
        assert!(h.contains("<a href=\"https://example.com/c/move_in/jeonnam\">전남 입주청소</a>"));
        assert!(h.contains("https://example.com/assets/og-image.png"));
        assert!(h.contains("<p>아파트 입주청소, 신축 입주청소,"), "the guide intro with the searched phrases");
        assert!(h.contains("<summary>입주청소 비용은 평수에 따라 달라지나요?</summary>"));
    }

    #[test]
    fn json_ld_is_valid_and_has_no_rating_without_reviews() {
        let ld = json_ld_of(&render_service_page(&page(Some(59_000), Some(1), 0)));
        let graph = ld["@graph"].as_array().unwrap();
        assert_eq!(graph[0]["@type"], "HomeAndConstructionBusiness");
        assert!(graph[0].get("aggregateRating").is_none());
        assert_eq!(graph[0]["areaServed"].as_array().unwrap().len(), 2);
        assert_eq!(graph[1]["areaServed"]["name"], "전남");
        assert_eq!(graph[1]["offers"]["@type"], "AggregateOffer");
        assert_eq!(graph[1]["offers"]["lowPrice"], 59_000);
        assert_eq!(graph[2]["@type"], "FAQPage");
        let faq = graph[2]["mainEntity"].as_array().unwrap();
        assert_eq!(faq.len(), 7, "price, booking, regions, the 3 guide questions, then the owner's");
        assert_eq!(faq[3]["name"], "입주청소는 언제 하는 게 좋나요?");
    }

    #[test]
    fn aggregate_rating_only_with_real_reviews_and_script_is_safe() {
        let raw = render_service_page(&page(None, None, 7));
        let ld = json_ld_of(&raw);
        assert_eq!(ld["@graph"][0]["aggregateRating"]["reviewCount"], 7);
        assert_eq!(ld["@graph"][0]["aggregateRating"]["ratingValue"], "4.7");
        assert!(ld["@graph"][1].get("offers").is_none(), "quote service has no offer");
        assert!(raw.contains("<p class=\"price\">방문 견적</p>"));
    }

    #[test]
    fn script_json_cannot_close_its_element() {
        let out = script_json(&json!({ "name": "</script><script>alert(1)" }));
        assert!(!out.contains("</script"));
        assert_eq!(serde_json::from_str::<Value>(&out).unwrap()["name"], "</script><script>alert(1)");
    }

    #[test]
    fn sitemap_lists_every_page_with_its_last_change() {
        let services = [
            svc("move_in", "입주청소", Some(1)),
            SeoService {
                lastmod: "2026-11-02".into(),
                ..svc("aircon", "에어컨청소", None)
            },
        ];
        let e = sitemap_entries(&services, &places());
        assert_eq!(e["/"].as_deref(), Some("2026-12-01"));
        assert_eq!(e["/c/aircon/jeonnam"].as_deref(), Some("2026-11-02"));
        assert_eq!(e["/privacy.html"], None);
        assert_eq!(e.len(), 7 + 2 * 4);
        let x = sitemap_xml("https://example.com", &e);
        assert!(x.contains("<url><loc>https://example.com/c/move_in/gwangju</loc><lastmod>2026-12-01</lastmod></url>"));
        assert!(x.contains("<url><loc>https://example.com/terms.html</loc></url>"));
        assert_eq!(
            seo_links(&services),
            "<li><a href=\"/c/move_in\">입주청소</a></li><li><a href=\"/c/aircon\">에어컨청소</a></li>"
        );
    }

    #[test]
    fn an_address_gives_its_province() {
        assert_eq!(address_place(Some("광주광역시 북구 첨단과기로 1")).unwrap().code, "gwangju");
        assert_eq!(address_place(Some("전라남도 나주시")).unwrap().name, "전남");
        assert_eq!(address_place(Some("경기도 광주시")).unwrap().code, "gyeonggi");
        assert!(address_place(Some("Somewhere")).is_none());
        assert!(address_place(None).is_none());
    }

    #[test]
    fn robots_points_at_sitemap_and_blocks_admin() {
        let r = robots_txt("https://example.com");
        assert!(r.contains("Sitemap: https://example.com/sitemap.xml"));
        assert!(r.contains("Disallow: /admin/"));
        assert!(r.contains("User-agent: Yeti"));
    }

    #[test]
    fn rss_items_escape_and_carry_dates() {
        let at = DateTime::parse_from_rfc3339("2026-11-01T00:00:00Z").unwrap().with_timezone(&Utc);
        let items = [Notice {
            id: Uuid::nil(),
            title: "점검 & 안내".into(),
            body: "<b>x</b>".into(),
            at,
        }];
        let x = rss_xml("https://example.com", "다해", &items);
        assert!(x.contains("<title>점검 &amp; 안내</title>"));
        assert!(x.contains("<description>&lt;b&gt;x&lt;/b&gt;</description>"));
        assert!(x.contains("<pubDate>Sun, 1 Nov 2026 00:00:00 +0000</pubDate>"));
    }

    #[test]
    fn verification_tokens_are_strict() {
        assert!(is_verification_token("abc-DEF_123"));
        assert!(!is_verification_token(""));
        assert!(!is_verification_token("a\"b"));
        assert!(!is_verification_token("a b"));
    }

    #[test]
    fn og_card_escapes_and_uses_brand_colour() {
        let svg = og_svg("다해 <b>", "#187A8F", "광주 입주청소", "45,000원부터");
        assert!(svg.contains("width=\"1200\" height=\"630\""));
        assert!(svg.contains("fill=\"#187A8F\""));
        assert!(svg.contains("다해 &lt;b&gt;"));
        assert!(!svg.contains("<b>"));
    }

    #[test]
    fn keyword_pages_cover_the_new_services() {
        for code in ["whole_home", "window", "disinfection", "aircon", "sofa", "mattress"] {
            assert!(keyword(code).is_some(), "no keyword page for {code}");
        }
        assert_eq!(keyword("window"), Some(("창문청소", "Window cleaning")));
        assert_eq!(keyword("unknown_code"), None);
    }

    #[test]
    fn brand_colour_falls_back_when_invalid() {
        let b = Brand::from_value("https://x", &json!({"name": "다해", "primary_color": "red"})).unwrap();
        assert_eq!(b.color, DEFAULT_COLOR);
    }

    #[test]
    fn company_block_names_the_hosting_provider() {
        let b = Brand::from_value(
            "https://x",
            &json!({"name": "다해", "company": {"legal_name": "예시(주)", "hosting_provider": "예시호스팅(주)"}}),
        )
        .unwrap();
        assert_eq!(
            b.company,
            vec![("상호", "예시(주)".to_string()), ("호스팅 제공자", "예시호스팅(주)".to_string())]
        );
    }

    #[test]
    fn brand_needs_a_name_and_a_public_logo_url() {
        assert!(Brand::from_value("https://x", &json!({})).is_none());
        let b = Brand::from_value("https://x", &json!({"name": "다해", "logo_url": "/files/a.png"})).unwrap();
        assert_eq!(b.logo.as_deref(), Some("https://x/v1/files/a.png"), "served unsigned at /v1/files, not /files");
        assert!(b.og.is_none());
    }

    #[test]
    fn share_image_uses_the_brand_card_when_set() {
        let mut p = page(None, Some(0), 0);
        assert!(p.og_url().ends_with("/c/move_in/gwangju/og.svg"), "SVG fallback");
        let v = json!({"name": "다해", "brand_assets": {"og_1200": "/files/b.png"}});
        p.brand = Brand::from_value("https://example.com", &v).unwrap();
        assert_eq!(p.og_url(), "https://example.com/v1/files/b.png");
        assert!(render_service_page(&p).contains("<meta property=\"og:image\" content=\"https://example.com/v1/files/b.png\">"));
    }

    #[test]
    fn store_links_are_https_only() {
        let s = stores(&json!({"app_store_url": "https://apps.apple.com/x", "play_store_url": "http://bad"}));
        assert_eq!(s, vec![("App Store", "https://apps.apple.com/x".to_string())]);
    }
}
