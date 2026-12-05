# 검색 노출 안내 · Getting found in search

- 한국어: [아래](#한국어) · English: [below](#english)

---

## 한국어

### 왜 지금까지 검색에 안 나왔나요

1. **검색엔진에 등록·제출이 안 됐어요.** 구글과 네이버는 사이트를 스스로 다 찾지 않아요. 서치 콘솔과 서치어드바이저에
   사이트를 등록하고 사이트맵을 내야 페이지를 읽어 가요. 소유 확인 태그는 이미 페이지에 있지만, 사이트맵 제출과 수집 요청은
   사장님 계정에서 해야 해요.
2. **읽어 갈 페이지가 거의 없었어요.** 사이트맵에는 첫 화면과 약관 페이지만 있었고, 서비스 페이지(`/c/...`)는 서울의
   파트너가 있을 때만 열렸어요. 우집사는 광주·전남에서 직접 일하니 서비스 페이지가 모두 404 였어요.
3. **첫 화면에 사람들이 검색하는 말이 없었어요.** 제목에 입주청소·이사청소·아파트 청소 같은 말이 없었고, 설명은 예전
   "1분 만에 예약" 문구였어요.
4. **새 사이트는 시간이 걸려요.** 등록 후에도 며칠에서 몇 주가 걸리고, "청소"처럼 넓은 말은 오래된 큰 업체가 먼저 나와요.
5. **앱스토어·플레이스토어 순위는 웹사이트와 상관없어요.** 다운로드 수, 별점·후기, 앱 이름과 설명(키워드)으로 정해져요.

### 이제 서버가 만드는 것

| 주소 | 내용 |
|---|---|
| `/` | 제목 "우집사 - 입주청소·이사청소·아파트 청소, 홈클리닝 상담 예약", 검색어가 든 소개 글, 모든 서비스 페이지 링크 |
| `/c/서비스` | 서비스마다 한 페이지 (예: `/c/move_in` 입주청소): 가격(부터 / 방문 견적), '입주청소 가격', '아파트 입주청소' 같은 검색어가 든 소개 글, 상담 순서, 서비스별 자주 묻는 질문, 앱 링크, 지역별 링크 |
| `/c/서비스/지역` | 서비스 × 지역 (예: `/c/move_in/gwangju` "광주 입주청소") |
| `/en/`, `/en/c/서비스` | 영어 페이지 (home cleaning, apartment cleaning, move-in / move-out cleaning, Uzipsa) |
| `/sitemap.xml` | 위 페이지 전부와 마지막 변경일. 서비스나 지역을 바꾸면 바로 바뀌어요 |
| `/robots.txt` | `/admin` `/app` `/v1` 은 막고 사이트맵 주소를 알려요 |

- **지역**은 콘솔의 **서비스 가격 › 서비스 지역**에서 와요. 시·도를 고르고 시·군·구를 추가하면(전라남도·광주광역시는
  버튼 한 번으로 전체) 켜 둔 지역마다 페이지가 생겨요 (예: `/c/move_in/jeonnam-naju-si` "나주시 입주청소"). 목록이
  비어 있으면 사업장 주소의 시·도(광주광역시 → 광주)를 써요.
- **가격**은 콘솔의 서비스 가격에서 "45,000원부터" 또는 "방문 견적"으로 나와요. 서비스 설명도 콘솔 그대로예요.
- **IndexNow**: 서비스·가격·지역이 바뀌면 서버가 네이버와 빙에 바뀐 주소를 알려요(한 시간에 한 번까지). 운영 규칙 ›
  사업장 한도의 **검색엔진에 바뀐 페이지 알리기 (IndexNow)** (`seo.indexnow`)로 끌 수 있어요. 구글은 IndexNow 를 쓰지 않아서
  사이트맵으로 읽어 가요.

### 사장님이 할 일 (한 번만)

1. **구글 서치 콘솔** (search.google.com/search-console)
   - 속성 추가 → URL 접두어 `https://uzipsa.co.kr` → 확인 방법 **HTML 태그** → 확인 (태그는 이미 페이지에 있어요).
   - 색인 › Sitemaps → `sitemap.xml` 제출.
   - URL 검사 → `https://uzipsa.co.kr/`, `https://uzipsa.co.kr/c/move_in`, `https://uzipsa.co.kr/c/move_out` 등
     중요한 주소를 하나씩 넣고 **색인 생성 요청**.
2. **네이버 서치어드바이저** (searchadvisor.naver.com)
   - 웹마스터 도구 → 사이트 등록 `https://uzipsa.co.kr` → 소유 확인 **HTML 태그** (이미 있어요).
   - 요청 › 사이트맵 제출 → `https://uzipsa.co.kr/sitemap.xml`.
   - 요청 › RSS 제출 → `https://uzipsa.co.kr/notices.xml` (공지).
   - 요청 › 웹 페이지 수집 → 첫 화면과 서비스 페이지 주소.
   - 검증 › robots.txt 에서 수집 허용인지 확인.
3. **네이버 스마트플레이스** (smartplace.naver.com): 업체 등록 → 사업장 주소, 전화, 업종(청소·가사 서비스), 영업시간,
   홈페이지 `https://uzipsa.co.kr`, 사진. 지도·플레이스 검색("광주 입주청소")에 나오려면 이게 가장 중요해요.
4. **구글 비즈니스 프로필** (business.google.com): 같은 주소·전화·홈페이지로 등록 (서비스 지역 업체로 등록해도 돼요).
5. 같은 상호·주소·전화번호를 모든 곳에 똑같이 써 주세요.

### 얼마나 걸리나요

- 네이버: 사이트맵 제출 후 보통 며칠~2주. "우집사"는 먼저, "광주 입주청소" 같은 지역 검색어는 그다음이에요.
- 구글: 며칠~몇 주. 수집 요청한 주소가 먼저 들어가요.
- "청소", "입주청소"처럼 넓은 말은 몇 달이 걸리고, 후기·플레이스·다른 사이트의 링크가 쌓일수록 올라가요.
- 진행 상황은 서치 콘솔 › 페이지, 서치어드바이저 › 리포트에서 볼 수 있어요.

### 앱스토어 · 플레이스토어

스토어 검색 순위는 웹사이트와 따로예요. 다운로드 수, 별점과 후기, 앱을 계속 쓰는지, 그리고 이름·설명에 든 말로 정해져요.

- **App Store** (App Store Connect › 앱 정보 / 버전): 이름 30자, 부제 30자, **키워드** 100자 (쉼표로, 띄어쓰기 없이).
  붙여넣을 문구는 [store/listing-uzipsa-ko.md](store/listing-uzipsa-ko.md), 낱말을 고른 이유와 효과 보는 법은
  [store/keywords.md](store/keywords.md). 키워드는 새 버전을 낼 때만 바뀌어요.
- **Google Play** (Play Console › 기본 스토어 등록정보): 앱 이름 30자, 간단한 설명 80자, 자세한 설명에 검색어를 자연스럽게.
  키워드 칸이 없어서 설명이 중요해요. 등록정보는 언제든 고칠 수 있어요.
- 예약을 마친 고객에게 별점을 부탁하면 순위에 가장 도움이 돼요.

---

## English

### Why the site did not show up

1. **Not registered or submitted.** Google and Naver read a new site once it is registered in Search Console / Search
   Advisor and a sitemap is submitted. The verification tags are already in the page; the sitemap and indexing requests
   must be made from the owner's accounts.
2. **Almost nothing to read.** The sitemap listed only the home and legal pages, and the service pages (`/c/...`) opened
   only for a Seoul district with a marketplace partner. Uzipsa works in Gwangju/Jeonnam itself, so every one was a 404.
3. **No search words on the home page.** The title had none of 입주청소, 이사청소, 아파트 청소; the description was the old
   "book in a minute" line.
4. **New sites take time.** Days to weeks after registration; broad words like "청소" belong to older, larger sites first.
5. **Store ranking has nothing to do with the website.** App Store / Play rank by downloads, ratings and reviews,
   retention, and the words in the app name and description.

### What the server now serves

`/` (keyword title, intro and links to every service page), `/c/{service}` per active service, `/c/{service}/{region}`
per service x region, `/en/` and `/en/c/{service}` with hreflang ko/en/x-default both ways, `sitemap.xml` with every page
and its last change, and `robots.txt` (`/admin`, `/app`, `/v1` blocked, sitemap named). Regions are the console's 서비스 가격 ›
서비스 지역 list (Prices › Service areas: 시·군·구 picked from a nationwide list), else the province of the business address. Prices come from the console as "from" or "visit quote". IndexNow tells
Naver and Bing about changed pages (at most hourly); switch `seo.indexnow` (운영 규칙 › 사업장 한도 / Rules › Business limits), on by default when the
server has a public https address. Google does not use IndexNow; it reads the sitemap.

### Owner steps (once)

1. Google Search Console: add `https://uzipsa.co.kr` (URL prefix, HTML tag: already present), submit `sitemap.xml`,
   URL inspection → request indexing for `/` and the main `/c/...` pages.
2. Naver Search Advisor: register the site (HTML tag), submit `sitemap.xml` and the RSS `notices.xml`, request
   collection of the main pages, check robots.txt.
3. Naver Smart Place and Google Business Profile with the same name, address, phone and website: this is what puts the
   business in map and "광주 입주청소" style local results.

Expect days to two weeks for Naver and days to weeks for Google; the brand name first, local phrases next, broad words
over months as reviews, place listings and links grow.

App stores: App Store name/subtitle (30 characters each) and the 100-character keyword field (changes only with a new
version); Google Play title, 80-character short description and the full description (no keyword field). Ratings from
customers after a finished booking help ranking most.
