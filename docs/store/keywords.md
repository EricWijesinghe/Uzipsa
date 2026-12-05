# 우집사 검색 낱말 지도 · Uzipsa keyword map

어떤 검색어로 우집사를 찾게 하려는지, 그 낱말을 어디에 넣었는지, 왜 그렇게 골랐는지, 효과를 어떻게 보는지 한곳에 적었어요.
붙여넣을 문구: [listing-uzipsa-ko.md](listing-uzipsa-ko.md), [listing-uzipsa-en.md](listing-uzipsa-en.md). 할 일 순서: [aso-checklist.md](aso-checklist.md). 웹사이트: [../SEO.md](../SEO.md).
English summary at the end.

## 원칙

1. **검색 칸이 다른 곳은 낱말도 다르게.** 애플은 앱 이름·부제·키워드 칸만 검색에 쓰고, 세 칸의 낱말을 서로 이어 붙여 찾아 줘요 (부제의 '소파' + '청소' → '소파 청소'). 구글은 앱 이름·짧은 설명·자세한 설명을 쓰고 키워드 칸이 없어요.
2. **한 낱말은 한 번만.** 애플에서는 이름·부제에 있는 낱말을 키워드 칸에 다시 넣어도 더 잘 찾지 않고 글자만 써요. 그래서 키워드 칸은 이름·부제에 없는 낱말로만 채웠어요 (`check_listings.py` 가 막아요).
3. **붙여 쓴 말과 띄어 쓴 말 둘 다.** 사람들은 '에어컨청소'처럼 붙여서도, '에어컨 청소'처럼 띄워서도 검색해요. 부제에 '에어컨', '매트리스', '소파', '화장실', '청소'를 따로 넣어 띄어 쓴 검색을 받고, 검색이 많은 붙여 쓴 말은 이름(입주청소, 이사청소, 에어컨청소)과 키워드 칸(매트리스청소, 소파청소, 화장실청소 …)에 넣어 둘 다 잡아요. 이름의 '입주청소'·'이사청소'가 띄어 쓴 '입주 청소'·'이사 청소'로도 잡히도록 키워드 칸에 '입주', '이사'를 따로 넣었어요 (애플이 한국어 낱말을 어떻게 나누는지 공개하지 않아서, 가장 검색이 많은 두 말만 양쪽을 다 넣었어요).
4. **실제로 하는 서비스만.** 줄눈, 이사(짐 나르기), 사무실 청소처럼 우집사가 하지 않는 일은 넣지 않아요. 검색으로 들어와도 바로 나가면 순위가 떨어져요.
5. **경쟁 앱 이름은 쓰지 않아요.** 미소, 대리주부, 청소연구소(청연), 숨고 같은 이름을 키워드에 넣으면 애플·구글 규칙 위반이에요. 경쟁 앱의 이름·부제는 사람들이 어떤 말로 찾는지 보려고만 참고했어요 (예: '홈클리닝', '집청소', '가사서비스', '입주청소 견적').
6. **채움 말은 빼요.** '앱', '무료', '추천', 'best' 는 검색을 늘리지 않고 글자만 써요 (`check_listings.py` 가 막아요).
7. **상담 먼저.** '결제 후 추가 금액이 발생하지 않습니다', '1분 만에 예약' 은 어디에도 쓰지 않아요. 가격은 '부터' 또는 '방문 견적', 최종 금액은 상담에서 정해져요.

## 낱말 → 넣은 곳

| 검색어 | App Store (한국어) | Google Play | 웹사이트 | 왜 |
|---|---|---|---|---|
| 우집사 | 이름 | 이름, 설명 | 모든 페이지 | 브랜드. 이름 맨 앞에 둬야 '우집사' 검색 1위가 쉬워요 |
| 입주청소 | 이름 | 이름, 짧은 설명, 설명 첫 줄 | `/c/move_in`, 첫 화면 | 청소 검색어 중 검색이 가장 많고 바로 예약하려는 말 |
| 이사청소 | 이름 | 이름, 짧은 설명, 설명 첫 줄 | `/c/move_out`, 첫 화면 | 입주청소와 짝. 이사철(2~3월, 9~10월)에 많아요 |
| 홈클리닝 | 이름 | 설명 첫 줄 | 첫 화면 제목 | 앱을 찾는 사람이 많이 쓰는 말 |
| 에어컨청소 / 에어컨 | 이름 / 부제 | 이름, 짧은 설명, 설명 | `/c/aircon` | 4~7월 검색이 가장 크게 늘어요. 이름에 넣어 가장 강하게 잡아요 |
| 입주, 이사 | 키워드 | | | 이름의 입주청소·이사청소를 띄어 쓴 검색('입주 청소', '이사 청소')에도 잡히게. 짐 나르는 이사 서비스는 하지 않아요 |
| 신축 | 키워드 | | `/c/move_in` | '신축 입주청소', '신축 아파트 입주청소' |
| 매트리스 / 매트리스청소 | 부제 / 키워드 | 짧은 설명, 설명 | `/c/mattress` | 진드기 걱정으로 찾는 말 |
| 소파 / 소파청소 | 부제 / 키워드 | 짧은 설명, 설명 | `/c/sofa` | |
| 청소 | 부제 | 곳곳 | 곳곳 | 다른 낱말과 이어져요 (원룸 청소, 아파트 청소) |
| 방역, 소독 | 부제 | 짧은 설명, 설명 | `/c/disinfection` | |
| 해충, 바퀴벌레, 진드기, 빈대, 새집증후군 | 키워드 | 설명 | `/c/disinfection`, `/c/mattress` | 방역을 찾는 사람이 실제로 쓰는 말 |
| 청소업체 | 키워드 | 설명 첫 줄 | 첫 화면 | '업체'를 붙이면 맡길 곳을 찾는 사람이에요 |
| 집청소, 거주청소, 청소대행 | 키워드 | 설명 | `/c/whole_home`, 첫 화면 | 살고 있는 집 청소 |
| 원룸청소 | 키워드 | 설명 첫 줄 | `/c/studio` | 자취방·오피스텔 |
| 화장실 / 화장실청소, 욕실청소, 주방청소, 창문청소 | 부제 / 키워드 | 짧은 설명, 설명 | 각 서비스 페이지 | 부분 청소 |
| 청소도우미 | 키워드 | | | 청소할 사람을 부르려는 검색. '가사도우미'는 요리·빨래까지 기대하는 말이라 넣지 않았어요 (우집사는 청소만 해요) |
| 아파트 | 키워드 | 설명 | 모든 서비스 페이지 | '아파트 입주청소', '아파트 청소'로 이어져요 |
| 벽걸이 | 키워드 | 설명 | `/c/aircon` | '벽걸이 에어컨 청소'로 이어져요 |
| 상담 | 부제 | 곳곳 | 곳곳 | 상담 먼저 방식 |
| 입주청소 가격, 이사청소 비용, 에어컨 청소 비용 | (이어 붙여 잡혀요) | 설명 | 서비스 페이지 소개 글·자주 묻는 질문, 첫 화면 | 가격을 비교하는 검색. 숫자 대신 상담으로 정한다고 답해요 |
| 아파트 입주청소, 원룸 청소 업체, 매트리스 청소 업체, 집청소 업체 | | 설명 | 서비스 페이지 소개 글, 첫 화면 | 웹 검색의 긴 검색어 |
| 광주 입주청소 등 지역 + 서비스 | | 설명 '광주·전남' | `/c/서비스/지역` (콘솔의 서비스 지역마다) | 지역 검색. 네이버 플레이스가 가장 중요해요 ([../SEO.md](../SEO.md)) |

### 영어 (English (U.S.) 현지화)

| Search term | App Store | Google Play | Website | Why |
|---|---|---|---|---|
| Uzipsa, woojipsa, ujipsa | name / keywords | name, description | `/en/` | the brand and how people spell 우집사 in Latin letters |
| home cleaning, Korea | name | name, short, description | `/en/` title | foreigners in Korea search "home cleaning Korea" |
| move-in cleaning, move out | subtitle / keywords ("out") | short, description | `/en/c/move_in`, `/en/c/move_out` | |
| aircon, ac | subtitle / keywords | short, description | `/en/c/aircon` | Korea-English says "aircon"; "AC" for Americans |
| mattress, sofa | subtitle / keywords | short, description | `/en/c/mattress`, `/en/c/sofa` | |
| cleaner, maid, housekeeping | keywords | description | | people looking for someone to clean |
| apartment, studio, deep, window | keywords | description | `/en/` intro, service pages | combine with "cleaning" in the name: "apartment cleaning", "deep cleaning" |
| pest, disinfection | keywords | short, description | `/en/c/disinfection` | |

## 웹사이트에 넣은 것

- 첫 화면 소개 글: 입주청소 가격, 이사청소 비용, 에어컨 청소 비용, 아파트 입주청소, 집청소 업체, 청소대행을 문장 안에 한 번씩 (같은 말은 두 번까지, `website/tests/site.test.mjs` 가 검사).
- 서비스 페이지마다 소개 글 한 단락과 사람들이 실제로 묻는 질문 2~3개 (`SeoGuide.java`, Rust 서버는 `seo_guide.rs`, 같은 글). 질문은 FAQPage 구조화 데이터에도 들어가서 검색 결과에 질문이 펼쳐져 보일 수 있어요. 답은 서비스가 실제로 하는 일(콘솔의 서비스 설명)만 써요.
- 제목: `입주청소 가격·비용 상담 예약 | 우집사`, 영어는 `Move-in cleaning in Korea - price and consultation booking | Uzipsa`.
- 영어 첫 화면: apartment cleaning in Korea, move-in cleaning, aircon cleaning.
- 숨긴 글, 같은 말 반복, 하지 않는 서비스 이름은 넣지 않아요. 구글과 네이버는 이런 페이지를 낮춰요.

## 효과 보는 법

- **App Store Connect › 앱 분석 › 획득 › 소스: App Store 검색**: 검색으로 들어온 노출·다운로드. 이름·부제·키워드를 바꾼 버전이 출시된 날을 기준으로 2주, 4주 전후를 비교해요. 검색어별 숫자는 **Apple Ads** 의 검색어 보고서(광고를 켰을 때)에서 볼 수 있어요.
- **Google Play Console › 통계 › 사용자 획득 › 스토어 등록정보 방문자 획득 보고서 › 트래픽 소스: Google Play 검색**, 그리고 같은 화면의 **검색어** 표: 어떤 검색어로 몇 명이 스토어 페이지를 보고 설치했는지 나와요. 짧은 설명이나 설명을 바꾼 날을 메모해 두고 2주 뒤 비교해요.
- **직접 검색**: 한 달에 한 번, 로그아웃한 휴대폰에서 '우집사', '입주청소', '에어컨청소', '매트리스청소', '새집증후군', 'home cleaning korea' 를 검색해 몇 번째에 나오는지 적어요.
- **웹사이트**: 구글 서치 콘솔 › 실적(검색어별 노출·클릭·순위), 네이버 서치어드바이저 › 리포트 › 검색 유입. '입주청소 가격', '에어컨 청소 비용' 같은 긴 검색어가 먼저 잡혀요.
- **바꾸는 규칙**: 4주 동안 노출이 0인 낱말만 바꿔요. 한 번에 다 바꾸면 무엇이 효과였는지 알 수 없어요. 후보: 스탠드, 시스템에어컨, 오피스텔, 청소견적, 곰팡이(하지 않으면 넣지 않기).

## English summary

- Apple searches only the name, subtitle and keyword field and combines their words; Google searches the title, short and full description and has no keyword field. So the App Store keyword field holds only words that are not in the name or subtitle, and the Play title and first description lines carry the top phrases.
- Korean is searched both joined and spaced ("에어컨청소" / "에어컨 청소"): the subtitle holds the single words (에어컨, 매트리스, 소파, 화장실, 청소), the name and keyword field the most searched joined forms, and the keyword field also has 입주 and 이사 so the name's 입주청소/이사청소 match spaced searches too. 가사도우미 is left out: it promises cooking and laundry, Uzipsa only cleans.
- Only services Uzipsa really offers; no competitor names (store rules); no filler (앱, 무료, app, free); no Toss-era promises. `check_listings.py` enforces the limits, repeats, filler and promises.
- Website: each service page has a guide paragraph and 2-3 real questions (FAQPage JSON-LD), Korean on both servers (`SeoGuide.java` / `seo_guide.rs`, a test keeps them equal) and English on the Java server.
- Measure: App Store Connect analytics (App Store search source; Apple Ads search terms report for per-term numbers), Play Console store listing acquisition by search term, Search Console / Search Advisor queries. Change only words with no impressions after 4 weeks, a few at a time.
