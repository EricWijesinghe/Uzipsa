import { existsSync, readdirSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';

import type { Configuration } from 'electron-builder';

// Windows 설치 파일을 만드는 설정. `pnpm --filter @desk/desktop package` 가 화면 · main 을 빌드한 뒤 이것으로 꾸린다.
// 빌드할 때 넣는 값(환경변수):
//   VITE_API_BASE_URL  상담사 프로그램이 붙을 서버 주소(electron-vite 가 읽는다. 없으면 개발용 주소가 들어간다)
//   VITE_DESK_UPDATE_PUBLIC_KEY  업데이트 서명의 공개 키(Ed25519 SPKI, base64). 없으면 새 버전을 찾지 않는 개발용이다
//   DESK_PUBLISHER_NAME  코드 서명 인증서의 이름(사장님이 클라우드 서명을 갖춘 뒤). 있으면 업데이트 도구가 서명자도 맞춘다
//   DESK_REQUIRE_HELPER=1  키폰 보조 프로그램이 없으면 멈춘다(CI 에서 쓴다)

const HELPER_FOLDER = 'keyphone';
const HELPER_FILES = ['KeyphoneHelper.exe', 'KeyphoneHelper.exe.config', 'KeyphoneHelper.Core.dll'];

// 창 · 트레이 아이콘. 빌드는 이 폴더의 파일을 out/ 으로 옮기지 않고 제자리(../../resources)에서 가리키기만 한다.
// 그래서 설치본에 따로 넣어야 하고, 빠지면 프로그램이 켜지다 멈춘다(개발 중에는 프로젝트 폴더에 있어 드러나지 않는다).
const ICON_FOLDER = 'resources';
const ICON_FILES = `${ICON_FOLDER}/*.png`;

// 꾸러미 관리자의 `catalog:` 표기에서는 Electron 버전을 읽지 못한다. 설치돼 있는 것의 버전을 직접 읽는다.
function installedElectronVersion(): string {
  const manifest: unknown = createRequire(import.meta.url)('electron/package.json');
  if (
    typeof manifest === 'object' &&
    manifest !== null &&
    'version' in manifest &&
    typeof manifest.version === 'string'
  ) {
    return manifest.version;
  }
  throw new Error('설치된 electron 의 버전을 읽지 못했다');
}

// 키폰 보조 프로그램은 HELPER/ 를 Windows 에서 빌드해 keyphone/ 에 옮겨 둔 것을 넣는다.
// 업체의 키폰 연결 부품(OCX)은 넣지 않는다 — 그 PC 에 따로 등록돼 있어야 한다.
function helperIsStaged(): boolean {
  const staged = HELPER_FILES.every((file) =>
    existsSync(join(import.meta.dirname, HELPER_FOLDER, file)),
  );
  if (!staged && process.env['DESK_REQUIRE_HELPER'] === '1') {
    throw new Error(`${HELPER_FOLDER}/ 에 키폰 보조 프로그램이 없다: ${HELPER_FILES.join(', ')}`);
  }
  return staged;
}

// 꾸린 설치본에 들어가지 않은 아이콘의 이름. 아이콘은 묶음 밖에 풀어 두므로 파일이 있는지로 본다.
function missingIcons(packedResourcesDir: string): string[] {
  const packed = join(packedResourcesDir, 'app.asar.unpacked', ICON_FOLDER);
  return readdirSync(join(import.meta.dirname, ICON_FOLDER))
    .filter((file) => file.endsWith('.png'))
    .filter((file) => !existsSync(join(packed, file)));
}

// 새 버전은 우집사 서버(/v1/desk/update)에서 받는다. 서버 주소가 없으면(개발용) 업데이트 정보 없이 꾸린다.
const apiBase = process.env['VITE_API_BASE_URL']?.trim().replace(/\/+$/u, '') ?? '';
const updateUrl = apiBase === '' ? '' : `${apiBase}/v1/desk/update`;
const publisherName = process.env['DESK_PUBLISHER_NAME']?.trim() ?? '';

const config: Configuration = {
  appId: 'kr.co.uzipsa.desk',
  productName: '우집사 상담 데스크',
  electronVersion: installedElectronVersion(),
  directories: { output: 'dist' },
  // 코드는 빌드가 out/ 에 묶어 둔다. 아이콘은 거기에 없어서 따로 넣는다.
  files: ['out/**/*', ICON_FILES],
  // 아이콘은 묶음(app.asar) 밖에 풀어 둔다. 프로그램은 같은 경로로 읽고, 꾸린 뒤에는 파일로 확인할 수 있다.
  asarUnpack: [ICON_FILES],
  // 아이콘이 하나라도 빠졌으면 설치 파일을 만들지 않는다.
  afterPack: (context) => {
    const missing = missingIcons(context.packager.getResourcesDir(context.appOutDir));
    if (missing.length > 0) {
      throw new Error(`설치본에 아이콘이 빠졌다: ${missing.join(', ')}`);
    }
  },
  // 넣을 node_modules 가 없다. 거짓을 돌려주면 의존성을 따로 모으지 않는다 —
  // 모으게 두면 화면 묶음에 이미 들어간 것(React 등)과 작업 공간의 꾸러미까지 통째로 복사한다.
  beforeBuild: async () => Promise.resolve(false),
  // 설치본의 이름. 사용자 폴더(창 위치 · 설정 · 보관해 둔 로그인)의 이름이 여기서 정해진다.
  extraMetadata: { name: 'uzipsa-desk', productName: '우집사 상담 데스크' },
  extraResources: helperIsStaged()
    ? [{ from: HELPER_FOLDER, to: HELPER_FOLDER, filter: HELPER_FILES }]
    : [],
  win: {
    target: [{ target: 'nsis', arch: ['x64'] }],
    icon: 'resources/icon.png',
    // 실행 파일 이름은 영문으로 둔다(바로가기와 프로그램 목록에는 제품 이름이 보인다).
    executableName: 'uzipsa-desk',
    ...(publisherName === '' ? {} : { signtoolOptions: { publisherName: [publisherName] } }),
  },
  nsis: {
    // 묻는 화면 없이 바로 깐다. 쓰는 사람 폴더에 깔아 관리자 권한을 묻지 않는다: PC 전체 설치는 새 버전을 깔 때도
    // 관리자 권한을 물어, 관리자가 아닌 상담원 자리에서는 프로그램이 꺼진 채로 설치가 멈춘다(전화가 와도 모른다).
    oneClick: true,
    perMachine: false,
    // eslint-disable-next-line no-template-curly-in-string -- 꾸리는 도구가 버전과 확장자를 채워 넣는 자리 표시다(자바스크립트의 템플릿이 아니다)
    artifactName: 'uzipsa-desk-setup-${version}.${ext}',
    shortcutName: '우집사 상담 데스크',
    runAfterFinish: true,
    // 지워도 사용자 폴더(설정 · 창 위치)는 남긴다. 다시 깔면 이어서 쓴다.
    deleteAppDataOnUninstall: false,
  },
  // 주소가 있을 때만 업데이트 정보(latest.yml)를 만들고, 설치본에 받아 올 주소를 적어 넣는다.
  publish: updateUrl === '' ? null : [{ provider: 'generic', url: updateUrl }],
};

export default config;
