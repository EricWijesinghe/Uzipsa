// Android 11+ package visibility for the payment WebView: card, bank and wallet apps the hosted Toss page may open
// (Toss WebView guide). Opening an app link works without this; it lets the OS resolve `intent:` targets and
// `market://` fallbacks reliably on every device.
const { withAndroidManifest } = require('expo/config-plugins');

const PAY_PACKAGES = [
  'kvp.jjy.MispAndroid320', // ISP/페이북
  'com.kbcard.cxh.appcard', // KB Pay
  'com.kbstar.liivbank',
  'com.kbstar.reboot',
  'com.samsung.android.spay', // 삼성페이
  'com.samsung.android.spaylite',
  'com.shcard.smartpay', // 신한 SOL페이
  'com.shinhancard.smartshinhan',
  'com.hyundaicard.appcard', // 현대카드
  'kr.co.samsungcard.mpocket', // 삼성카드
  'com.lotte.lpay', // 롯데카드
  'com.lcacApp',
  'nh.smart.nhallonepay', // NH pay
  'com.hanaskcard.paycla', // 하나카드
  'kr.co.hanamembers.hmscustomer',
  'com.wooricard.smartapp', // 우리카드
  'com.wooribank.smart.npib',
  'kr.co.citibank.citimobile', // 씨티카드
  'com.kakao.talk', // 카카오페이
  'com.nhn.android.search', // 네이버페이
  'viva.republica.toss', // 토스
  'com.nhnent.payapp', // 페이코
  'com.ssg.serviceapp.android.egiftcertificate', // SSG페이
  'com.kftc.bankpay.android', // 계좌이체
  'com.TouchEn.mVaccine.webs', // 카드사 백신
  'com.ahnlab.v3mobileplus',
  'kr.co.shiftworks.vguardweb',
];

/** Adds `<queries><package android:name=…/>` for each payment app, once. */
function withPayQueries(config) {
  return withAndroidManifest(config, (c) => {
    const manifest = c.modResults.manifest;
    const queries = (manifest.queries ??= [{}]);
    const q = queries[0];
    const present = new Set((q.package ?? []).map((p) => p.$['android:name']));
    q.package = [
      ...(q.package ?? []),
      ...PAY_PACKAGES.filter((name) => !present.has(name)).map((name) => ({ $: { 'android:name': name } })),
    ];
    return c;
  });
}

module.exports = withPayQueries;
module.exports.PAY_PACKAGES = PAY_PACKAGES;
