// 영어 문구: 서버 오류(packages/api 의 errors/messages.ts 와 같은 한국어 열쇠).
export const EN_ERRORS: Readonly<Record<string, string>> = {
  // 서버 오류
  '요청을 처리하지 못했어요': "Couldn't process the request",
  '연결하지 못했어요': "Couldn't connect",
  '응답이 늦어요. 잠시 후 다시 해 주세요': 'The server is slow. Please try again shortly',
  '받은 내용을 읽지 못했어요': "Couldn't read the response",
  '입력한 내용을 다시 확인해 주세요': 'Please check what you entered',
  '찾을 수 없어요': 'Not found',
  '다른 요청과 겹쳤어요. 잠시 후 다시 해 주세요':
    'This clashed with another request. Please try again shortly',
  '문제가 생겼어요. 잠시 후 다시 해 주세요': 'Something went wrong. Please try again shortly',
  '권한이 없어요': "You don't have permission",
  '요청이 많아요. 잠시 후 다시 해 주세요': 'Too many requests. Please try again shortly',
  '이 키폰의 센트릭스 비밀번호가 아직 없어요. 관리자에게 알려 주세요':
    'This keyphone has no Centrex password yet. Please tell an admin',
  '다른 자리에서 메모를 고치는 중이에요. 잠시 후 다시 저장해 주세요':
    'Someone else is editing this memo. Please save again shortly',
  '녹음 파일 이름을 쓸 수 없어요': "That recording file name can't be used",
  '아이디를 입력해 주세요': 'Please enter your ID',
  '아이디는 영문과 숫자 4~20자로 써 주세요': 'IDs are 4–20 letters and numbers',
  '비밀번호를 입력해 주세요': 'Please enter your password',
  '비밀번호는 영문과 숫자를 함께 8~64자로 써 주세요':
    'Passwords are 8–64 characters with letters and numbers',
  '이름을 입력해 주세요': 'Please enter a name',
  '이름은 50자까지 쓸 수 있어요': 'Names can be up to 50 characters',
  '이미 쓰는 아이디예요': 'That ID is already taken',
  '이메일 또는 비밀번호가 맞지 않아요': 'Wrong email or password',
  '인증 앱의 6자리 코드를 입력해 주세요': 'Enter the 6-digit code from your authenticator app',
  '코드가 맞지 않아요. 인증 앱의 새 코드를 입력해 주세요':
    'Wrong code. Enter a new code from your authenticator app',
  '콘솔에서 2단계 인증을 먼저 설정한 뒤 로그인해 주세요':
    'Set up two-step verification in the console first, then sign in',
  '데스크는 인증 앱 코드로 로그인해요. 콘솔에서 인증 앱을 추가해 주세요':
    'The desk signs in with an authenticator app code. Add an authenticator app in the console',
  '여러 번 틀려서 잠시 잠겼어요. 잠시 후 다시 해 주세요':
    'Locked for a while after too many tries. Please try again shortly',
  '관리자 승인을 기다리고 있어요': 'Waiting for admin approval',
  '가입이 거절됐어요. 관리자에게 문의해 주세요': 'Sign-up was declined. Please contact an admin',
  '사용이 중지된 계정이에요. 관리자에게 문의해 주세요':
    'This account is disabled. Please contact an admin',
  '사용자를 찾을 수 없어요': 'User not found',
  '현재 비밀번호를 입력해 주세요': 'Please enter your current password',
  '현재 비밀번호가 맞지 않아요': 'Current password is wrong',
  '지금 상태에서는 그렇게 바꿀 수 없어요': "That change isn't possible right now",
  '휴대폰 번호를 입력해 주세요': 'Please enter a mobile number',
  '01로 시작하는 10~11자리 번호를 입력해 주세요': 'Enter a 10–11 digit number starting with 01',
  '이미 다른 사람에게 배정된 번호예요': 'That number is already assigned to someone else',
  '배정된 휴대폰 번호를 찾을 수 없어요': 'Assigned mobile number not found',
  '사용 중인 계정에만 휴대폰 번호를 배정할 수 있어요':
    'Mobile numbers can only go to active accounts',
  '바꿀 상태를 골라 주세요': 'Please choose a status',
  '바꿀 권한을 골라 주세요': 'Please choose a role',
  '사용 여부를 골라 주세요': 'Please choose on or off',
  '배정할 상담사를 골라 주세요': 'Please choose a counselor',
  '내 계정의 상태와 권한은 바꿀 수 없어요. 다른 관리자에게 요청해 주세요':
    "You can't change your own status or role. Ask another admin",
  'CLEANUS에서 오더를 넣은 사람을 찾을 수 없어요': "Couldn't find who placed the order in CLEANUS",
  '승인된 계정에만 연결할 수 있어요': 'Only approved accounts can be linked',
  '브랜드를 찾을 수 없어요': 'Brand not found',
  '브랜드 이름을 입력해 주세요': 'Please enter a brand name',
  '브랜드 이름은 100자까지 쓸 수 있어요': 'Brand names can be up to 100 characters',
  '이미 있는 브랜드 이름이에요': 'That brand name already exists',
  '이 브랜드를 쓰는 050 번호가 있어요. 050을 다른 브랜드로 옮기거나 먼저 꺼 주세요':
    '050 numbers use this brand. Move them to another brand or turn them off first',
  '사용 중지된 브랜드예요': 'This brand is turned off',
  '브랜드를 골라 주세요': 'Please choose a brand',
  '050 번호를 찾을 수 없어요': '050 number not found',
  '050 번호를 입력해 주세요': 'Please enter a 050 number',
  '050으로 시작하는 11~12자리 번호를 입력해 주세요':
    'Enter an 11–12 digit number starting with 050',
  '이미 등록된 050 번호예요': 'That 050 number is already registered',
  '구는 30자까지 쓸 수 있어요': 'Districts can be up to 30 characters',
  '구를 적으려면 지역부터 골라 주세요': 'Choose a region before entering a district',
  '메모는 255자까지 쓸 수 있어요': 'Memos can be up to 255 characters',
  '유입 경로를 찾을 수 없어요': 'Source not found',
  '유입 경로 이름을 입력해 주세요': 'Please enter a source name',
  '유입 경로 이름은 50자까지 쓸 수 있어요': 'Source names can be up to 50 characters',
  '이미 있는 유입 경로 이름이에요': 'That source name already exists',
  '이 유입 경로를 쓰는 050 번호가 있어요. 050을 다른 유입 경로로 옮기거나 먼저 꺼 주세요':
    '050 numbers use this source. Move them to another source or turn them off first',
  '사용 중지된 유입 경로예요': 'This source is turned off',
  '지역을 찾을 수 없어요': 'Region not found',
  '지역 이름을 입력해 주세요': 'Please enter a region name',
  '지역 이름은 30자까지 쓸 수 있어요': 'Region names can be up to 30 characters',
  '이미 있는 지역 이름이에요': 'That region name already exists',
  '이 지역을 쓰는 050 번호가 있어요. 050을 다른 지역으로 옮기거나 먼저 꺼 주세요':
    '050 numbers use this region. Move them to another region or turn them off first',
  '사용 중지된 지역이에요': 'This region is turned off',
  '순서에 모든 지역이 한 번씩 있어야 해요': 'The order must list every region once',
  '지역 순서를 보내 주세요': 'Please send the region order',
  '태그 목록이 빠졌어요': 'The tag list is missing',
  '빠른 태그는 12개까지 둘 수 있어요': 'You can have up to 12 quick tags',
  '태그를 입력해 주세요': 'Please enter a tag',
  '태그는 20자까지 쓸 수 있어요': 'Tags can be up to 20 characters',
  '이미 있는 태그예요': 'That tag already exists',
  '이 유입 경로 · 브랜드 · 지역의 가격 정책이 없어요':
    'No pricing for this source · brand · region',
  '이 유입 경로 · 브랜드 · 지역의 가격 정책이 이미 있어요':
    'Pricing for this source · brand · region already exists',
  '지역을 골라 주세요': 'Please choose a region',
  '평당 단가를 입력해 주세요': 'Please enter the price per py',
  '평당 단가는 1원 이상이어야 해요': 'Price per py must be at least ₩1',
  '평수 구간을 하나 이상 넣어 주세요': 'Add at least one size tier',
  '평수 구간은 20개까지 둘 수 있어요': 'You can have up to 20 size tiers',
  '구간 배율을 입력해 주세요': 'Please enter the tier multiplier',
  '구간 배율은 0.001 ~ 99.999 사이여야 해요': 'Tier multipliers must be 0.001–99.999',
  '구간 상한 평수는 1 이상이어야 해요': 'A tier limit must be at least 1 py',
  '상한 없는 마지막 구간이 꼭 하나 있어야 해요': 'There must be one top tier with no limit',
  '같은 상한 평수의 구간이 둘 있어요': 'Two tiers have the same limit',
  '가져올 곳과 넣을 곳의 브랜드 · 지역이 같아요': 'Source and target brand · region are the same',
  '가져올 브랜드 · 지역에 가격이 없어요': 'The source brand · region has no prices',
  '상태 배율과 주거 형태 배율을 모두 넣어 주세요': 'Enter both status and housing type multipliers',
  '상태 · 주거 형태마다 배율이 하나씩 있어야 해요':
    'Each status and housing type needs one multiplier',
  '배율은 0.001 ~ 99.999 사이여야 해요': 'Multipliers must be 0.001–99.999',
  '상태 · 주거 형태 배율에 빠진 값이 있어요. 관리자에게 알려 주세요':
    'A status or housing type multiplier is missing. Please tell an admin',
  '견적할 브랜드를 골라 주세요': 'Please choose a brand to quote',
  '견적할 지역을 골라 주세요': 'Please choose a region to quote',
  '평수는 1 ~ 10000 사이여야 해요': 'Size must be 1–10000 py',
  '상태를 골라 주세요': 'Please choose a status',
  '주거 형태를 골라 주세요': 'Please choose a housing type',
  '키폰을 찾을 수 없어요': 'Keyphone not found',
  '키폰을 골라 주세요': 'Please choose a keyphone',
  '키폰 070 번호를 입력해 주세요': "Please enter the keyphone's 070 number",
  '070으로 시작하는 10~11자리 번호를 입력해 주세요': 'Enter a 10–11 digit number starting with 070',
  '이미 등록된 키폰 번호예요': 'That keyphone number is already registered',
  '키폰 표시 이름을 입력해 주세요': 'Please enter a keyphone display name',
  '키폰 표시 이름은 50자까지 쓸 수 있어요': 'Keyphone display names can be up to 50 characters',
  '센트릭스 비밀번호를 입력해 주세요': 'Please enter the Centrex password',
  '센트릭스 비밀번호는 64자까지 넣을 수 있어요': 'Centrex passwords can be up to 64 characters',
  '사용 중지된 키폰이에요': 'This keyphone is turned off',
  '내게 배정된 키폰이 아니에요': "This keyphone isn't assigned to you",
  '전화 알림을 받을 주소가 정해져 있지 않아요. 개발 담당자에게 알려 주세요':
    'No address is set for call notifications. Please tell the developer',
  '사용 중인 계정에만 키폰을 배정할 수 있어요': 'Keyphones can only go to active accounts',
  '센트릭스 070 번호나 비밀번호가 맞지 않아요': 'Wrong Centrex 070 number or password',
  '센트릭스에서 처음 받은 비밀번호로는 등록할 수 없어요. 센트릭스 관리 화면에서 바꾼 뒤 다시 넣어 주세요':
    "The initial Centrex password can't be used. Change it in the Centrex admin page, then enter it again",
  '센트릭스 비밀번호 사용 기간이 끝났어요. 센트릭스 관리 화면에서 바꾼 뒤 새 비밀번호를 넣어 주세요':
    'The Centrex password has expired. Change it in the Centrex admin page, then enter the new one',
  '이 번호는 프로그램과 이어 쓸 수 없게 돼 있어요. LG U+에 센트릭스 부가서비스 가입을 확인해 주세요':
    "This number can't be linked to programs. Check the Centrex add-on service with LG U+",
  '센트릭스가 요청을 받아 주지 않았어요. 개발 담당자에게 알려 주세요':
    'Centrex refused the request. Please tell the developer',
  '센트릭스에 연결하지 못했어요. 잠시 후 다시 해 주세요':
    "Couldn't reach Centrex. Please try again shortly",
  '델피콤과 아직 이어져 있지 않아 050 번호를 불러올 수 없어요. 개발 담당자에게 알려 주세요':
    "Not linked to Delpicom yet, so 050 numbers can't be loaded. Please tell the developer",
  '델피콤이 우리 연동 ID(IID)를 찾지 못했어요. 델피콤에 등록 상태를 확인해 주세요':
    "Delpicom couldn't find our link ID (IID). Check the registration with Delpicom",
  '델피콤이 연결을 받아 주지 않았어요. 개발 담당자에게 알려 주세요':
    'Delpicom refused the connection. Please tell the developer',
  '델피콤이 요청을 받아 주지 않았어요. 개발 담당자에게 알려 주세요':
    'Delpicom refused the request. Please tell the developer',
  '델피콤에 연결하지 못했어요. 잠시 후 다시 해 주세요':
    "Couldn't reach Delpicom. Please try again shortly",
  '델피콤의 답을 읽지 못했어요. 050 번호는 바꾸지 않았어요. 개발 담당자에게 알려 주세요':
    "Couldn't read Delpicom's reply. 050 numbers were not changed. Please tell the developer",
  '델피콤에 할당된 050 번호가 없다고 해요. 050 번호는 바꾸지 않았어요':
    'Delpicom says no 050 numbers are assigned. 050 numbers were not changed',
  '가짜 델피콤으로 띄운 서버에서만 쓸 수 있어요':
    'Only available on a server running fake Delpicom',
  '통화를 찾을 수 없어요': 'Call not found',
  '메모 내용이 빠졌어요': 'The memo is empty',
  '메모는 2,000자까지 쓸 수 있어요': 'Memos can be up to 2,000 characters',
  '받은 사람을 골라 주세요': 'Please choose who answered',
  '승인된 적 없는 사람은 받은 사람으로 고를 수 없어요':
    "Someone who was never approved can't be chosen as the answerer",
  '검색어는 50자까지 쓸 수 있어요': 'Searches can be up to 50 characters',
  '시작일이 종료일보다 늦어요': 'The start date is after the end date',
  '통계는 한 번에 93일까지 볼 수 있어요': 'Stats cover up to 93 days at a time',
  '마케팅 통계는 한 번에 13개월까지 볼 수 있어요':
    'Marketing stats cover up to 13 months at a time',
  '가짜 센트릭스로 띄운 서버에서만 쓸 수 있어요': 'Only available on a server running fake Centrex',
  '고객 번호는 숫자와 하이픈만 쓸 수 있어요': 'Customer numbers can only use digits and hyphens',
  '녹음 파일 이름이 없어요': 'The recording file name is missing',
  '녹음 파일 이름이 맞지 않아요': "The recording file name doesn't match",
};
