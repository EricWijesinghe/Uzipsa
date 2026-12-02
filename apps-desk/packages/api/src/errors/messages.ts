// 서버 오류 코드마다 화면에 보일 한 줄. 서버도 문구를 주지만 화면의 말투(해요체)와 달라서 여기 것을 쓴다.
// 서버에 코드가 생기면 여기에도 넣는다 — 빠지면 계약 테스트가 알려 준다.
export const ERROR_MESSAGES = {
  // 공통
  INVALID_REQUEST: '입력한 내용을 다시 확인해 주세요',
  NOT_FOUND: '찾을 수 없어요',
  CONFLICT: '다른 요청과 겹쳤어요. 잠시 후 다시 해 주세요',
  INTERNAL_SERVER_ERROR: '문제가 생겼어요. 잠시 후 다시 해 주세요',
  UNAUTHORIZED_ACCESS: '다시 로그인해 주세요',
  FORBIDDEN_ACCESS: '권한이 없어요',
  // 우집사 서버의 공통 코드(소문자 코드를 대문자로 읽는다).
  UNAUTHORIZED: '다시 로그인해 주세요',
  FORBIDDEN: '권한이 없어요',
  RATE_LIMITED: '요청이 많아요. 잠시 후 다시 해 주세요',
  INTERNAL: '문제가 생겼어요. 잠시 후 다시 해 주세요',
  CENTREX_PASSWORD_UNSET: '이 키폰의 센트릭스 비밀번호가 아직 없어요. 관리자에게 알려 주세요',
  MEMO_CHANGED: '다른 자리에서 메모를 고치는 중이에요. 잠시 후 다시 저장해 주세요',
  INVALID_FILE_NAME: '녹음 파일 이름을 쓸 수 없어요',
  INVALID_TOKEN: '다시 로그인해 주세요',
  EXPIRED_TOKEN: '다시 로그인해 주세요',
  UNSUPPORTED_TOKEN: '다시 로그인해 주세요',
  REFRESH_TOKEN_INVALID: '다시 로그인해 주세요',
  REFRESH_TOKEN_REQUIRED: '다시 로그인해 주세요',

  // 가입 · 로그인. 아이디가 없든 비밀번호가 틀렸든 같은 문구다.
  LOGIN_ID_REQUIRED: '아이디를 입력해 주세요',
  LOGIN_ID_INVALID_FORMAT: '아이디는 영문과 숫자 4~20자로 써 주세요',
  PASSWORD_REQUIRED: '비밀번호를 입력해 주세요',
  PASSWORD_INVALID_FORMAT: '비밀번호는 영문과 숫자를 함께 8~64자로 써 주세요',
  NAME_REQUIRED: '이름을 입력해 주세요',
  NAME_TOO_LONG: '이름은 50자까지 쓸 수 있어요',
  DUPLICATE_LOGIN_ID: '이미 쓰는 아이디예요',
  INVALID_CREDENTIALS: '이메일 또는 비밀번호가 맞지 않아요',
  // 우집사 직원 로그인의 2단계 인증.
  MFA_CODE_REQUIRED: '인증 앱의 6자리 코드를 입력해 주세요',
  INVALID_CODE: '코드가 맞지 않아요. 인증 앱의 새 코드를 입력해 주세요',
  MFA_ENROL_REQUIRED: '콘솔에서 2단계 인증을 먼저 설정한 뒤 로그인해 주세요',
  MFA_TOTP_REQUIRED: '데스크는 인증 앱 코드로 로그인해요. 콘솔에서 인증 앱을 추가해 주세요',
  TOO_MANY_LOGIN_FAILURES: '여러 번 틀려서 잠시 잠겼어요. 잠시 후 다시 해 주세요',
  USER_PENDING: '관리자 승인을 기다리고 있어요',
  USER_REJECTED: '가입이 거절됐어요. 관리자에게 문의해 주세요',
  USER_DISABLED: '사용이 중지된 계정이에요. 관리자에게 문의해 주세요',

  // 계정
  USER_NOT_FOUND: '사용자를 찾을 수 없어요',
  CURRENT_PASSWORD_REQUIRED: '현재 비밀번호를 입력해 주세요',
  INVALID_CURRENT_PASSWORD: '현재 비밀번호가 맞지 않아요',
  INVALID_STATUS_TRANSITION: '지금 상태에서는 그렇게 바꿀 수 없어요',
  MOBILE_NUMBER_REQUIRED: '휴대폰 번호를 입력해 주세요',
  MOBILE_NUMBER_INVALID_FORMAT: '01로 시작하는 10~11자리 번호를 입력해 주세요',
  DUPLICATE_MOBILE_NUMBER: '이미 다른 사람에게 배정된 번호예요',
  MOBILE_NUMBER_NOT_FOUND: '배정된 휴대폰 번호를 찾을 수 없어요',
  MOBILE_OWNER_NOT_ACTIVE: '사용 중인 계정에만 휴대폰 번호를 배정할 수 있어요',
  STATUS_REQUIRED: '바꿀 상태를 골라 주세요',
  ROLE_REQUIRED: '바꿀 권한을 골라 주세요',
  ACTIVE_REQUIRED: '사용 여부를 골라 주세요',
  USER_ID_REQUIRED: '배정할 상담사를 골라 주세요',
  CANNOT_CHANGE_OWN_ACCOUNT:
    '내 계정의 상태와 권한은 바꿀 수 없어요. 다른 관리자에게 요청해 주세요',
  CLEANUS_MEMBER_NOT_FOUND: 'CLEANUS에서 오더를 넣은 사람을 찾을 수 없어요',
  CLEANUS_MEMBER_USER_NOT_APPROVED: '승인된 계정에만 연결할 수 있어요',

  // 브랜드
  BRAND_NOT_FOUND: '브랜드를 찾을 수 없어요',
  BRAND_NAME_REQUIRED: '브랜드 이름을 입력해 주세요',
  BRAND_NAME_TOO_LONG: '브랜드 이름은 100자까지 쓸 수 있어요',
  DUPLICATE_BRAND_NAME: '이미 있는 브랜드 이름이에요',
  BRAND_IN_USE: '이 브랜드를 쓰는 050 번호가 있어요. 050을 다른 브랜드로 옮기거나 먼저 꺼 주세요',
  BRAND_INACTIVE: '사용 중지된 브랜드예요',
  BRAND_ID_REQUIRED: '브랜드를 골라 주세요',

  // 050 번호
  VIRTUAL_NUMBER_NOT_FOUND: '050 번호를 찾을 수 없어요',
  VIRTUAL_NUMBER_REQUIRED: '050 번호를 입력해 주세요',
  VIRTUAL_NUMBER_INVALID_FORMAT: '050으로 시작하는 11~12자리 번호를 입력해 주세요',
  DUPLICATE_VIRTUAL_NUMBER: '이미 등록된 050 번호예요',
  DISTRICT_TOO_LONG: '구는 30자까지 쓸 수 있어요',
  DISTRICT_WITHOUT_REGION: '구를 적으려면 지역부터 골라 주세요',
  MEMO_TOO_LONG: '메모는 255자까지 쓸 수 있어요',

  // 유입 경로
  INFLOW_SOURCE_NOT_FOUND: '유입 경로를 찾을 수 없어요',
  INFLOW_SOURCE_NAME_REQUIRED: '유입 경로 이름을 입력해 주세요',
  INFLOW_SOURCE_NAME_TOO_LONG: '유입 경로 이름은 50자까지 쓸 수 있어요',
  DUPLICATE_INFLOW_SOURCE_NAME: '이미 있는 유입 경로 이름이에요',
  INFLOW_SOURCE_IN_USE:
    '이 유입 경로를 쓰는 050 번호가 있어요. 050을 다른 유입 경로로 옮기거나 먼저 꺼 주세요',
  INFLOW_SOURCE_INACTIVE: '사용 중지된 유입 경로예요',

  // 지역
  REGION_NOT_FOUND: '지역을 찾을 수 없어요',
  REGION_NAME_REQUIRED: '지역 이름을 입력해 주세요',
  REGION_NAME_TOO_LONG: '지역 이름은 30자까지 쓸 수 있어요',
  DUPLICATE_REGION_NAME: '이미 있는 지역 이름이에요',
  REGION_IN_USE: '이 지역을 쓰는 050 번호가 있어요. 050을 다른 지역으로 옮기거나 먼저 꺼 주세요',
  REGION_INACTIVE: '사용 중지된 지역이에요',
  REGION_ORDER_INVALID: '순서에 모든 지역이 한 번씩 있어야 해요',
  REGION_IDS_REQUIRED: '지역 순서를 보내 주세요',

  // 빠른 태그
  QUICK_TAGS_REQUIRED: '태그 목록이 빠졌어요',
  QUICK_TAGS_TOO_MANY: '빠른 태그는 12개까지 둘 수 있어요',
  QUICK_TAG_NAME_REQUIRED: '태그를 입력해 주세요',
  QUICK_TAG_NAME_TOO_LONG: '태그는 20자까지 쓸 수 있어요',
  DUPLICATE_QUICK_TAG: '이미 있는 태그예요',

  // 가격 정책 · 견적
  PRICE_POLICY_NOT_FOUND: '이 유입 경로 · 브랜드 · 지역의 가격 정책이 없어요',
  DUPLICATE_PRICE_POLICY: '이 유입 경로 · 브랜드 · 지역의 가격 정책이 이미 있어요',
  PRICE_BRAND_REQUIRED: '브랜드를 골라 주세요',
  PRICE_REGION_REQUIRED: '지역을 골라 주세요',
  PRICE_PER_PYEONG_REQUIRED: '평당 단가를 입력해 주세요',
  PRICE_PER_PYEONG_INVALID: '평당 단가는 1원 이상이어야 해요',
  PRICE_TIERS_REQUIRED: '평수 구간을 하나 이상 넣어 주세요',
  PRICE_TIERS_TOO_MANY: '평수 구간은 20개까지 둘 수 있어요',
  PRICE_TIER_MULTIPLIER_REQUIRED: '구간 배율을 입력해 주세요',
  PRICE_TIER_MULTIPLIER_INVALID: '구간 배율은 0.001 ~ 99.999 사이여야 해요',
  PRICE_TIER_MAX_INVALID: '구간 상한 평수는 1 이상이어야 해요',
  PRICE_TIER_OPEN_END_REQUIRED: '상한 없는 마지막 구간이 꼭 하나 있어야 해요',
  PRICE_TIER_MAX_DUPLICATE: '같은 상한 평수의 구간이 둘 있어요',
  PRICE_POLICY_COPY_SAME_TARGET: '가져올 곳과 넣을 곳의 브랜드 · 지역이 같아요',
  PRICE_POLICY_COPY_SOURCE_EMPTY: '가져올 브랜드 · 지역에 가격이 없어요',
  PRICE_ADJUSTMENTS_REQUIRED: '상태 배율과 주거 형태 배율을 모두 넣어 주세요',
  PRICE_ADJUSTMENT_INCOMPLETE: '상태 · 주거 형태마다 배율이 하나씩 있어야 해요',
  PRICE_ADJUSTMENT_INVALID: '배율은 0.001 ~ 99.999 사이여야 해요',
  PRICE_ADJUSTMENT_MISSING: '상태 · 주거 형태 배율에 빠진 값이 있어요. 관리자에게 알려 주세요',
  QUOTE_BRAND_REQUIRED: '견적할 브랜드를 골라 주세요',
  QUOTE_REGION_REQUIRED: '견적할 지역을 골라 주세요',
  QUOTE_PYEONG_INVALID: '평수는 1 ~ 10000 사이여야 해요',
  QUOTE_CONDITION_REQUIRED: '상태를 골라 주세요',
  QUOTE_HOUSING_TYPE_REQUIRED: '주거 형태를 골라 주세요',

  // 키폰 · 센트릭스
  PHONE_NOT_FOUND: '키폰을 찾을 수 없어요',
  PHONE_ID_REQUIRED: '키폰을 골라 주세요',
  PHONE_NUMBER_REQUIRED: '키폰 070 번호를 입력해 주세요',
  PHONE_NUMBER_INVALID_FORMAT: '070으로 시작하는 10~11자리 번호를 입력해 주세요',
  DUPLICATE_PHONE_NUMBER: '이미 등록된 키폰 번호예요',
  PHONE_LABEL_REQUIRED: '키폰 표시 이름을 입력해 주세요',
  PHONE_LABEL_TOO_LONG: '키폰 표시 이름은 50자까지 쓸 수 있어요',
  CENTREX_PASSWORD_REQUIRED: '센트릭스 비밀번호를 입력해 주세요',
  CENTREX_PASSWORD_TOO_LONG: '센트릭스 비밀번호는 64자까지 넣을 수 있어요',
  PHONE_INACTIVE: '사용 중지된 키폰이에요',
  PHONE_NOT_MINE: '내게 배정된 키폰이 아니에요',
  CALLBACK_HOST_NOT_CONFIGURED:
    '전화 알림을 받을 주소가 정해져 있지 않아요. 개발 담당자에게 알려 주세요',
  ASSIGNEE_NOT_ACTIVE: '사용 중인 계정에만 키폰을 배정할 수 있어요',
  CENTREX_AUTH_FAILED: '센트릭스 070 번호나 비밀번호가 맞지 않아요',
  CENTREX_INITIAL_PASSWORD:
    '센트릭스에서 처음 받은 비밀번호로는 등록할 수 없어요. 센트릭스 관리 화면에서 바꾼 뒤 다시 넣어 주세요',
  CENTREX_PASSWORD_EXPIRED:
    '센트릭스 비밀번호 사용 기간이 끝났어요. 센트릭스 관리 화면에서 바꾼 뒤 새 비밀번호를 넣어 주세요',
  CENTREX_API_NOT_AVAILABLE:
    '이 번호는 프로그램과 이어 쓸 수 없게 돼 있어요. LG U+에 센트릭스 부가서비스 가입을 확인해 주세요',
  CENTREX_REQUEST_REJECTED: '센트릭스가 요청을 받아 주지 않았어요. 개발 담당자에게 알려 주세요',
  CENTREX_UNAVAILABLE: '센트릭스에 연결하지 못했어요. 잠시 후 다시 해 주세요',

  // 델피콤
  DELPHICOM_NOT_CONFIGURED:
    '델피콤과 아직 이어져 있지 않아 050 번호를 불러올 수 없어요. 개발 담당자에게 알려 주세요',
  DELPHICOM_AGENT_NOT_FOUND:
    '델피콤이 우리 연동 ID(IID)를 찾지 못했어요. 델피콤에 등록 상태를 확인해 주세요',
  DELPHICOM_AUTH_FAILED: '델피콤이 연결을 받아 주지 않았어요. 개발 담당자에게 알려 주세요',
  DELPHICOM_REJECTED: '델피콤이 요청을 받아 주지 않았어요. 개발 담당자에게 알려 주세요',
  DELPHICOM_UNAVAILABLE: '델피콤에 연결하지 못했어요. 잠시 후 다시 해 주세요',
  DELPHICOM_RESPONSE_UNREADABLE:
    '델피콤의 답을 읽지 못했어요. 050 번호는 바꾸지 않았어요. 개발 담당자에게 알려 주세요',
  DELPHICOM_NO_NUMBERS: '델피콤에 할당된 050 번호가 없다고 해요. 050 번호는 바꾸지 않았어요',
  DELPHICOM_SIMULATOR_UNAVAILABLE: '가짜 델피콤으로 띄운 서버에서만 쓸 수 있어요',

  // 통화
  CALL_NOT_FOUND: '통화를 찾을 수 없어요',
  CALL_MEMO_REQUIRED: '메모 내용이 빠졌어요',
  CALL_MEMO_TOO_LONG: '메모는 2,000자까지 쓸 수 있어요',
  ANSWERED_BY_REQUIRED: '받은 사람을 골라 주세요',
  ANSWERED_BY_NOT_ALLOWED: '승인된 적 없는 사람은 받은 사람으로 고를 수 없어요',
  CALL_SEARCH_TOO_LONG: '검색어는 50자까지 쓸 수 있어요',
  CALL_PERIOD_INVALID: '시작일이 종료일보다 늦어요',
  STATS_PERIOD_TOO_LONG: '통계는 한 번에 93일까지 볼 수 있어요',
  MARKETING_STATS_PERIOD_TOO_LONG: '마케팅 통계는 한 번에 13개월까지 볼 수 있어요',
  INBOUND_SIMULATOR_UNAVAILABLE: '가짜 센트릭스로 띄운 서버에서만 쓸 수 있어요',
  CALLER_NUMBER_INVALID: '고객 번호는 숫자와 하이픈만 쓸 수 있어요',
  RECORDING_FILE_NAME_REQUIRED: '녹음 파일 이름이 없어요',
  RECORDING_FILE_NAME_INVALID: '녹음 파일 이름이 맞지 않아요',
} as const satisfies Record<string, string>;

export type ErrorCode = keyof typeof ERROR_MESSAGES;

export function isErrorCode(code: string | null): code is ErrorCode {
  return code !== null && Object.hasOwn(ERROR_MESSAGES, code);
}
