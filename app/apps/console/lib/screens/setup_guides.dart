// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// Step-by-step guides for each setup-wizard card. Written for the person installing the
// service, who may not be technical: every step says where to click and what to copy.
// Korean first (the operators are in Korea); English for everyone else.

import 'package:core/core.dart';

class Tr {
  const Tr(this.ko, this.en);
  final String ko;
  final String en;
  String of(String lang) => lang == 'ko' ? ko : en;
}

/// The payment gateway by brand name, keyed by the server's gateway code.
const gatewayNames = <Object?, Tr>{
  'tosspayments': Tr('토스페이먼츠', 'Toss Payments'),
};

class FieldGuide {
  const FieldGuide(this.label, {this.hint, this.suggestions = const []});
  final Tr label;
  final Tr? hint;

  /// For map fields: the keys the server understands (event kinds).
  final List<String> suggestions;
}

class Guide {
  const Guide({
    required this.title,
    required this.site,
    required this.steps,
    required this.fields,
    this.devHelp = false,
    this.screenshots = const [],
  });
  final String Function(T) title;
  final String site;
  final List<Tr> steps;
  final Map<String, FieldGuide> fields;

  /// Needs a developer or the company's account owner the first time (contracts, store or channel approval).
  final bool devHelp;

  /// Screenshot slots: a caption per picture to add later.
  final List<Tr> screenshots;
}

const messageEventKeys = [
  'booking.status',
  'booking.completed',
  'booking.reschedule_confirmed',
];

final guides = <String, Guide>{
  'tosspayments': Guide(
    title: (t) => t.cIntTossPayments,
    site: 'https://developers.tosspayments.com',
    steps: const [
      Tr(
        '토스페이먼츠와 전자결제 계약을 맺어요. 저장한 카드로 결제하려면 자동결제(빌링) 계약도 따로 필요해요. 카카오페이·네이버페이는 각각 따로 승인을 받아요.',
        'Sign the Toss Payments online-payment contract. Saved cards need a separate auto-billing contract; KakaoPay and NaverPay are approved separately.',
      ),
      Tr(
        'developers.tosspayments.com 에 로그인하고 API 키 메뉴에서 결제창용 상점아이디(MID)를 골라요. "API 개별 연동 키"의 클라이언트 키(ck)와 시크릿 키(sk)를 붙여넣어요. 위젯 연동 키(gck, gsk)가 아니에요.',
        'Log in at developers.tosspayments.com, open the API keys menu and pick the payment-window MID. Paste the client key (ck) and secret key (sk) under "API individual integration keys", not the widget keys (gck, gsk).',
      ),
      Tr(
        '자동결제 계약이 있으면 자동결제 MID를 골라 그 MID의 ck, sk를 자동결제 칸에 넣어요. 없으면 비워 두세요. 그러면 카드는 매번 결제창으로 결제해요.',
        'With an auto-billing contract, pick the billing MID and paste its ck and sk in the billing boxes. Without one, leave them empty: cards then pay in the window each time.',
      ),
      Tr(
        '같은 화면의 보안 키(64글자)를 넣으면 웹훅 서명을 확인해요. 넣지 않아도 결제는 돼요.',
        'Paste the security key (64 characters) from the same page to check webhook signatures. Payments work without it.',
      ),
      Tr(
        '개발자센터 웹훅 메뉴에서 결제창 MID에 아래 "웹훅 주소"를 등록하고 PAYMENT_STATUS_CHANGED, DEPOSIT_CALLBACK 이벤트를 골라요.',
        'In the developer center webhooks menu, register the webhook URL below on the payment-window MID with the PAYMENT_STATUS_CHANGED and DEPOSIT_CALLBACK events.',
      ),
      Tr(
        '① 테스트 키(test_) 네 개로 저장하고 [API 키 확인]을 눌러 초록색인지 봐요. 사용을 건드리지 않고 테스트 키로 저장하면 사용은 꺼진 채로 저장되니, 켜기 전에는 고객에게 보이지 않아요. [API 키 확인]은 시크릿 키만 확인해요. 다른 MID의 클라이언트 키는 첫 테스트 결제에서야 드러나요.',
        '① Save the four test keys (test_) and press Check API key: look for green. Test keys saved without touching Active are stored with Active off, so customers see nothing until you turn it on. Check API key tests the secret keys only; a client key from another MID shows up only at the first test payment.',
      ),
      Tr(
        '② 영업을 시작하기 전에(이미 영업 중이면 사용을 켜기 전에): 설정 > 결제 수단에서 토스페이먼츠와 계약·승인된 수단만 켜 두세요. 사용이 켜지면 켜진 수단이 모두 고객에게 토스페이먼츠로 보여요. 잠금을 풀고 사용을 켠 채 저장한 뒤, 결제수단마다 테스트 결제와 환불을 해 보고 테스트 결제는 모두 환불하세요.',
        '② Before opening for business (if you are open already, before turning Active on): under Setup > Payment methods, leave on only the methods Toss Payments contracted and approved. With Active on, every switched-on method is offered through Toss Payments. Unlock, save with Active on, make a test payment and refund per method, and refund every test payment.',
      ),
      Tr(
        '③ 잠금을 풀고 네 키를 모두 라이브 키(live_)로 바꿔 사용이 켜진 채 저장한 뒤 [API 키 확인]을 다시 눌러요. 테스트 키로 받는 동안 결제 연결 제목 아래 토스페이먼츠 옆에 "테스트 키"가 보여요. 그동안 받은 예약에는 실제 돈이 들어오지 않아요.',
        '③ Unlock, replace all four keys with live keys (live_), save with Active on, and press Check API key again. While Toss Payments takes payments on test keys, the payments heading shows "test keys" next to it: bookings made then bring in no real money.',
      ),
      Tr(
        '④ 현금영수증은 계좌이체·가상계좌 결제창에서 고객이 직접 신청하고, 토스페이먼츠가 발급과 취소를 처리해요. 토스페이먼츠 상점관리자에서 현금영수증 자동 발급 설정을 확인하세요.',
        '④ Cash receipts are requested by the customer in the Toss Payments window for bank transfers and virtual accounts; Toss Payments issues and cancels them. Check the cash receipt settings in the Toss Payments merchant admin.',
      ),
    ],
    devHelp: true,
    fields: const {
      'client_key': FieldGuide(
        Tr('클라이언트 키 (결제창 MID)', 'Client key (payment-window MID)'),
        hint: Tr(
          'test_ck_ 또는 live_ck_로 시작해요. 결제창을 여는 공개 키예요',
          'Starts with test_ck_ or live_ck_. The public key that opens the payment window',
        ),
      ),
      'secret_key': FieldGuide(
        Tr('시크릿 키 (결제창 MID)', 'Secret key (payment-window MID)'),
        hint: Tr(
          'test_sk_ 또는 live_sk_로 시작해요. 서버에만 저장되고 다시 보여주지 않아요',
          'Starts with test_sk_ or live_sk_. Kept on the server only and never shown again',
        ),
      ),
      'billing_client_key': FieldGuide(
        Tr('자동결제 클라이언트 키', 'Billing client key'),
        hint: Tr(
          '자동결제 MID의 test_ck_ / live_ck_ 키예요. 자동결제 시크릿 키와 함께 넣거나 둘 다 비워요',
          'The billing MID\'s test_ck_ / live_ck_ key. Fill it together with the billing secret key, or leave both empty',
        ),
      ),
      'billing_secret_key': FieldGuide(
        Tr('자동결제 시크릿 키', 'Billing secret key'),
        hint: Tr(
          '자동결제 MID의 test_sk_ / live_sk_ 키예요',
          'The billing MID\'s test_sk_ / live_sk_ key',
        ),
      ),
      'security_key': FieldGuide(
        Tr('보안 키', 'Security key'),
        hint: Tr(
          '0~9, a~f 64글자예요. 웹훅 서명 확인에 써요',
          '64 characters, 0-9 and a-f. Used to check webhook signatures',
        ),
      ),
      'active': FieldGuide(
        Tr('사용: 토스페이먼츠로 결제 받기', 'Active: take payments with Toss Payments'),
        hint: Tr(
          '켜면 켜진 결제수단을 모두 토스페이먼츠로 받아요. 새로 저장하는 카드도 토스페이먼츠에 저장해요(자동결제 키가 있을 때). 건드리지 않고 처음 저장하면 라이브 키는 켜지고 테스트 키는 꺼진 채 저장돼요. 끄면 새 결제와 새 카드 저장이 멈춰요(고객에게 결제수단이 보이지 않아요). 진행 중인 결제, 환불, 저장된 카드와 정기결제는 계속 토스페이먼츠에서 처리하니 이 카드를 지우지 마세요.',
          'On: every switched-on payment method is paid through Toss Payments, and new cards are saved with Toss Payments (when it has the billing keys). Saved for the first time without touching it, live keys are stored on and test keys off. Off stops new payments and card saves (customers see no payment method). Payments in progress, refunds, saved cards and subscriptions keep running on Toss Payments, so keep this card.',
        ),
      ),
    },
  ),
  'backup': Guide(
    title: (t) => t.cIntBackup,
    site: 'https://dash.cloudflare.com',
    steps: const [
      Tr(
        'Cloudflare R2 또는 네이버 클라우드 Object Storage 에 가입하고, 비공개 버킷을 하나 만들어요 (예: malkkeum-backup).',
        'Sign up for Cloudflare R2 or Naver Cloud Object Storage and create one private bucket (e.g. malkkeum-backup).',
      ),
      Tr(
        'R2: [R2 → API 토큰] 에서 "객체 읽기 및 쓰기" 권한 토큰을 만들어요. 네이버 클라우드: 마이페이지 → 인증키 관리에서 액세스 키를 만들어요. 나온 Access Key 와 Secret Key 를 복사해요 (Secret 은 한 번만 보여요).',
        'R2: create an API token with Object Read & Write under R2 → API Tokens. Naver Cloud: My page → Access key management. Copy the Access Key and Secret Key (the secret is shown once).',
      ),
      Tr(
        '엔드포인트와 리전: R2 는 https://<계정ID>.r2.cloudflarestorage.com 과 리전 auto. 네이버 클라우드는 https://kr.object.ncloudstorage.com 과 리전 kr-standard.',
        'Endpoint and region: R2 uses https://<account-id>.r2.cloudflarestorage.com and region auto. Naver Cloud uses https://kr.object.ncloudstorage.com and region kr-standard.',
      ),
      Tr(
        '보관 기간(일)을 정해요. 기본 30일이 지난 백업 파일은 자동으로 지워져요.',
        'Choose how many days to keep backups (default 30). Older backup files are deleted automatically.',
      ),
      Tr(
        '저장한 뒤 [연결 확인] 을 눌러요. 작은 테스트 파일을 올렸다가 바로 지워요. 비용은 저장 용량에 따라 달라요 (백업 몇 개 분량이면 월 몇 천 원 수준이에요). 정확한 요금은 각 서비스의 요금표를 확인하세요.',
        'Save, then press Check connection (it uploads and deletes a tiny test file). Cost depends on storage used; a few backups usually cost very little. Check each provider’s price page for exact rates.',
      ),
    ],
    fields: const {
      'endpoint': FieldGuide(
        Tr('엔드포인트', 'Endpoint'),
        hint: Tr('https://...', 'https://...'),
      ),
      'region': FieldGuide(
        Tr('리전', 'Region'),
        hint: Tr(
          'R2: auto · 네이버: kr-standard',
          'R2: auto · Naver: kr-standard',
        ),
      ),
      'bucket': FieldGuide(Tr('버킷 이름', 'Bucket name')),
      'access_key': FieldGuide(Tr('Access Key', 'Access Key')),
      'secret_key': FieldGuide(Tr('Secret Key', 'Secret Key')),
      'retention_days': FieldGuide(
        Tr('보관 기간(일)', 'Keep for (days)'),
        hint: Tr('기본 30', 'default 30'),
      ),
    },
  ),
  'solapi': Guide(
    title: (t) => t.cIntSolapi,
    site: 'https://console.solapi.com',
    devHelp: true,
    steps: const [
      Tr(
        'solapi.com 에 가입하고, [발신번호 관리] 에서 고객센터 번호를 등록해요. (통신서비스 이용증명원이 필요해요)',
        'Sign up at solapi.com and register your support number as a sender.',
      ),
      Tr(
        '[개발/연동] → [API Key 관리] → [새 API Key 생성] 을 눌러 API Key 와 API Secret 을 복사해요.',
        'Developers → API Keys → create a key; copy the API Key and API Secret.',
      ),
      Tr(
        '등록한 발신번호를 숫자만 입력해요.',
        'Enter the registered sender number (digits only).',
      ),
      Tr(
        '(선택) 카카오 알림톡: [카카오 채널 연동] 으로 채널을 연결하고 채널 ID(pfId)를 넣어요. 템플릿이 승인되면 템플릿 ID 를 알림 종류별로 넣어요.',
        '(Optional) KakaoTalk AlimTalk: link your Kakao channel, paste its pfId, and add approved template IDs per notification.',
      ),
      Tr(
        '저장한 뒤 [연결 확인] 을 눌러요. 문자는 보내지 않고 잔액만 확인해요.',
        'Save and press Check connection (it only reads your balance, no message is sent).',
      ),
    ],
    fields: const {
      'api_key': FieldGuide(Tr('API Key', 'API Key')),
      'api_secret': FieldGuide(Tr('API Secret', 'API Secret')),
      'sender': FieldGuide(
        Tr('발신번호', 'Sender number'),
        hint: Tr('예: 0212345678', 'e.g. 0212345678'),
      ),
      'pf_id': FieldGuide(Tr('카카오 채널 ID (pfId)', 'Kakao channel ID (pfId)')),
      'templates': FieldGuide(
        Tr('알림톡 템플릿 ID', 'AlimTalk template IDs'),
        hint: Tr(
          '솔라피 콘솔 [카카오 알림톡] → [템플릿 관리] 에서 승인된 템플릿 ID 를 복사하세요',
          'Copy the approved template ID from Kakao AlimTalk → Templates in the Solapi console',
        ),
        suggestions: messageEventKeys,
      ),
    },
  ),
  'push': Guide(
    title: (t) => t.cIntPush,
    site: 'https://console.firebase.google.com',
    steps: const [
      Tr(
        'console.firebase.google.com 에서 프로젝트를 만들어요. (앱 빌드 담당자와 같은 프로젝트를 써야 해요)',
        'Create a project at console.firebase.google.com (the same project the app builds use).',
      ),
      Tr(
        '톱니바퀴 → [프로젝트 설정] → [서비스 계정] → [새 비공개 키 생성] 을 누르면 .json 파일이 내려받아져요.',
        'Gear → Project settings → Service accounts → Generate new private key. A .json file downloads.',
      ),
      Tr(
        '그 파일을 메모장으로 열어 내용 전체를 복사해 아래에 붙여넣어요.',
        'Open the file in a text editor, copy everything and paste it below.',
      ),
      Tr('저장한 뒤 [연결 확인] 을 눌러요.', 'Save and press Check connection.'),
    ],
    fields: const {
      'service_account': FieldGuide(
        Tr('서비스 계정 키 (.json 내용)', 'Service account key (.json contents)'),
      ),
    },
  ),
  'kakao': Guide(
    title: (t) => t.cIntKakao,
    site: 'https://developers.kakao.com/console/app',
    devHelp: true,
    steps: const [
      Tr(
        'developers.kakao.com 에서 [내 애플리케이션] → [애플리케이션 추가하기] 를 눌러요.',
        'At developers.kakao.com open My Applications → Add application.',
      ),
      Tr(
        '[앱 설정] → [앱 키] 화면 맨 위의 "앱 ID"(숫자)를 복사해 붙여넣어요.',
        'App settings → App keys: copy the numeric App ID at the top.',
      ),
      Tr(
        '[카카오 로그인] 을 활성화하고 동의항목에서 이메일을 선택해요. 네이티브 앱 키는 앱 빌드 담당자에게 전달해요.',
        'Enable Kakao Login and the email consent item. Send the Native app key to whoever builds the apps.',
      ),
    ],
    fields: const {
      'app_id': FieldGuide(Tr('앱 ID (숫자)', 'App ID (number)')),
      'admin_key': FieldGuide(
        Tr(
          'Admin 키 (선택: 탈퇴 시 카카오 연결 끊기)',
          'Admin key (optional: unlinks Kakao on account deletion)',
        ),
      ),
    },
  ),
  'naver': Guide(
    title: (t) => t.cIntNaver,
    site: 'https://developers.naver.com/apps',
    steps: const [
      Tr(
        'developers.naver.com → [Application] → [애플리케이션 등록] 에서 "네이버 로그인" 을 선택해요.',
        'developers.naver.com → Application → Register, choose Naver Login.',
      ),
      Tr(
        '등록 후 나오는 Client ID 와 Client Secret 을 붙여넣어요. 앱 빌드 담당자에게는 Client ID 만 전달해요.',
        'Paste the Client ID and Client Secret. Send only the Client ID to whoever builds the apps.',
      ),
    ],
    fields: const {
      'client_id': FieldGuide(Tr('Client ID', 'Client ID')),
      'client_secret': FieldGuide(
        Tr('Client Secret (서버에만 보관)', 'Client Secret (server only)'),
      ),
    },
  ),
  'google': Guide(
    title: (t) => t.cIntGoogle,
    site: 'https://console.cloud.google.com/apis/credentials',
    steps: const [
      Tr(
        'console.cloud.google.com → [API 및 서비스] → [사용자 인증 정보] 로 가요. (Firebase 와 같은 프로젝트)',
        'console.cloud.google.com → APIs & Services → Credentials (same project as Firebase).',
      ),
      Tr(
        'OAuth 클라이언트 ID 를 Android, iOS, 웹용으로 각각 만들어요.',
        'Create OAuth client IDs for Android, iOS and Web.',
      ),
      Tr(
        '만든 클라이언트 ID 들을 쉼표(,)로 구분해 붙여넣어요.',
        'Paste all client IDs separated by commas.',
      ),
    ],
    fields: const {
      'client_ids': FieldGuide(
        Tr('클라이언트 ID 목록', 'Client IDs'),
        hint: Tr(
          '….apps.googleusercontent.com, …',
          '….apps.googleusercontent.com, …',
        ),
      ),
    },
  ),
  'apple': Guide(
    title: (t) => t.cIntApple,
    site: 'https://developer.apple.com/account/resources/identifiers/list',
    devHelp: true,
    steps: const [
      Tr(
        'developer.apple.com → [Identifiers] 에서 고객 앱과 파트너 앱의 App ID 에 "Sign in with Apple" 을 켜요.',
        'developer.apple.com → Identifiers: enable Sign in with Apple for the customer and partner App IDs.',
      ),
      Tr(
        '두 앱의 번들 ID 를 쉼표로 구분해 붙여넣어요. 예: kr.co.dahae.customer, kr.co.dahae.partner',
        'Paste both bundle IDs separated by commas, e.g. kr.co.dahae.customer, kr.co.dahae.partner',
      ),
    ],
    fields: const {
      'client_ids': FieldGuide(Tr('번들 ID 목록', 'Bundle IDs')),
      'team_id': FieldGuide(Tr('Team ID (10자리)', 'Team ID (10 characters)')),
      'key_id': FieldGuide(
        Tr(
          'Sign in with Apple 키 ID (Keys 화면)',
          'Sign in with Apple Key ID (Keys page)',
        ),
      ),
      'private_key': FieldGuide(
        Tr(
          '키 파일 (.p8 내용, 탈퇴 시 Apple 연결 해제에 필요)',
          'Key file (.p8 contents, needed to revoke Apple sign-in on deletion)',
        ),
      ),
    },
  ),
  'juso': Guide(
    title: (t) => t.cIntJuso,
    site: 'https://business.juso.go.kr',
    steps: const [
      Tr(
        'business.juso.go.kr 에 가입한 뒤 [도로명주소 검색 API] 를 신청해요. 승인까지 하루 정도 걸릴 수 있어요.',
        'Sign up at business.juso.go.kr and apply for the road address search API. Approval can take about a day.',
      ),
      Tr(
        '승인되면 발급된 승인키(confmKey)를 복사해 아래 칸에 붙여넣어요.',
        'Once approved, copy the confirm key (confmKey) and paste it in the box below.',
      ),
      Tr(
        '저장한 뒤 [연결 확인] 을 눌러 초록색이 나오면 끝! 키가 없으면 고객 앱은 주소를 직접 입력해요.',
        'Save, then press Check connection. Green means done! Without a key the customer app takes typed addresses.',
      ),
    ],
    fields: const {
      'confm_key': FieldGuide(
        Tr('승인키', 'Confirm key'),
        hint: Tr('confmKey 값', 'The confmKey value'),
      ),
    },
  ),
  'payout': Guide(
    title: (t) => t.cIntPayout,
    site: 'https://www.tosspayments.com',
    devHelp: true,
    steps: const [
      Tr(
        '기본은 [직접 이체] 예요. 정산 화면에 계좌와 금액이 나오면 은행 앱으로 보내고 [이체 완료] 를 눌러요.',
        'The default is manual transfer: the settlements screen shows the account and amount, you send it from your bank app and press Transferred.',
      ),
      Tr(
        '토스 지급대행 자동 송금은 준비 중이에요. 지금은 mode 를 manual 로 두세요.',
        'Automatic Toss payouts are still being built. Keep mode set to manual for now.',
      ),
    ],
    fields: const {
      'mode': FieldGuide(
        Tr('방식', 'Mode'),
        hint: Tr('manual 또는 toss', 'manual or toss'),
        suggestions: ['manual', 'toss'],
      ),
      'secret_key': FieldGuide(
        Tr('토스 시크릿 키', 'Toss secret key'),
        hint: Tr('toss 일 때만', 'Only for toss'),
      ),
    },
  ),
};

/// Plain-language message for a setup error or test result code from the server.
String setupMessage(T t, String code) => switch (code) {
  // A Toss check records its key mode; the card's mode badge already says test or live.
  'connected' || 'sandbox_connected' || 'live_connected' => t.cSetupConnected,
  'saved_check_in_app' => t.cSetupCheckInApp,
  'invalid_key' => t.cSetupInvalidKey,
  'no_instance_role' => t.cSetupNoInstanceRole,
  'unreachable' || 'provider_error' => t.cSetupUnreachable,
  'not_configured' => t.cSetupNotConnected,
  'weak_password' => t.cWeakPassword,
  'invalid_endpoint' => t.err_invalid_endpoint,
  'invalid_bucket' => t.err_invalid_bucket,
  'invalid_region' => t.err_invalid_region,
  'invalid_retention' => t.err_invalid_retention,
  'invalid_service_account' => t.err_invalid_service_account,
  'invalid_mode' => t.err_invalid_mode,
  'missing_field' => t.err_missing_field,
  'toss_unverified' => t.err_toss_unverified,
  'invalid_secret_key' => t.err_invalid_secret_key,
  'invalid_security_key' => t.err_invalid_security_key,
  'invalid_client_key' => t.err_invalid_client_key,
  'key_mode_mismatch' => t.err_key_mode_mismatch,
  'billing_invalid_key' => t.cSetupBillingInvalidKey,
  'totp_invalid' => t.cOwnerCodeWrong,
  'totp_reused' => t.err_totp_reused,
  'totp_required' => t.err_totp_required,
  'second_factor_required' => t.err_second_factor_required,
  'recovery_unconfirmed' => t.err_recovery_unconfirmed,
  'nothing_saved' => t.cSetupNothingSaved,
  _ => t.cInvalidValue,
};
