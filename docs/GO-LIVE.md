# 운영 시작 안내 · Go-live guide

우리집사 3.6~3.9 의 새 기능은 모두 **꺼진 채로** 설치돼요. 이 문서는 개발자가 스위치를 어떤 순서로 켜야 안전한지,
각 스위치가 무엇을 바꾸는지, 켜기 전에 무엇이 있어야 하는지, 어떻게 다시 끄는지, 무엇을 조심해야 하는지 적어요.
Every new feature of Uzipsa 3.6–3.9 ships **switched off**. This guide gives the safe order to switch them on, and for
each switch: what it changes, what must be ready first, how to switch it back off, and the risks.

- 한국어: [아래](#한국어) · English: [below](#english)
- 사장님용 단계별 설명은 매뉴얼북 20, 26, 32, 34, 35, 36장에 있어요. The owner's step-by-step chapters are 20, 26, 32, 34, 35 and 36 of the manual book.
- 이 문서에는 서버의 모든 스위치가 `이름` 으로 적혀 있어야 해요 (CI 의 `GoLiveDocTest` 가 확인해요). Every server switch must appear here as `name`; CI (`GoLiveDocTest`) checks it.

---

## 한국어

### 0. 스위치 쓰는 법

1. 개발자 콘솔에서 **[설정]** 을 열고 **개발자 설정** 카드로 내려가요. 개발자에게만 보여요.
2. 스위치를 켜거나 끄면 비밀번호를 한 번 더 물어요. 켜고 끄는 일은 모두 감사 기록에 남아요.
3. 몇몇 스위치는 **시험을 먼저 해야** 켜져요. 시험 없이 켜면 어떤 시험을 하라는 안내가 떠요. 끄기는 언제나 바로 돼요.
4. 스위치를 꺼도 **이미 저장된 자료는 지워지지 않아요.** 그 기능의 화면과 요청만 닫혀요.
5. 켜는 순서는 **개발자 → 관리자 → 상담원 → 팀 → 고객** 이에요. 영향받는 사람이 적은 것부터 켜고, 하나 켤 때마다 하루쯤 지켜봐요.

### 1. 켜기 전에 한 번만 준비할 것

| 준비 | 왜 | 어디서 |
|---|---|---|
| 서버가 3.8 이상이고 자동 업데이트가 켜져 있어요 | 스위치와 시험 화면이 3.6~3.8 에 들어 있어요 | **[서버 업데이트]** (26장) |
| 백업이 매일 성공해요 | 문제가 생기면 되돌릴 자리가 있어야 해요 | **[시스템 상태]** (26, 27장) |
| **비밀 키 사본**을 서버 밖에 보관했어요 | 회사 금고와 계좌 정보가 서버의 데이터 키로 잠겨요. 키를 잃으면 금고도 잃어요 | **[서버 업데이트] > 복구** (6.8, 27장) |
| 개발자 계정에 인증 앱과 패스키가 있어요 | 관리자 최소 로그인 단계를 올리려면 개발자가 먼저 갖춰야 해요 | **[내 계정] > [로그인 방식]** |
| 새 스토어 빌드: 콘솔 앱, 팀 앱, 고객 앱 | 앱 잠금(지문 모듈), 자동 채우기, 팀 앱 탭, 고객 앱의 쿠폰·진행 상황은 새 빌드에만 있어요 | `docs/store/phase8-checklist.md` |
| 개인정보 처리방침 개정안을 DODA 가 승인하고 게시했어요 | 옛 시스템 자료를 가져오기 **전에** 게시해야 해요 | `docs/legal/privacy-policy-draft-3.8.*.md` |
| DODA 의 옛 시스템 덤프와 CLEANUS 키 | 가져오기는 DODA 가 준 덤프로만 해요 | 34장 |

### 2. 켜는 순서 한눈에 보기

| 단계 | 스위치 | 누구에게 보이나요 |
|---|---|---|
| 1. 개발자·관리자 보안 | `staff_mfa`, `account_control`, `breach_check`, `access_review`, `company_vault` | 개발자, 관리자, 상담원 |
| 2. 앱 로그인 (새 앱 빌드 필요) | `native_passkeys`, `autofill_links`, `sign_in_choices` | 직원, 팀 |
| 3. 사무실 업무 | `phone_orders`, `intake_link`, `sms.customer`, `office_money`, `leads`, `call_desk`, `password_link`, `auto_refund` | 상담원, 고객 문자 |
| 4. 팀 | `team_app`, `sms.worker` | 팀장, 팀원 |
| 5. 고객 앱·웹 | `customer_web_expo`, `pay_now_discounts`, `booking_timeline`, `app_intake`, `customer_glass` | 고객 |
| 6. 옛 시스템 가져오기와 전환 | `cutover_tools`, `import.counselor` → `import.cleanus` → `import.brain`, 그다음 `alias_lookup` | 사장님, 고객 |
| 7. 마무리 | `legacy_admin_off` | 모두 (이전 콘솔이 닫혀요) |

### 3. 스위치별 안내

#### 1단계: 개발자·관리자 보안

**`staff_mfa` · 관리자 2단계 인증 필수**
- 바뀌는 것: 개발자와 모든 관리자가 로그인할 때 인증 앱 코드나 패스키가 필요해요. 없는 관리자는 다음 로그인 때 인증 앱을 연결해요. 상담원은 강제되지 않아요.
- 준비: 개발자 계정에 2단계 인증을 먼저 설정해요. 관리자에게 인증 앱(휴대폰)을 준비하라고 알려요.
- 끄기: 스위치를 끄면 다음 로그인부터 비밀번호만으로 들어와요.
- 위험: 인증 앱을 잃은 관리자는 개발자가 2단계 인증을 초기화해야 들어와요.

**`account_control` · 계정 관리**
- 바뀌는 것: 관리자가 **[직원]** 의 **[계정 관리]** 에서 아래 직원에게 임시 비밀번호를 주고, 모든 기기에서 로그아웃시키고, 잠금을 풀고, 상담원의 2단계 인증을 초기화해요 (20.5).
- 준비: 개발자 시험 — 시험용 상담원에게 임시 비밀번호를 발급하고, 그 계정으로 로그인해 새 비밀번호까지 정해요. 직원 휴대폰 번호가 있어야 알림 문자가 가요.
- 끄기: 스위치를 끄면 개발자 말고는 그 화면이 닫혀요. 이미 발급한 임시 비밀번호는 24시간 안에만 쓸 수 있어요.
- 위험: 관리자가 아래 직원의 계정을 넘겨받을 수 있어요. 본인에게 문자가 가고 감사 기록이 남아요.

**`breach_check` · 유출된 비밀번호 확인**
- 바뀌는 것: 직원이 비밀번호를 정할 때와 로그인할 때 알려진 유출 목록과 대조해요. 최근 5개 비밀번호는 다시 못 써요. 유출된 비밀번호로 로그인하면 새 비밀번호를 정해야 끝나요.
- 준비: **개발자 설정** 의 **[유출 확인 시험]** 이 "유출 확인이 잘 돼요" 라고 답해야 해요. 서버가 바깥(api.pwnedpasswords.com)에 닿아야 해요.
- 끄기: 스위치를 끄면 확인과 재사용 금지가 멈춰요.
- 위험: 확인 서버가 2초 안에 답하지 않으면 확인 없이 통과시켜요. 비밀번호 해시의 앞 5글자만 나가요.

**`access_review` · 접근 점검 · 오래 안 쓴 계정 끄기**
- 바뀌는 것: 관리자가 **[직원] > [접근 점검]** 에서 아래 계정의 로그인 상태를 보고 CSV 로 받아요. **[운영 규칙] > 서버·알림 기준** 의 일수가 0보다 크면 오래 안 쓴 직원 계정을 하루 한 번 꺼요.
- 준비: **[접근 점검]** 의 **[미리 보기]** 를 24시간 안에 한 번 해요. 일수는 처음에 0(끄지 않음)으로 두고, 미리 보기로 누가 꺼질지 본 뒤 30 이상으로 정해요.
- 끄기: 스위치를 끄면 매일 끄기가 멈춰요. 이미 꺼진 계정은 관리자가 **[직원]** 에서 다시 켜요.
- 위험: 일수를 짧게 잡으면 휴가 간 직원이 꺼져요. 개발자 계정은 절대 꺼지지 않고, 관리자는 개발자가 허락했을 때만 꺼져요.

**`company_vault` · 회사 금고**
- 바뀌는 것: 콘솔에 **[회사 금고]** 가 열려요. 공용 계정, OTP 코드, 메모, 문서를 넣고 아래 등급에게만 공유해요. 팀은 팀 앱 **[더보기] > [공용 계정]** 에서 공유받은 로그인을 봐요 (32.11, 36장).
- 준비: **비밀 키 사본** 보관. 개발자 시험 — 금고에 테스트 항목을 만들고, 한 번 보고, **[금고 키 교체]** 까지 해요.
- 끄기: 스위치를 끄면 개발자 말고는 금고가 닫혀요. 내용은 그대로 남아요.
- 위험: 데이터 키를 잃으면 금고 내용을 되살릴 수 없어요. 직원이 그만두면 그 사람이 본 비밀번호를 바꿔요.

#### 2단계: 앱 로그인 (새 앱 빌드가 스토어에 나온 뒤)

**`native_passkeys` · 앱 패스키 (상담·관리 앱)**
- 바뀌는 것: 상담 앱과 관리 앱이 이 주소의 패스키로 로그인해요.
- 준비: **개발자 설정** 의 **콘솔 앱 서명 키** 에 두 앱의 Play 앱 서명 키 지문, 앱 링크 설정에 Apple 팀 ID.
- 끄기: 스위치를 끄면 패스키는 다시 웹에서만 돼요. 비밀번호 로그인은 그대로예요.
- 위험: 지문이 틀리면 앱의 패스키 로그인이 실패해요 (비밀번호로는 들어와요).

**`autofill_links` · 비밀번호 자동 채우기 (직원·관리·팀 앱)**
- 바뀌는 것: 상담 앱, 관리 앱, 팀 앱이 이 주소에 저장한 비밀번호와 문자 코드를 자동으로 채워요 (20.5).
- 준비: `native_passkeys` 와 같은 서명 키 지문과 Apple 팀 ID.
- 끄기: 스위치를 끄면 앱 안 자동 채우기만 멈춰요. 브라우저의 자동 채우기는 그대로예요.
- 위험: 거의 없어요. 휴대폰에 저장된 비밀번호는 각자 휴대폰에 남아요.

**`sign_in_choices` · 로그인 방식·앱 잠금**
- 바뀌는 것: **[운영 규칙] > [로그인]** 에서 역할마다 최소 로그인 단계를 정하고, 콘솔 앱과 팀 앱을 PIN·지문으로 잠가요 (32.3).
- 준비: 콘솔 앱과 팀 앱의 새 스토어 빌드(지문 모듈). 개발자 휴대폰의 콘솔 앱에서 앱 잠금을 먼저 설정하고, 관리자 최소 단계를 갖춰요.
- 끄기: 스위치를 끄면 최소 단계는 모두 비밀번호로 돌아가요. 휴대폰의 잠금은 그 휴대폰에 남아요.
- 위험: 최소 단계를 올리면 그 단계가 없는 직원은 다음 로그인 때 설정해야 들어와요. 바쁜 시간을 피해서 올려요.

#### 3단계: 사무실 업무

**`phone_orders` · 전화 주문**
- 바뀌는 것: 직원이 전화로 받은 주문을 등록하고, 예약마다 사무실 메모·태그·브랜드·유입 경로를 적어요.
- 준비: 브랜드와 유입 경로 목록을 정해요. 상담원 계정을 초대해요.
- 끄기: 스위치를 끄면 그 화면이 닫혀요. 이미 만든 전화 예약은 남아요.
- 위험: 옛 시스템과 같은 주문을 두 번 넣지 않도록, 전환 전까지는 옛 시스템의 주문을 여기 넣지 않아요.

**`intake_link` · 기재사항 링크**
- 바뀌는 것: 직원이 고객에게 기재사항 링크를 보내요. 고객은 웹 양식과 계약 동의를 작성해요.
- 준비: 계약서 문구와 개인정보 안내를 DODA 가 확인해요.
- 끄기: 스위치를 끄면 이미 보낸 링크도 열리지 않아요.
- 위험: 끄는 동안 고객이 링크를 열면 아무것도 안 보여요. 고객이 작성 중인 시간을 피해요.

**`sms.customer` · 고객 문자 발송**
- 바뀌는 것: 직원이 예약 화면에서 문안대로 고객에게 문자를 보내요.
- 준비: 솔라피와 발신번호 설정 (14장). 문안 확인.
- 끄기: 스위치를 끄면 보내기가 거절돼요.
- 위험: 문자 요금이 나가요. 가져온 예약과 아직 옛 시스템이 관리하는 예약에는 보내지 않아요 (한 고객이 두 곳에서 문자를 받지 않게).

**`office_money` · 예약금 · 입금**
- 바뀌는 것: 전화 주문에 예약금 토스 결제 링크를 문자로 보내고, 관리자가 입금을 직접 확인하고, 두 사람이 확인해 계좌로 환불해요.
- 준비: 토스페이먼츠 설정 (12장), `phone_orders` 켜짐, 관리자 두 명.
- 끄기: 스위치를 끄면 그 화면이 닫혀요. 이미 받은 돈과 기록은 남아요. 이미 보낸 예약금 링크도 열리지 않고 결제를 시작할 수 없어요. 다만 끄기 직전에 토스 결제창을 연 고객의 결제는 그대로 끝나니, 끄기 전에 열린 링크가 없는지 봐요.
- 위험: 돈이 움직이는 기능이에요. 처음 몇 건은 토스 화면과 콘솔 금액을 맞춰 봐요.

**`leads` · 상담 신청과 견적 단가**
- 바뀌는 것: 홈페이지 상담 신청 폼, 콘솔의 상담 신청함, 전화 견적 단가표가 열려요.
- 준비: 단가표를 채워요.
- 끄기: 스위치를 끄면 홈페이지 폼도 닫혀요.
- 위험: 끄는 동안 홈페이지에서 들어온 신청은 받지 못해요.

**`call_desk` · 상담 전화**
- 바뀌는 것: 050 통화 기록과 키폰 울림을 받고, **[상담 전화]**, **[키폰·050]** 화면과 상담 데스크 앱이 열려요.
- 준비: 키폰과 050 번호 등록, 상담 데스크 앱 설치. 상담 프로그램 가져오기 전에 켜 두면 좋아요.
- 끄기: 스위치를 끄면 아무것도 저장하지 않아요.
- 위험: 꺼진 동안의 통화는 기록에 남지 않아요.

**`password_link` · 비밀번호 재설정 링크**
- 바뀌는 것: 로그인 화면의 **[비밀번호를 잊었어요]** 에서 이메일을 넣으면, 그 계정에 등록된 휴대폰으로 30분 동안 한 번 쓰는 재설정 링크가 문자로 가요. 서버에 메일 발송이 없어서 문자로 보내요. 소유자는 지금처럼 서버 코드로 재설정해요.
- 준비: 솔라피와 발신번호 설정 (14장). 직원 계정마다 휴대폰 번호가 있어야 해요. 시험용 상담원으로 링크를 받아 새 비밀번호까지 정해 봐요.
- 끄기: 스위치를 끄면 링크 요청과 이미 보낸 링크가 모두 거절돼요. 인증번호 재설정은 그대로예요.
- 위험: 문자 요금이 나가요. 휴대폰을 가진 사람이 비밀번호를 바꿀 수 있으니 직원 번호를 최신으로 둬요. 한 계정에 1분에 한 번, 하루 5번까지만 보내요.

**`auto_refund` · 정책대로 자동 환불**
- 바뀌는 것: 켜면 고객이 앱에서 취소할 때 취소 정책대로 바로 환불돼요. 꺼져 있으면(처음 상태) 예약은 취소되고 환불은 **[환불 요청]** 에서 관리자가 승인할 때 나가요. 관리자는 **[서비스 가격] > [취소 정책]** 에서도 켜고 꺼요.
- 준비: 취소 정책 수수료를 확인해요. 꺼 둘 때는 환불 요청을 매일 처리할 관리자를 정해요.
- 끄기: 스위치를 끄면 다음 취소부터 환불 요청으로 가요. 이미 나간 환불은 그대로예요.
- 위험: 돈이 움직이는 기능이에요. 켜 두면 직원 확인 없이 환불돼요.

#### 4단계: 팀

**`team_app` · 팀 앱과 배정 보드**
- 바뀌는 것: 팀장과 팀원이 팀 앱에서 배정된 작업과 근무를 보고, 콘솔에 **[배정]** 메뉴가 생겨요 (36장).
- 준비: 팀 앱의 새 스토어 빌드, 팀과 작업자 등록, 팀원 휴대폰 번호.
- 끄기: 스위치를 끄면 팀 앱과 배정 메뉴가 숨겨져요.
- 위험: 끄는 동안 팀은 작업을 볼 수 없어요. 현장 일정이 있는 날 낮에는 끄지 않아요.

**`sms.worker` · 작업자 근무 전날 문자**
- 바뀌는 것: 19시 다음 날 근무 안내를 푸시와 함께 문자로도 보내요.
- 준비: `team_app` 켜짐, 솔라피.
- 끄기: 스위치를 끄면 푸시만 가요 (푸시를 못 받는 휴대폰은 꺼져 있어도 문자를 받아요).
- 위험: 문자 요금이 나가요.

#### 5단계: 고객 앱·웹

**`customer_web_expo` · 새 고객 웹앱 (/app/)**
- 바뀌는 것: `/app/` 에서 지금의 고객 웹앱 대신 새 고객 웹앱을 보여 줘요 (35장).
- 준비: **개발자 설정** 의 **[새 고객 웹앱 확인]** 이 24시간 안에 통과해야 해요.
- 끄기: 스위치를 끄면 다음 요청부터 예전 웹앱이 나와요.
- 위험: 처음 하루는 결제를 직접 한 번 해 보고 지켜봐요.

**`pay_now_discounts` · 바로 결제에서 쿠폰·포인트 사용**
- 바뀌는 것: 고객 앱의 바로 결제 단계에서 쿠폰을 고르고 포인트를 써요. 쿠폰이 금액 전체를 덮으면 결제 수단 없이 예약이 확정돼요 (35장).
- 준비: 이 단계가 들어 있는 고객 앱 빌드, 쿠폰과 포인트 규칙 (22장).
- 끄기: 스위치를 끄면 다시 전체 금액을 결제해요. 이미 쓴 쿠폰과 포인트는 그대로예요.
- 위험: 금액은 언제나 서버가 정해요. 화면 금액과 다르면 "가격이 바뀌었어요" 가 뜨고 결제창이 열리지 않아요.

**`booking_timeline` · 예약 진행 상황**
- 바뀌는 것: 고객 앱의 예약 화면에 팀 배정, 방문 안내, 도착, 시작, 검수, 완료와 완료 사진이 보여요.
- 준비: `team_app` 켜짐 (진행 소식은 팀 앱에서 와요).
- 끄기: 스위치를 끄면 그 부분이 숨겨져요.
- 위험: 금액, 팀 이름, 메시지는 보이지 않아요. 완료 사진이 고객에게 보이니 팀에게 미리 알려요.

**`app_intake` · 앱 안 기재사항**
- 바뀌는 것: 기재사항 링크를 받은 고객이 앱의 예약 화면에서도 같은 양식과 계약 동의를 작성해요.
- 준비: `intake_link` 켜짐.
- 끄기: 스위치를 끄면 링크 페이지만 돼요.
- 위험: 팀이 배정되면 양식은 읽기만 돼요.

**`customer_glass` · 고객 앱 유리 효과**
- 바뀌는 것: 켜면 고객 앱의 버튼과 알림이 유리 모양(반투명, 빛나는 테두리, 부드러운 움직임)으로 보여요. 꺼져 있으면(처음 상태) 디자인 가이드 v1.9 그대로예요.
- 준비: DODA 가 디자인 변경을 승인해요. 개발자 콘솔의 **[유리 미리보기]** 에서 모양을 먼저 봐요.
- 끄기: 스위치를 끄면 다음에 앱을 열 때 원래 모양으로 돌아가요.
- 위험: 없어요. 휴대폰의 투명도 줄이기와 동작 줄이기 설정은 항상 지켜요.

#### 6단계: 옛 시스템 가져오기와 전환

**`cutover_tools` · 시스템 전환 도구**
- 바뀌는 것: 사장님이 관리 콘솔 **[전환 보고서 승인]** 에서 마지막 가져오기 보고서를 승인하고, 전환한 시스템의 예전 주소가 12개월 동안 우리집사로 이동해요.
- 준비: 개발자가 **[시스템 전환]** 의 **예전 주소 이동** 에 예전 주소를 적어요.
- 끄기: 스위치를 끄면 승인 화면이 닫히고 예전 주소 이동이 멈춰요. 전환 체크리스트 자체는 그대로 지켜져요.
- 위험: 예전 주소의 DNS 가 이 서버를 가리켜야 이동해요.

**`import.counselor` · 상담 프로그램 자료 가져오기**
- 바뀌는 것: 승인된 상담 프로그램 가져오기를 확정할 수 있어요. 미리보기와 되돌리기는 꺼져 있어도 돼요.
- 준비: 상담원 초대(이름으로 연결돼요), `call_desk` 켜짐, 사장님이 확인 보고서를 승인.
- 끄기: 스위치를 끄면 확정만 막혀요. 이미 가져온 자료는 남아요.
- 위험: 키폰 센트렉스 비밀번호는 옮겨지지 않아요. 관리자가 다시 넣어야 키폰이 울려요.

**`import.cleanus` · CLEANUS 자료 가져오기**
- 바뀌는 것: 승인된 CLEANUS 가져오기(예약, 팀장, 계약서, 사인 목록)를 확정할 수 있어요.
- 준비: CLEANUS 키(미리보기와 확정 때마다 넣고, 저장하지 않아요), 사장님이 확인 보고서를 승인.
- 끄기: 스위치를 끄면 확정만 막혀요.
- 위험: 키가 없거나 틀리면 미리보기를 승인할 수 없어요. 사인과 계약서 파일은 DODA 가 저장소 읽기 권한을 준 뒤에 옮겨져요.

**`import.brain` · 오더 관리 시스템(brain) 자료 가져오기**
- 바뀌는 것: 승인된 brain 가져오기를 확정할 수 있어요.
- 준비: 사무실이 옛 시스템의 작업자 지갑 잔액을 모두 지급하거나 0으로 정리, 사장님이 확인 보고서를 승인.
- 끄기: 스위치를 끄면 확정만 막혀요.
- 위험: 잔액은 목록으로만 남고 자동으로 지급되지 않아요. 이미 정산된 주문이 지워져 있으면 DODA 가 정할 때까지 보고서가 멈춰요.

**`alias_lookup` · 예전 예약번호 찾기**
- 바뀌는 것: 고객이 예전 예약번호와 자기 휴대폰 번호로 가져온 예약을 찾아요 (35장).
- 준비: CLEANUS 나 brain 예약을 가져온 뒤에 켜요.
- 끄기: 스위치를 끄면 그 화면이 숨겨져요.
- 위험: 1분에 5번까지예요. 자기 계정의 예약만 찾아져요.

#### 7단계: 마무리

**`legacy_admin_off` · 이전 콘솔 끄기**
- 바뀌는 것: 이전 콘솔(`/admin-legacy/`)이 모든 주소에서 닫혀요.
- 준비: 개발자 주소에서 새 콘솔의 모든 화면이 열리는 걸 확인해요. 개발자 주소에서만 켤 수 있어요.
- 끄기: 어느 주소에서든 끄면 이전 콘솔이 돌아와요.
- 위험: 새 콘솔에 없는 일을 이전 콘솔로 하던 사람이 있는지 먼저 물어봐요.

### 4. 가져오기와 전환 순서: 상담 프로그램 → CLEANUS → brain

한 번에 한 시스템씩, 이 순서로 해요. 앞 시스템이 전환되고 일주일쯤 문제가 없을 때 다음으로 넘어가요. 자세한 화면 설명은 34장에 있어요.

1. **미리 가져오기 (여러 번):** DODA 가 덤프를 주면 개발자가 서버의 가져오기 폴더에 올리고 미리보기를 돌려요. 사장님이 보고서와 결정 사항을 읽고 괜찮다고 하면 개발자가 승인하고 `import.<원본>` 을 켠 뒤 확정해요. 이때까지 주문은 옛 시스템에서만 받고 고쳐요.
2. **전환 날짜 알리기:** 고객과 직원에게 알리고 **[시스템 전환]** 에서 **고객과 직원에게 전환 날짜를 알렸어요** 를 체크해요.
3. **옛 시스템 입력 멈추기:** 옛 시스템에서 새 입력이 멈춘 걸 직접 보고 **예전 시스템에서 새 입력을 멈췄어요 (직접 확인)** 을 체크해요.
4. **마지막 가져오기:** 멈춘 뒤에 한 번 더 미리보기 → 승인 → 확정해요.
5. **사장님 승인:** `cutover_tools` 를 켜고, 사장님이 **[전환 보고서 승인]** 에서 그 마지막 가져오기 보고서를 비밀번호로 승인해요.
6. **전환하기:** 개발자가 **[전환하기]** 를 눌러요. 이제 우리집사가 이 시스템의 고객에게 문자를 보내요.
7. **예전 주소 이동:** 예전 주소가 12개월 동안 우리집사 페이지로 이동해요. 옛 시스템은 30일 동안 읽기 전용으로 둬요.

- **되돌리기 규칙:** 가장 최근에 확정한 가져오기(어느 시스템이든)만 되돌릴 수 있어요. 가져온 예약을 사무실이 고쳤거나 메모·입금 링크·환불 요청·현장 사진을 붙였으면 거절돼요. 전환한 시스템은 되돌릴 수 없어요 (전환을 끄면 다시 돼요).
- **전환 비상 정지:** **[운영 규칙] > [시스템 전환]** 에서 그 시스템을 끄면 우리집사가 그 고객에게 문자 보내기를 멈추고 예전 주소 이동도 멈춰요. 다시 켜는 것은 체크리스트로만 돼요.
- brain 은 작업자 지갑을 먼저 정리해야 해서 마지막이에요. CLEANUS 는 팀장과 예약이 함께 오니 `team_app` 이 먼저 켜져 있어야 해요.

---

## English

### 0. How the switches work

1. In the developer console open **[Settings]** and scroll to the **Developer settings** card. Only the developer sees it.
2. Turning a switch on or off asks for the password again. Every change is in the audit log.
3. Some switches turn on only **after their self-test**. Without it the server says which test to do. Turning off always works at once.
4. Turning a switch off **never deletes stored data**. Only that feature's screens and requests close.
5. Turn them on in rank order **developer → admin → consultant → team → customer**: fewest people first, and watch each one for about a day.

### 1. Get ready once

| Ready | Why | Where |
|---|---|---|
| The server runs 3.8 or later with automatic updates on | The switches and self-test screens arrived in 3.6–3.8 | **[Server updates]** (ch. 26) |
| Daily backups succeed | You need a place to go back to | **[System status]** (ch. 26, 27) |
| The **secret key copy** is kept off the server | The vault and bank details are locked with the server's data key; losing it loses the vault | **[Server updates] > Recovery** (6.8, ch. 27) |
| The developer account has an authenticator and a passkey | The admin minimum can rise only to a factor the developer holds | **[My account] > [Sign-in]** |
| New store builds: console app, team app, customer app | App lock (fingerprint module), autofill, team app tabs, and the customer app's coupons and progress exist only in new builds | `docs/store/phase8-checklist.md` |
| DODA approved and published the privacy policy update | It must be live **before** any old system's data comes in | `docs/legal/privacy-policy-draft-3.8.*.md` |
| DODA's dumps of the old systems and the CLEANUS key | Imports run only from DODA's dumps | ch. 34 |

### 2. The order at a glance

| Stage | Switches | Who sees it |
|---|---|---|
| 1. Developer and admin security | `staff_mfa`, `account_control`, `breach_check`, `access_review`, `company_vault` | developer, admins, consultants |
| 2. App sign-in (new app builds) | `native_passkeys`, `autofill_links`, `sign_in_choices` | staff, team |
| 3. Office work | `phone_orders`, `intake_link`, `sms.customer`, `office_money`, `leads`, `call_desk`, `password_link`, `auto_refund` | consultants, customer texts |
| 4. Team | `team_app`, `sms.worker` | team leaders, workers |
| 5. Customer app and web | `customer_web_expo`, `pay_now_discounts`, `booking_timeline`, `app_intake`, `customer_glass` | customers |
| 6. Old system imports and cutover | `cutover_tools`, `import.counselor` → `import.cleanus` → `import.brain`, then `alias_lookup` | owner, customers |
| 7. Finish | `legacy_admin_off` | everyone (the previous console closes) |

### 3. Each switch

#### Stage 1: developer and admin security

**`staff_mfa` · Require two-step sign-in for admins**
- Changes: the developer and every admin need an authenticator code or passkey to sign in; an admin without one sets it up at the next sign-in. Consultants are never forced.
- Ready: two-step sign-in on the developer's own account first; tell admins to have an authenticator app.
- Off: from the next sign-in, a password alone is enough again.
- Risk: an admin who loses the authenticator needs the developer to reset it.

**`account_control` · Account control**
- Changes: under **[Staff] > [Account]** admins issue a temporary password, sign out on every device, unlock, and reset a consultant's two-step sign-in (20.5).
- Ready: the developer's test — issue a temporary password to a test consultant, sign in with it and set its new password. Staff phone numbers on file for the notice texts.
- Off: the screen closes to everyone but the developer. An issued temporary password still works only within its 24 hours.
- Risk: an admin can take over an account below them; the holder gets a text and it is in the audit log.

**`breach_check` · Breached password check**
- Changes: staff passwords are checked against known breach lists when set and at sign-in; the last 5 passwords cannot be reused; a breached password at sign-in must be changed before the sign-in finishes.
- Ready: **[Breach test]** on the Developer settings card answers that the check works; the server reaches api.pwnedpasswords.com.
- Off: the check and the reuse rule stop.
- Risk: no answer within 2 seconds lets the password through unchecked. Only the first 5 characters of a hash leave the server.

**`access_review` · Access review · switch off unused accounts**
- Changes: admins see and download (CSV) the sign-in state of the accounts below them under **[Staff] > [Access review]**; with days above 0 under **[Operating rules]**, unused staff accounts are switched off once a day.
- Ready: one **[Preview]** under Access review within 24 hours. Keep the days at 0 (never) first; set 30 or more only after a preview.
- Off: the daily job stops. Accounts already switched off are switched back on by an admin under **[Staff]**.
- Risk: short days switch off staff on holiday. The developer is never switched off; admins only when the developer allows it.

**`company_vault` · Company vault**
- Changes: **[Company vault]** opens in the console: shared logins, one-time codes, notes and documents, shared only to ranks below. Team members see shared logins in the team app under **[More] > [Shared logins]** (32.11, ch. 36).
- Ready: the secret key copy kept. The developer's test: create a test item, show it once, **[Rotate vault keys]**.
- Off: the vault closes to everyone but the developer; the content stays.
- Risk: losing the data key loses the vault. When someone leaves, change the passwords they could see.

#### Stage 2: app sign-in (after the new builds are in the stores)

**`native_passkeys` · Passkeys in the console apps**
- Changes: the desk and admin apps sign in with this address's passkeys.
- Ready: both apps' Play app-signing key fingerprints under **Console app signing keys**, and the Apple Team ID under app links.
- Off: passkeys are web-only again; password sign-in is unchanged.
- Risk: a wrong fingerprint makes app passkey sign-in fail (the password still works).

**`autofill_links` · Password autofill (staff, admin and team apps)**
- Changes: the desk, admin and team apps fill passwords and text codes saved for this address (20.5).
- Ready: the same fingerprints and Apple Team ID as `native_passkeys`.
- Off: only in-app autofill stops; browser autofill is unchanged.
- Risk: very low. Saved passwords stay on each person's phone.

**`sign_in_choices` · Sign-in choices and app lock**
- Changes: a minimum sign-in per role under **[Operating rules] > [Sign-in]**, and a PIN or fingerprint lock for the console and team phone apps (32.3).
- Ready: new store builds of the console and team apps (fingerprint module); an app lock on the developer's phone; the developer meets the admin minimum.
- Off: every minimum goes back to password. Locks already set stay on their phones.
- Risk: raising a minimum makes everyone below it set it up at their next sign-in. Avoid busy hours.

#### Stage 3: office work

**`phone_orders` · Phone orders**
- Changes: staff book phone orders; every booking takes office notes, tags, brand and source.
- Ready: brand and source lists; consultants invited.
- Off: the screens close; phone bookings already made stay.
- Risk: until a system's cutover, do not enter its orders here too (no double bookings).

**`intake_link` · Customer intake link**
- Changes: staff text customers a booking details link; customers fill in the form and contract consent on the web.
- Ready: DODA checked the contract wording and privacy notice.
- Off: links already sent stop opening too.
- Risk: a customer filling it in while it goes off sees nothing.

**`sms.customer` · Customer texts**
- Changes: staff text a booking's customer from the booking screen with the templates.
- Ready: Solapi and the sender number (ch. 14); templates checked.
- Off: sending is refused.
- Risk: texts cost money. Imported bookings and bookings an old system still runs get no texts, so a customer never hears from two systems.

**`office_money` · Deposits and payments**
- Changes: phone orders get the deposit Toss payment link by text, admins confirm a bank deposit by hand, and two people approve a refund to a bank account.
- Ready: Toss Payments set up (ch. 12), `phone_orders` on, two admins.
- Off: the screens close; money received and records stay. A deposit link already sent no longer opens and cannot start a payment. A customer who opened the Toss payment window just before still completes that payment, so check no link is open before switching off.
- Risk: money moves. Match the first few payments between the Toss dashboard and the console.

**`leads` · Leads and phone-quote prices**
- Changes: the website lead form, the console lead pool and the phone-quote price table open.
- Ready: fill in the price table.
- Off: the website form closes too.
- Risk: leads sent from the website while it is off are not received.

**`call_desk` · Call desk**
- Changes: 050 call records and keyphone rings come in; **[Calls]**, **[Keyphones · 050]** and the counselor desk app open.
- Ready: keyphones and 050 numbers registered, the desk app installed. Best on before the counselor import.
- Off: nothing is stored.
- Risk: calls while it is off are not in the log.

**`password_link` · Password reset link**
- Changes: **[I forgot my password]** on the sign-in page takes an email and texts a reset link (once, 30 minutes) to the phone on that account. The server has no mail sending, so it goes by SMS. The owner still resets with the server code.
- Ready: Solapi and the sender number (ch. 14); a phone number on every staff account. Try it with a test consultant up to the new password.
- Off: link requests and links already sent are refused. The code reset stays.
- Risk: texts cost money. Whoever holds the phone can change the password, so keep staff numbers current. One text a minute and five a day per account at most.

**`auto_refund` · Automatic refund by the policy**
- Changes: on, a customer's cancel in the app refunds by the cancel policy at once. Off (the start), the booking is cancelled and the refund goes out when an admin approves it under **[Refund requests]**. Admins also set it on **[Service prices] > [Cancel policy]**.
- Ready: check the cancel fees. While it is off, name an admin who handles refund requests every day.
- Off: the next cancels wait as refund requests. Refunds already made stay.
- Risk: it moves money. On, refunds go out without a staff check.

#### Stage 4: team

**`team_app` · Team app and assignment board**
- Changes: team leaders and workers see their jobs and work days in the team app; the console gets **[Assignment]** (ch. 36).
- Ready: the new team app store build, crews and workers registered with their phone numbers.
- Off: the team app and the Assignment menu are hidden.
- Risk: while off, teams cannot see their jobs. Never switch it off during a working day.

**`sms.worker` · Worker text the evening before**
- Changes: the 19:00 next-day notice also goes out as a text next to the push.
- Ready: `team_app` on, Solapi.
- Off: push only (a phone with no push token still gets the text).
- Risk: texts cost money.

#### Stage 5: customer app and web

**`customer_web_expo` · New customer web app (/app/)**
- Changes: `/app/` shows the new customer web app instead of today's one (ch. 35).
- Ready: **[Check the new customer web app]** on the Developer settings card passed within 24 hours.
- Off: the old web app comes back with the next request.
- Risk: make one real payment on the first day and watch it.

**`pay_now_discounts` · Coupons and points when paying now**
- Changes: in the customer app's pay-now step, customers pick a coupon and use points; a coupon covering the whole price confirms the booking without a payment method (ch. 35).
- Ready: a customer app build with this step; coupon and points rules (ch. 22).
- Off: the step pays the full price again; coupons and points already used stay used.
- Risk: the server always sets the amount; if it differs from the screen, "The price changed" shows and no payment page opens.

**`booking_timeline` · Booking progress**
- Changes: the app's booking screen shows team assigned, on the way, arrived, started, inspection, done and the completion photos.
- Ready: `team_app` on (the progress comes from the team app).
- Off: that part is hidden.
- Risk: no amounts, team names or messages are shown. Completion photos become visible to customers: tell the teams first.

**`app_intake` · Booking details in the app**
- Changes: a customer sent a booking details link fills in the same form and consent on the app's booking screen.
- Ready: `intake_link` on.
- Off: only the link page works.
- Risk: once a team is assigned the form only reads.

**`customer_glass` · Customer app glass**
- Changes: on, the customer app's buttons and messages use the glass look (translucent, bright rims, soft motion). Off (the start), the app is exactly design guide v1.9.
- Ready: DODA approves the design change. Look at it first on **[Glass preview]** in the developer console.
- Off: the app goes back to its usual look the next time it opens.
- Risk: none. The phone's reduce transparency and reduce motion settings always win.

#### Stage 6: old system imports and cutover

**`cutover_tools` · System cutover tools**
- Changes: the owner signs off the final import report under **[Cutover report sign-off]** in the admin console, and a switched-over system's old addresses go to Uzipsa for 12 months.
- Ready: the developer lists the old addresses under **Old addresses** on **[System cutover]**.
- Off: the sign-off screen closes and the old-address redirects stop. The cutover checklist still holds.
- Risk: an old address moves only while its DNS points to this server.

**`import.counselor` · Counselor data import**
- Changes: an approved counselor import can be committed. Dry runs and reverts work while it is off.
- Ready: consultants invited (calls link by name), `call_desk` on, the owner signed the report.
- Off: only commits stop; imported data stays.
- Risk: keyphone Centrex passwords are never copied; an admin enters them again before the keyphones ring.

**`import.cleanus` · CLEANUS data import**
- Changes: an approved CLEANUS import (bookings, team leaders, contracts, sign list) can be committed.
- Ready: the CLEANUS key (given with each dry run and commit, never stored); the owner signed the report.
- Off: only commits stop.
- Risk: without the right key the dry run cannot be approved. Sign and contract files move once DODA gives read access to the storage.

**`import.brain` · Old order system (brain) import**
- Changes: an approved brain import can be committed.
- Ready: the office paid out or zeroed every worker wallet in the old system; the owner signed the report.
- Off: only commits stop.
- Risk: balances are only listed, never paid. A deleted order that was already settled stops the report until DODA decides.

**`alias_lookup` · Old booking number lookup**
- Changes: customers find an imported booking with the old booking number and their own mobile number (ch. 35).
- Ready: switch on after CLEANUS or brain bookings have come in.
- Off: the screen is hidden.
- Risk: five tries a minute; only the customer's own bookings are found.

#### Stage 7: finish

**`legacy_admin_off` · Close the previous console**
- Changes: the previous console (`/admin-legacy/`) closes on every address.
- Ready: every screen of the new console opened on the developer address; it turns on only from there.
- Off: from any address; the previous console comes back.
- Risk: ask first whether anyone still uses the previous console for something.

### 4. Import and cutover order: counselor → CLEANUS → brain

One system at a time, in this order; move on after the previous one has run a week without trouble. The screens are in chapter 34.

1. **Checkpoint imports (repeatable):** DODA gives a dump, the developer puts it in the server's import folder and runs a dry run. When the owner has read the report and its decisions, the developer approves it, turns on `import.<source>` and commits. Until cutover, orders are taken and changed only in the old system.
2. **Announce:** tell customers and staff, then tick **Customers and staff were told the cutover date** on **[System cutover]**.
3. **Freeze:** see that new entries in the old system stopped, then tick **New entries in the old system have stopped (checked by hand)**.
4. **Final import:** after the freeze, dry run → approve → commit once more.
5. **Owner sign-off:** turn on `cutover_tools`; the owner signs off that final report with the password under **[Cutover report sign-off]**.
6. **Switch over:** the developer presses **[Switch over]**. Uzipsa now texts that system's customers.
7. **Old addresses:** they go to the Uzipsa page for 12 months. Keep the old system read-only for 30 days.

- **Undo rules:** only the newest committed import (of any system) can be undone. It is refused when the office has changed a booking from it or added a note, deposit link, refund request or field photos. A switched-over system cannot be undone (turning its cutover off allows it again).
- **Cutover emergency stop:** under **[Operating rules] > [System cutover]**, switching a system off stops Uzipsa texting its customers and stops its redirects. Switching it back on works only through the checklist.
- brain is last because the worker wallets must be settled first. CLEANUS brings team leaders and bookings, so `team_app` should already be on.
