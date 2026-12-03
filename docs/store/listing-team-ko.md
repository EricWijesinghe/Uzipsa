# 스토어 등록 정보 · 우집사 팀 (팀장·작업자 앱) · 한국어

**초안이에요. 아직 제출하지 않아요.** 글자 수는 `python -I docs/store/check_listings.py` 로 검사해요. 표의 순서와 글자 제한을 바꾸지 마세요.
제출 준비 전체(개인정보 라벨, 심사용 데모 계정, 스크린샷 계획, 제출 순서)는 [team-app.md](team-app.md) 에 있어요.

- 앱 ID: 기본 `kr.co.uzipsa.team` (GitHub 변수 `TEAM_APP_ID`). 은퇴한 `kr.co.uzipsa.partner` 등록을 이름만 바꿔 다시 쓸지는 사장님이 정해요 (PLAN §10 Q8).
- iOS 는 **비공개(Unlisted) 배포**를 신청해요: 링크를 받은 팀장·작업자만 설치해요. 비공개여도 아래 문구와 심사는 똑같이 필요해요.
- 고객은 이 앱을 쓰지 않아요. 고객 앱(우집사)의 문구는 `listing-ko.md` 예요.

## 팀 앱 · 우집사 팀
| 항목 | 글자 제한 | 내용 |
|---|---|---|
| 앱 이름 | 30 | 우집사 팀 - 청소팀 업무 앱 |
| 부제 (iOS) | 30 | 팀장·작업자 일정과 현장 업무 |
| 짧은 설명 (Google) | 80 | 우집사 청소팀 전용 앱. 오늘 일정, 현장 진행, 사진, 정산, 사무실 채팅과 공지를 한곳에서. |
| 키워드 (iOS) | 100 | 일정,배정,청소,정산,작업일정,현장사진,사진,공지,채팅,청소앱 |
| 프로모션 문구 (iOS) | 170 | 우집사와 함께 일하는 청소팀을 위한 앱이에요. 사무실에서 등록한 팀장과 작업자만 로그인할 수 있어요. |
| 카테고리 | | 비즈니스 |

### 자세한 설명
```
우집사 팀은 우집사와 함께 일하는 청소팀(팀장·작업자) 전용 업무 앱이에요.
사무실에서 등록한 휴대폰 번호로만 로그인할 수 있어요.

■ 팀장
· 오늘·내일 작업 목록과 상세: 방문 시간, 주소, 고객 연락(방문 전날 저녁부터 작업 후 2시간까지만 보여요)
· 현장 진행: 출발, 도착, 시작, 검수 요청, 완료
· 작업 전후 사진, 고객 검수 서명
· 잔금 요청과 추가금, 하루 정산
· 작업자 요청
· 내 통계: 작업 수, 매출, 평점, 정시 도착률
· 사무실과 채팅, 사무실 공지

■ 작업자
· 일 제안 수락·거절, 근무 달력, 쉬는 날
· 출근·퇴근 기록
· 근무 일수와 일당 내역
· 사무실과 채팅, 공지

■ 안심하고 쓰세요
· 고객 연락처와 주소는 배정된 작업에만, 정해진 시간에만 보여요
· 현관 비밀번호는 방문 당일에만 보이고 휴대폰에 저장되지 않아요
· 오프라인에서도 작업 기록이 남고, 연결되면 자동으로 보내져요

문의: 우집사 사무실
```

### 이번 업데이트 (What's New)
```
첫 출시예요. 우집사 청소팀의 일정, 현장 진행, 정산, 채팅과 공지를 한 앱에서 확인하세요.
```

## 심사 메모 (App Review Notes)
```
Uzipsa Team is the internal work app for the cleaning crews (team leaders and workers) of
Uzipsa, a home-cleaning company in Korea. It is not for consumers; only phone numbers that the
office registered can sign in. iOS distribution: Unlisted.

Demo login (team leader): phone <demo phone>, code <fixed 6-digit code>.
The demo account sees only two demo jobs and a demo crew; no real customer data.
Account deletion: <in-app path, filled in before submission>.
No In-App Purchase: the app sells nothing; crews record work and settlements for the company.
No background location is used. The camera is used only when the user takes job photos.
```
