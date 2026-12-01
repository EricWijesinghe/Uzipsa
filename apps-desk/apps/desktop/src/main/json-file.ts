import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';

// 사용자 폴더에 두는 작은 설정 파일. 없거나 깨져 있어도 앱은 떠야 하므로 못 읽으면 null 이다.
export function readJsonFile(path: string): unknown {
  try {
    return JSON.parse(readFileSync(path, 'utf8'));
  } catch {
    return null;
  }
}

// 저장에 실패해도(디스크가 찼거나 권한이 없거나) 앱을 멈추지 않는다. 다음에 기본값으로 뜰 뿐이다.
export function writeJsonFile(path: string, value: unknown): void {
  try {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, JSON.stringify(value));
  } catch {
    // 위에 적은 대로 넘어간다.
  }
}
