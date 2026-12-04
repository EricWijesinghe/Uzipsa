# DODA가 할 일 · What DODA still owes

우집사를 다 쓰려면 DODA가 정하거나 보내 주어야 할 것들이에요. 위에서부터 급한 순서예요. 하나 끝나면 개발자에게 알려 주세요.
What DODA still has to decide or send, most urgent first. Tell the developer when one is done.

- 한국어: [아래](#한국어) · English: [below](#english)
- 함께 보기: [우집사-운영-가이드.md](우집사-운영-가이드.md), [what-is-built.md](what-is-built.md), [../SEO.md](../SEO.md), [../GO-LIVE.md](../GO-LIVE.md)

---

## 한국어

### 1. 토스페이먼츠: 웹훅과 보안 키 (급함)

- **왜:** 라이브 키는 이미 켜져 있어요. 웹훅이 없으면 가상계좌 입금, 토스에서 직접 한 취소가 콘솔에 늦게 들어와요. 보안 키가 있어야 토스가 보낸 알림인지 서버가 서명으로 확인해요.
- **할 일:**
  1. 콘솔 **[설정]** 의 **결제 (토스페이먼츠)** 카드에서 **웹훅 주소 (토스페이먼츠 개발자센터에 붙여넣기)** 를 복사해요.
  2. 토스페이먼츠 개발자센터 → **웹훅** → **결제창 MID** 에 등록하고 이벤트 `PAYMENT_STATUS_CHANGED`, `DEPOSIT_CALLBACK` 을 골라요 (매뉴얼 12.5).
  3. 개발자센터의 보안 키(64글자)를 카드의 **보안 키 (웹훅 서명 확인)** 에 붙여넣고 **[저장]** 해요. 카드가 잠겨 있으면 **[잠금 해제 (비밀번호 확인)]** 부터 해요.
  4. 실제 결제 한 건으로 웹훅이 한 번 들어오는지 개발자와 함께 봐요.

### 2. 예약금 방식 정하기

- **왜:** 지금은 상담 뒤 **전액**을 한 번에 결제해요. 토스 심사 되돌리기 때 "예약금 구조"(예: 10% 먼저, 나머지는 청소 뒤)만 DODA 결정을 기다리고 있어요. 돈이 움직이는 방식이라 정해 주셔야 바꿔요.
- **할 일:** 전액 결제(지금 그대로) 또는 예약금 비율(예: 10%) 중 하나를 정해 개발자에게 알려 주세요. 3.11.0 에 고르는 설정이 들어가고, 처음 값은 지금처럼 전액이에요.
- 함께 정할 것: 약관 제4조 문구(예약금·잔금)가 고른 방식과 맞는지, 결제 요청을 보낼 때 문자(알림톡 템플릿)도 보낼지.

### 3. 디자인 결정 6가지 (v1.9)

| # | 화면 | 정할 것 | 지금 |
|---|---|---|---|
| 1 | k01a 비밀번호 재설정 | 재설정 링크를 문자로 켤지, 나중에 메일로 바꿀지 | 문자로 만들어 두고 꺼 둠 (`password_link`) |
| 2 | k08d 자동 환불 | 고객 취소를 바로 환불할지, 관리자 승인 뒤 환불할지 | 관리자 승인 (`auto_refund` 꺼짐) |
| 3 | x04 사업장 정보 | "대표색" 과 "버튼 채움" 을 따로 둘지 | 3.11.0 에서 두 칸으로 나누는 작업 중. 색만 정해 주세요 |
| 4 | x03a 재무 › 세무 | 월별 표 항목이 맞는지 (세무 담당과 확인) | 그림대로 만듦. 부가세는 추정치 |
| 5 | x07a 배너에서 받기 쿠폰 | 고객 앱에 "쿠폰 받기" 버튼을 넣을지 | 3.10.2 에 넣었어요. 확인만 해 주세요 |
| 6 | m06a 내 데이터 내려받기 | 파일 7일 보관이 맞는지 | 그림 문장 그대로 |

### 4. 확인필요 33곳

디자인 묶음의 `확인필요.md` 에 있던 질문이에요. 모두 아래처럼 만들어 두었어요. 괜찮으면 "그대로", 아니면 바꿀 내용을 알려 주세요.

| # | 화면 | 만든 것 |
|---|---|---|
| 1 | c05b 홈 (요청 없음) | 빈 상태 안내 없음 |
| 2 | c07a 원룸 청소 | 그림 문구 그대로 ("10평 이하 원룸만…") |
| 3 | c07h1 이사 청소 질문 | 일반 · 당일 이사 · 짐 일부 + 짐 상태 |
| 4 | c07j 집 전체 청소 설명 | "살고 있는 집의 방, 주방, 화장실, 베란다까지 한 번에 청소해요." |
| 5 | c07j1 집 전체 청소 질문 | 짐 상태만 물어요 |
| 6 | c08a 주소 이름 칩 | 집 · 회사 · 부모님 댁 · 기타 |
| 7 | c08b 주소 수정 안내 | "진행 중인 예약의 주소는 바뀌지 않아요…" |
| 8 | c09 희망 날짜·시간 | "어떤 교육을 받나요?" 링크 뺌 |
| 9 | c09a 날짜 고르기 | 내일부터 |
| 10 | c09b 시간 고르기 | 7시~20시 |
| 11 | c13a 요청 취소 창 | "상담 요청을 취소할까요?" |
| 12 | c13b 방문 요청사항 | 500자, 칩 3개 |
| 13 | c14b 새 상담 | 그림 문장과 빠른 답장 그대로 |
| 14 | c24a 취소된 예약 | "다시 신청하기" 버튼 넣음 |
| 15 | m01 더보기 | 테마 메뉴 뺌 |
| 16 | m04b 환불 상세 | 환불 소요 안내 그림 문장 그대로 |
| 17 | m05a 주소 삭제 창 | "이 주소를 지울까요?", 마지막 주소는 삭제 없음 |
| 18 | m06a 내 데이터 내려받기 | 항목 4줄, 7일 |
| 19 | m06b 회원 탈퇴 | 그림 안내 문장, 체크해야 버튼 켜짐 |
| 20 | m06c 탈퇴 확인 | "정말 탈퇴할까요?" |
| 21 | m08b 약관 목록 | 이용약관 · 개인정보 처리방침 · 마케팅 정보 수신 안내 · 오픈소스 라이선스 |
| 22 | k01a 재설정 링크 | 30분, 한 번, 문자로 (꺼 둠) |
| 23 | k07b 취소 · 환불 창 | 취소 정책 금액을 미리 채움 (고칠 수 있음) |
| 24 | k08f 새 상품 | 판매 꺼진 채로 만들어짐 |
| 25 | k08c 시간대별 수용량 | 지금 서버 규칙대로 셈 |
| 26 | k09 "파트너 모집 중" 배너 | 콘솔 자료예요. 내리려면 **[배너]** 에서 꺼요 |
| 27 | k09a 배너 그림 규칙 | 그림 문장 그대로 |
| 28 | x02a 직원 초대 | 상담원 · 관리자 두 가지 |
| 29 | x03 재무 지표 | 그림대로 12개 |
| 30 | x03a 세무 | 월별 표, 부가세 10% 추정 |
| 31 | x03b 지급 계좌 승인 | 탭은 두고 빈 화면 안내 |
| 32 | x04 대표색 | 위 디자인 결정 3번 |
| 33 | x07a 쿠폰 주는 때 | 4가지 모두 (배너 버튼은 3.10.2) |

### 5. 실제 전후 사진

- **왜:** 웹사이트의 "차이를 직접 밀어서 확인하세요" 칸은 지금 그림 예시예요. 실제 사진이 믿음을 줘요.
- **할 일:** DODA가 한 집의 청소 전·후 사진을 같은 자리, 같은 방향으로 찍어요. 고객 동의를 받고, 얼굴·주소·동호수가 안 보이게 해요. 콘솔 **[배너]** 아래 **웹사이트 전후 사진** 에 올려요 (매뉴얼 22.10).

### 6. 서비스 지역

- **왜:** 지역이 비어 있으면 어디서든 주소를 받고, 검색 페이지는 사업장 주소의 시·도(광주)만 만들어요. 지역을 넣으면 그 밖의 고객에게 "아직 서비스 지역이 아니에요" 가 뜨고(상담 요청은 그대로 남아요), "나주 입주청소" 같은 지역 검색 페이지가 생겨요.
- **할 일:** 실제로 가는 시·군·구를 3.11.0 콘솔의 서비스 지역 화면에 넣어요.

### 7. 옛 시스템 자료와 키

| 보낼 것 | 왜 |
|---|---|
| 상담 프로그램 데이터베이스 덤프 | 통화 기록, 키폰, 050 번호, 단가표를 옮겨요 |
| CLEANUS 덤프와 CLEANUS 키 (암호 키) | 키가 없으면 고객 전화번호를 풀 수 없어 가져오기를 승인할 수 없어요 |
| CLEANUS 파일 저장소 읽기 권한 | 검수 사인과 계약서 파일을 옮겨요 |
| brain(오더 관리) 운영 데이터베이스 구조와 덤프 | 주문을 옮겨요. 구조를 받아야 마지막 작업을 시작해요 |
| 작업자 지갑 잔액을 모두 지급하거나 0으로 정리 | 잔액은 목록으로만 옮기고 자동 지급하지 않아요 |
| 지운 주문·정산·문자 문구 같은 가져오기 결정 | 보고서가 DODA 결정을 기다리며 멈춰요 (매뉴얼 34장) |
| 개인정보 처리방침 개정안 승인과 게시 | 옛 자료를 가져오기 **전에** 게시해야 해요 (`docs/legal/privacy-policy-draft-3.8.*.md`) |
| 옛 서버를 누가, 언제 끌지 | 전환 뒤 30일 읽기 전용, 예전 주소는 12개월 이동 |

순서는 상담 프로그램 → CLEANUS → brain 이에요 ([GO-LIVE.md](../GO-LIVE.md) 4장).

### 8. 검색 등록 (한 번만, 사장님 계정으로)

[SEO.md](../SEO.md) 의 "사장님이 할 일" 그대로예요.
1. **구글 서치 콘솔:** `https://uzipsa.co.kr` 추가(HTML 태그로 확인, 태그는 이미 있어요) → `sitemap.xml` 제출 → 첫 화면과 `/c/move_in` 같은 주요 주소 **색인 생성 요청**.
2. **네이버 서치어드바이저:** 사이트 등록(HTML 태그) → 사이트맵 `https://uzipsa.co.kr/sitemap.xml` 제출 → RSS `notices.xml` 제출 → 주요 주소 수집 요청 → robots.txt 확인.
3. **네이버 스마트플레이스:** 업체 등록 (주소, 전화, 업종 청소, 영업시간, 홈페이지, 사진). "광주 입주청소" 같은 지도 검색에 가장 중요해요.
4. **구글 비즈니스 프로필:** 같은 상호·주소·전화·홈페이지로 등록.
- 모든 곳에 상호, 주소, 전화번호를 똑같이 써요. 네이버는 며칠~2주, 구글은 며칠~몇 주 걸려요.

### 9. 스토어 심사 보내기

- **왜:** 새 우집사 아이콘은 새 스토어 빌드(3.1.0)가 나가야 휴대폰에 보여요. 검색어가 든 설명이 순위를 올려요.
- **할 일:**
  1. App Store Connect 와 Play Console 에 `docs/store/listing-uzipsa-ko.md` 와 `listing-uzipsa-en.md` 의 이름, 부제, 키워드, 설명을 붙여넣어요 (영어도 넣어요).
  2. 콘솔 **[설정]** 의 **스토어 심사용 데모 계정** 에서 번호와 6자리 코드를 정하고 **켜기 (14일)** 를 눌러요. 그 번호와 코드를 심사 메모에 적어요.
  3. 개발자가 올린 3.1.0 빌드를 골라 심사에 보내요. 단계별 목록은 `docs/store/phase8-checklist.md`, 순위 팁은 `docs/store/aso-checklist.md` 에 있어요.

### 10. 첫 고객 후기

- **왜:** 앱 홈의 **최근 후기** 와 스토어 순위는 후기와 별점으로 정해져요. 처음 몇 개가 가장 중요해요.
- **할 일:** 청소를 마친 첫 고객들에게 앱에서 후기를 남기고 스토어 별점을 달아 달라고 부탁해요. **후기를 남기면** 쿠폰을 주면 도움이 돼요 (운영 가이드 3장).

---

## English

1. **Toss webhook and security key (urgent).** Live keys are on. Copy **웹훅 주소** from **[설정] › 결제 (토스페이먼츠)**, register it on the payment-window MID in the Toss developer center with `PAYMENT_STATUS_CHANGED` and `DEPOSIT_CALLBACK` (manual 12.5), paste the 64-character security key into **보안 키 (웹훅 서명 확인)** and save. Why: without it virtual-account deposits and cancels made at Toss arrive late, and the server cannot check the signature. Check one real webhook with the developer.
2. **Deposit choice.** Today the customer pays the **full** amount after the consultation. Decide: full (as now) or a deposit share (e.g. 10%, the rest after the clean). 3.11.0 adds the setting, starting at full. Also decide terms article 4 wording and whether the payment request also goes by AlimTalk.
3. **Six design decisions (v1.9):** k01a reset link by SMS (built, off); k08d automatic refund (off, admin approves); x04 brand colour vs button fill (split being added in 3.11.0: pick the colours); x03a tax table items (check with the tax accountant); x07a banner coupon button (added in 3.10.2: confirm); m06a 7-day data export (confirm).
4. **33 open design questions** from `확인필요.md`: each was built as in the Korean table above (the drawing as given unless noted). Reply "as is" or what to change.
5. **Real before/after photos** of one DODA job, same spot and angle, with the customer's consent and no faces or addresses, uploaded under **[배너] › 웹사이트 전후 사진** (manual 22.10). Today the site shows a drawn example.
6. **Service areas.** Enter the 시·군·구 DODA serves in 3.11.0's service-area screen. Then customers outside see "not a service area yet" (they can still ask), and local search pages appear.
7. **Old system data and keys:** counselor program dump; CLEANUS dump and CLEANUS key (without it phones cannot be read and the import cannot be approved); read access to CLEANUS file storage (signatures, contracts); brain production schema and dump; worker wallets paid out or zeroed; the import decisions the report waits for (manual 34); the privacy policy update approved and published **before** importing; who shuts the old servers and when. Order: counselor → CLEANUS → brain.
8. **Search registration** from the owner's accounts ([SEO.md](../SEO.md)): Google Search Console (add the site, submit `sitemap.xml`, request indexing), Naver Search Advisor (register, sitemap, RSS `notices.xml`, collection requests), Naver Smart Place and Google Business Profile with the same name, address and phone everywhere.
9. **Store review:** paste the texts from `docs/store/listing-uzipsa-ko.md` / `-en.md`, set up **스토어 심사용 데모 계정** in **[설정]** (**켜기 (14일)**) and put its number and code in the review notes, then send the 3.1.0 build for review (`docs/store/phase8-checklist.md`, `aso-checklist.md`). The new app icon reaches phones only with this build.
10. **First customer reviews:** ask the first customers for an in-app review and a store rating; a **후기를 남기면** coupon helps.
