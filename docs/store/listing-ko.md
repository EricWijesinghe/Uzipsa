# 스토어 등록 정보 (복사해서 붙여넣기) · 한국어

글자 수는 `python -I docs/store/check_listings.py` 로 검사해요. 표의 순서와 글자 제한을 바꾸지 마세요.

아래 문구는 기본 브랜드 이름 **다해**로 적혀 있어요. 다른 이름으로 출시할 때는 '다해'를 스토어에 올릴 브랜드 이름으로 바꿔 붙여넣고 글자 수를 다시 확인하세요. **DODA 는 우집사로 출시해요**: 우집사 고객 앱에 붙여넣을 문구는 [listing-uzipsa-ko.md](listing-uzipsa-ko.md) 에 따로 있어요, 앱 ID 는 `kr.co.uzipsa.customer` 예요 (GitHub `store` 변수 `CUSTOMER_APP_ID`; 비워 두면 기본 `kr.co.dahae.customer`). 파트너 앱은 우집사에서 은퇴했어요 ([EDITION-BRIDGE §8](../EDITION-BRIDGE.md#8-partner-app-retired-in-uzipsa)). 스토어의 `우집사 파트너` 항목은 사장님이 정해요.

## 고객 앱 · 다해
| 항목 | 글자 제한 | 내용 |
|---|---|---|
| 앱 이름 | 30 | 다해 - 믿을 수 있는 홈클리닝 |
| 부제 (iOS) | 30 | 입주·이사청소 가격 비교, 1분 예약 |
| 짧은 설명 (Google) | 80 | 입주청소·이사청소·에어컨청소, 가격부터 확인하고 1분 예약. 검증된 전문가만 방문해요. |
| 키워드 (iOS) | 100 | 입주청소,가사도우미,에어컨청소,청소업체,욕실청소,원룸청소,매트리스,소파청소,청소앱,청소 |
| 프로모션 문구 (iOS) | 170 | 가격과 취소 수수료를 예약 전에 먼저 보여 드려요. 방문 2일 전까지 무료 취소, 모든 파트너는 본인 인증과 심사를 거쳐요. 첫 예약 쿠폰도 준비돼 있어요. |
| 카테고리 | | 라이프스타일 |

### 자세한 설명
```
입주청소·이사청소부터 에어컨청소까지, 가격 먼저 보고 1분 만에 예약.

다해는 본인 인증과 심사를 거친 청소 전문가만 연결해 드리는 홈클리닝 앱이에요.
업체마다 다른 가격, 방문해 봐야 아는 추가 요금 때문에 고민하셨죠? 다해는 예약 전에 가격을 다 보여 드려요.

■ 이런 청소를 맡길 수 있어요
· 원룸 · 주방 · 욕실 · 매트리스 · 에어컨 · 소파 청소 (정찰제 요금)
· 이사청소 · 입주청소 (집 정보를 입력하면 전문가 견적을 받아 비교)

■ 다해가 다른 점
· 투명한 가격: 앱에서 바로 확인하는 정찰제, 숨은 추가 요금 걱정 없이
· 취소 수수료 사전 안내: 취소하면 수수료와 환불액이 얼마인지 미리 보여 드려요
· 방문 2일 전까지 무료 취소
· 검증된 전문가: 모든 파트너는 본인 인증과 심사를 거쳐요
· 실시간 진행 상황: 청소팀 배정부터 작업 완료까지 앱에서 확인
· 전후 사진 리포트와 후기: 끝난 작업을 사진으로 꼼꼼히 확인
· 앱 채팅 상담: 궁금한 건 바로 물어보세요
· 청소 포인트, 쿠폰, 친구 초대 혜택

■ 간편 본인 인증
카카오·네이버·구글·애플 로그인

■ 편한 결제
신용·체크카드, 카카오페이, 네이버페이, 토스페이, 페이코, 삼성페이, 애플페이, 계좌이체, 가상계좌, 휴대폰 결제

■ 한국어 · English
영어로도 편하게 예약할 수 있어요.

고객센터: 앱 [더보기] → [고객센터]
```

### 이번 업데이트 (What's New)
```
첫 출시예요. 1분 예약, 안전한 결제, 사진으로 확인하는 작업 리포트를 만나 보세요.
```

## 심사 메모 (App Review Notes)
```
This is a home-cleaning marketplace for Korea. Customers book cleaning visits; staff
assign the cleaning teams. Physical services are paid through Korean payment
gateway (Toss Payments), so In-App Purchase does not apply (Guideline 3.1.3(e)).
Sign in with Apple is offered next to the other social logins.
Demo login: phone <demo number>, code <6-digit code> (set in the console under Setup → Store review demo account).
Account deletion: More → Account → Delete account.
```
