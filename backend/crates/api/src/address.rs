// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! 도로명주소 검색 API (business.juso.go.kr) proxy. The confirm key (`confmKey`) stays on the
//! server; the app only receives address hits. Keywords are checked before they leave us.

use crate::providers::ProviderError;
use serde::Serialize;
use serde_json::Value;

// Source: business.juso.go.kr/jst/jstRoadNmAddrApiSearch (request: GET addrLinkApi.do; confmKey, currentPage,
// countPerPage, keyword, resultType=json). Official 404 on apiExprn.do; params confirmed via K-PaaS guide only.
// shortcut: keyword symbol/SQL-word filter is our policy, not a documented Juso rule; the provider's
// security appliance blocks SQL-like input anyway. Revisit if Juso publishes an exact list.
pub const JUSO_API: &str = "https://business.juso.go.kr/addrlink/addrLinkApi.do";
pub const PAGE_SIZE: u32 = 10;
pub const MAX_PAGE: u32 = 100;
const MIN_CHARS: usize = 2;
const MAX_CHARS: usize = 100;
/// Characters that have no place in an address and are the usual SQL-injection carriers.
const FORBIDDEN_CHARS: [char; 8] = ['\'', '"', ';', '%', '\\', '<', '>', '`'];
/// Whole words the provider's guide rejects (SQL keywords), matched case-insensitively.
const FORBIDDEN_WORDS: [&str; 10] = ["select", "insert", "update", "delete", "drop", "alter", "union", "truncate", "exec", "create"];

#[derive(Debug, PartialEq, Eq)]
pub struct Invalid(pub &'static str);

/// One road-address result, trimmed to what the app shows. Zip and building name come from the provider.
#[derive(Debug, PartialEq, Eq, Serialize)]
pub struct Hit {
    pub road_address: String,
    pub jibun_address: String,
    pub zip_code: String,
    pub building_name: String,
    /// Five-digit 시군구 code: the first five digits of the provider's 10-digit `admCd`.
    pub district_code: String,
}

/// 시·도 part of a 시군구 code (its first two digits) and the province page code it belongs to (seo::PROVINCES). 42 and
/// 45 are 강원 and 전북 before they became 51 and 52; rows saved under the old codes keep working. Seoul (11) is left
/// out: its 25 codes are checked by name, so a made-up 11xxx code is refused.
const PROVINCE_CODES: [(&str, &str); 18] = [
    ("26", "busan"),
    ("27", "daegu"),
    ("28", "incheon"),
    ("29", "gwangju"),
    ("30", "daejeon"),
    ("31", "ulsan"),
    ("36", "sejong"),
    ("41", "gyeonggi"),
    ("42", "gangwon"),
    ("51", "gangwon"),
    ("43", "chungbuk"),
    ("44", "chungnam"),
    ("45", "jeonbuk"),
    ("52", "jeonbuk"),
    ("46", "jeonnam"),
    ("47", "gyeongbuk"),
    ("48", "gyeongnam"),
    ("50", "jeju"),
];

/// Whether `road` lies in the district `code` (the 시군구 code juso.go.kr gives, the first five digits of `admCd`). A
/// Seoul district's Korean name must be a whole word of the address (rows saved before nationwide addresses).
/// Elsewhere the address must start with the code's 시·도 and then name a 시, 군 or 구 (세종 has none).
// shortcut: outside Seoul the 시·군·구 word is not matched against the code (no nationwide name table to go stale);
// add one if a wrong 시·군·구 code within the right 시·도 ever matters.
pub fn road_in_district(road: &str, code: &str) -> bool {
    let words: Vec<&str> = road.split_whitespace().collect();
    if let Some(d) = crate::seo::SEOUL_DISTRICTS.iter().find(|d| d.0 == code) {
        return words.contains(&d.1);
    }
    let Some(province) = PROVINCE_CODES.iter().find(|p| code.starts_with(p.0)).map(|p| p.1) else {
        return false;
    };
    if crate::seo::address_place(Some(road)).is_none_or(|p| p.code != province) {
        return false;
    }
    province == "sejong" || words.get(1).is_some_and(|w| w.ends_with(['시', '군', '구']))
}

/// Whether a district code is in the console's service regions: a region's legal-dong prefix covers all or part of
/// it. No prefixes set means no limit.
pub fn in_service_area(code: &str, prefixes: &[String]) -> bool {
    prefixes.is_empty() || prefixes.iter().any(|p| code.starts_with(p.as_str()) || p.starts_with(code))
}

/// A typed road with no Seoul district in it gets the chosen one in front ("테헤란로 152" with 강남구 ->
/// "서울특별시 강남구 테헤란로 152"), so typed entry saves when search is off or down. A road naming any district is
/// only trimmed: [`road_in_district`] still refuses one that names another district.
pub fn with_district(road: &str, code: &str) -> String {
    let road = road.trim();
    let named = road.split_whitespace().any(|w| crate::seo::SEOUL_DISTRICTS.iter().any(|d| d.1 == w));
    match crate::seo::SEOUL_DISTRICTS.iter().find(|d| d.0 == code) {
        Some(d) if !named && !road.is_empty() => format!("서울특별시 {} {road}", d.1),
        _ => road.to_string(),
    }
}

/// Collapses whitespace, then rejects keywords the provider refuses (length, symbols, SQL words).
pub fn clean_keyword(raw: &str) -> Result<String, Invalid> {
    let q = raw.split_whitespace().collect::<Vec<_>>().join(" ");
    let len = q.chars().count();
    if !(MIN_CHARS..=MAX_CHARS).contains(&len) || q.chars().any(char::is_control) {
        return Err(Invalid("invalid_query"));
    }
    if q.contains(FORBIDDEN_CHARS) || q.contains("--") {
        return Err(Invalid("invalid_query"));
    }
    if q.split(' ').any(|w| FORBIDDEN_WORDS.contains(&w.to_ascii_lowercase().as_str())) {
        return Err(Invalid("invalid_query"));
    }
    Ok(q)
}

fn text(v: &Value) -> String {
    v.as_str().unwrap_or_default().trim().to_string()
}

/// Reads the provider's JSON. Any `errorCode` other than "0" is an upstream failure.
/// Source: business.juso.go.kr 검색 API. The docs disagree on the wrapper: the official shape is
/// `results.common` / `results.juso`; the K-PaaS guide (https://github.com/K-PaaS/application-platform-guide/blob/master/user_guide/development_platform/road_address.md)
/// shows `common` / `juso` at the top level. Accept both until the official page is confirmed.
pub fn parse(v: &Value) -> Result<Vec<Hit>, ProviderError> {
    let root = if v["results"].is_object() { &v["results"] } else { v };
    match root["common"]["errorCode"].as_str() {
        Some("0") => {}
        Some(code) => return Err(ProviderError::Upstream(format!("juso error {code}"))),
        None => return Err(ProviderError::Upstream("juso response shape".into())),
    }
    let items = root["juso"].as_array().map_or(&[][..], Vec::as_slice);
    Ok(items
        .iter()
        .map(|j| Hit {
            road_address: text(&j["roadAddr"]),
            jibun_address: text(&j["jibunAddr"]),
            zip_code: text(&j["zipNo"]),
            building_name: text(&j["bdNm"]),
            district_code: text(&j["admCd"]).chars().take(5).collect(),
        })
        .collect())
}

/// Same as [`search`] against `base`; tests point it at a local fake.
pub async fn search_at(http: &reqwest::Client, base: &str, key: &str, keyword: &str, page: u32) -> Result<Vec<Hit>, ProviderError> {
    let page = page.to_string();
    let count = PAGE_SIZE.to_string();
    let resp = http
        .get(base)
        .query(&[
            ("confmKey", key),
            ("currentPage", page.as_str()),
            ("countPerPage", count.as_str()),
            ("keyword", keyword),
            ("resultType", "json"),
        ])
        .send()
        .await
        .map_err(|e| ProviderError::Upstream(e.to_string()))?;
    if !resp.status().is_success() {
        return Err(ProviderError::Upstream(format!("status {}", resp.status())));
    }
    let body: Value = resp.json().await.map_err(|e| ProviderError::Upstream(e.to_string()))?;
    parse(&body)
}

/// Road-address search. `keyword` must already be cleaned with [`clean_keyword`].
pub async fn search(http: &reqwest::Client, key: &str, keyword: &str, page: u32) -> Result<Vec<Hit>, ProviderError> {
    search_at(http, JUSO_API, key, keyword, page).await
}

/// Juso answers that refuse the key itself: E0001 not approved, E0014 approval expired.
const KEY_REFUSED: [&str; 2] = ["E0001", "E0014"];

/// True when a [`search`] failure means the confirm key is wrong, not that the provider is down.
pub fn key_refused(e: &ProviderError) -> bool {
    matches!(e, ProviderError::Upstream(m) if KEY_REFUSED.iter().any(|c| *m == format!("juso error {c}")))
}

/// Setup-wizard check: a fixed keyword must return a clean response.
pub async fn check(http: &reqwest::Client, key: &str) -> Result<(), ProviderError> {
    search(http, key, "세종대로", 1).await.map(|_| ())
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::{Json, Router, extract::Query, routing::get};
    use serde_json::json;
    use std::collections::HashMap;

    #[test]
    fn keyword_rules_block_symbols_and_sql_words() {
        assert_eq!(clean_keyword("  테헤란로   123 ").as_deref(), Ok("테헤란로 123"));
        assert_eq!(clean_keyword("a"), Err(Invalid("invalid_query")));
        assert_eq!(clean_keyword(&"가".repeat(101)), Err(Invalid("invalid_query")));
        for bad in ["강남' OR 1=1", "x\"y", "a;b", "100%", "a--b", "<script>", "SELECT addr", "drop table"] {
            assert_eq!(clean_keyword(bad), Err(Invalid("invalid_query")), "{bad}");
        }
        // SQL words inside a longer word are not rejected: "selection" is a fine street-name fragment.
        assert!(clean_keyword("selection road").is_ok());
    }

    #[test]
    fn parse_maps_hits_and_provider_errors() {
        let ok = json!({"results": {"common": {"errorCode": "0", "totalCount": "1"}, "juso": [
            {"roadAddr": " 서울 강남구 테헤란로 1 ", "jibunAddr": "서울 강남구 역삼동 1", "zipNo": "06234", "bdNm": "빌딩", "admCd": "1168010100"}
        ]}});
        let hits = parse(&ok).expect("hits");
        assert_eq!(
            hits,
            vec![Hit {
                road_address: "서울 강남구 테헤란로 1".into(),
                jibun_address: "서울 강남구 역삼동 1".into(),
                zip_code: "06234".into(),
                building_name: "빌딩".into(),
                district_code: "11680".into(),
            }]
        );
        let none = json!({"results": {"common": {"errorCode": "0"}}});
        assert!(parse(&none).expect("empty").is_empty());
        let flat = json!({"common": {"errorCode": "0"}, "juso": [{"roadAddr": " flat ", "jibunAddr": "", "zipNo": "", "bdNm": ""}]});
        assert_eq!(parse(&flat).expect("flat shape")[0].road_address, "flat");
        let bad_key = json!({"results": {"common": {"errorCode": "E0001"}}});
        assert!(matches!(parse(&bad_key), Err(ProviderError::Upstream(_))));
        assert!(key_refused(&parse(&bad_key).unwrap_err()), "E0001 is a wrong key");
        let expired = json!({"results": {"common": {"errorCode": "E0014"}}});
        assert!(key_refused(&parse(&expired).unwrap_err()), "E0014 is an expired key");
        let busy = json!({"results": {"common": {"errorCode": "-999"}}});
        assert!(!key_refused(&parse(&busy).unwrap_err()), "a system error is not the key");
        assert!(matches!(parse(&json!({})), Err(ProviderError::Upstream(_))));
    }

    /// Fake provider: echoes the query it received, so the test can check the parameters sent.
    async fn fake(Query(q): Query<HashMap<String, String>>) -> Json<Value> {
        let ok = q.get("confmKey").map(String::as_str) == Some("KEY-1") && q.get("resultType").map(String::as_str) == Some("json");
        if !ok {
            return Json(json!({"results": {"common": {"errorCode": "E0001"}}}));
        }
        // The road address carries the received keyword, page and page size back to the test.
        let echo = format!("{}|{}|{}", q["keyword"], q["currentPage"], q["countPerPage"]);
        Json(json!({"results": {"common": {"errorCode": "0"}, "juso": [{"roadAddr": echo, "jibunAddr": "j", "zipNo": "z", "bdNm": ""}]}}))
    }

    async fn serve() -> String {
        let app = Router::new().route("/addr", get(fake));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.expect("bind fake");
        let addr = listener.local_addr().expect("fake addr");
        tokio::spawn(async move { axum::serve(listener, app).await.expect("fake serves") });
        format!("http://{addr}/addr")
    }

    #[test]
    fn typed_road_takes_the_chosen_district_only_when_it_names_none() {
        assert_eq!(with_district(" 테헤란로 152 ", "11680"), "서울특별시 강남구 테헤란로 152");
        assert_eq!(with_district("서울 송파구 올림픽로 1", "11680"), "서울 송파구 올림픽로 1");
        assert_eq!(with_district("테헤란로 1", "99999"), "테헤란로 1");
        assert_eq!(with_district("  ", "11680"), "");
    }

    #[test]
    fn road_must_name_the_chosen_district() {
        assert!(road_in_district("서울특별시 강남구 테헤란로 1", "11680"));
        assert!(!road_in_district("서울특별시 송파구 올림픽로 1", "11680"));
        // A substring is not a district: 강남구 must match as a whole word.
        assert!(!road_in_district("서울특별시 강남구청길 1", "11680"));
        assert!(!road_in_district("서울특별시 강남구 테헤란로 1", "99999"));
    }

    #[test]
    fn any_district_in_the_country_saves_when_the_road_is_in_it() {
        // 나주시 (46170) and 광주 남구 (29155), as juso.go.kr writes them; made-up street numbers.
        assert!(road_in_district("전라남도 나주시 빛가람로 101", "46170"));
        assert!(road_in_district("광주광역시 남구 봉선로 12", "29155"));
        assert!(road_in_district("전남 나주시 빛가람로 101", "46170"));
        assert!(road_in_district("경기도 수원시 영통구 광교로 1", "41117"));
        assert!(road_in_district("세종특별자치시 한누리대로 1", "36110"));
        assert!(road_in_district("전북특별자치도 전주시 완산구 효자로 1", "52111"));
        assert!(road_in_district("전라북도 전주시 완산구 효자로 1", "45111"));
        assert!(!road_in_district("전라남도 나주시 빛가람로 101", "29155"));
        assert!(!road_in_district("광주광역시 남구 봉선로 12", "46170"));
        assert!(!road_in_district("빛가람로 101", "46170"));
        assert!(!road_in_district("전라남도 빛가람로 101", "46170"));
        assert!(!road_in_district("전라남도 나주시 빛가람로 101", "99999"));
        assert!(!road_in_district("서울특별시 강남구 테헤란로 1", "11999"), "a made-up Seoul code");
        assert_eq!(with_district(" 전라남도 나주시 빛가람로 101 ", "46170"), "전라남도 나주시 빛가람로 101");
    }

    #[test]
    fn the_service_area_is_the_console_regions_prefixes() {
        assert!(in_service_area("46170", &[]));
        assert!(in_service_area("46170", &["46".into()]));
        assert!(in_service_area("29155", &["2915510100".into()]));
        assert!(!in_service_area("11680", &["46".into(), "29".into()]));
    }

    #[tokio::test]
    async fn search_sends_key_keyword_and_paging() {
        let base = serve().await;
        let http = reqwest::Client::new();
        let hits = search_at(&http, &base, "KEY-1", "테헤란로", 2).await.expect("search");
        assert_eq!(hits[0].road_address, "테헤란로|2|10");
        assert!(matches!(search_at(&http, &base, "WRONG", "테헤란로", 1).await, Err(ProviderError::Upstream(_))));
    }
}
