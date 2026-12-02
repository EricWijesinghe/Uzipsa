import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { launchHelper } from './keyphone-helper';

// 진짜 프로그램을 띄워 관으로 주고받아 본다. 보조 프로그램 대신, 같은 약속으로 말하는 작은 스크립트를 쓴다.
describe.skipIf(process.platform === 'win32')('실제로 띄운 프로그램과 주고받기', () => {
  // 프로그램 하나를 새로 띄우는 데 걸리는 시간은 PC 가 바쁠수록 길어진다. 넉넉히 기다린다.
  const PATIENT = { timeout: 15_000 };
  const TEST_TIMEOUT_MS = 40_000;
  let directory = '';

  beforeEach(() => {
    directory = mkdtempSync(join(tmpdir(), 'desk-keyphone-'));
  });

  afterEach(() => {
    rmSync(directory, { recursive: true, force: true });
  });

  function script(body: string): string {
    const file = join(directory, 'helper.mjs');
    writeFileSync(file, `#!/usr/bin/env node\n${body}\n`);
    chmodSync(file, 0o755);
    return file;
  }

  it(
    '--stdio 로 띄우고, 쓴 줄을 받고, 보낸 줄이 그 프로그램에 닿는다. 입력을 닫으면 끝난다',
    async () => {
      const file = script(`
      process.stdout.write(JSON.stringify({ type: 'ready', mode: process.argv[2] }) + '\\n');
      process.stdin.setEncoding('utf8');
      process.stdin.on('data', (text) => { process.stdout.write('받음:' + text); });
      process.stdin.on('end', () => { process.exit(0); });
    `);
      const child = launchHelper(file);
      let output = '';
      child.onOutput((chunk) => {
        output += chunk;
      });
      const exited = new Promise<string>((resolve) => {
        child.onExit(resolve);
      });

      await vi.waitFor(() => {
        expect(output).toContain('"mode":"--stdio"');
      }, PATIENT);
      child.write('한 줄\n');
      await vi.waitFor(() => {
        expect(output).toContain('받음:한 줄\n');
      }, PATIENT);
      child.end();

      await expect(exited).resolves.toBe('보조 프로그램이 꺼짐 code=0 signal=null');

      // 꺼진 뒤에 써도 탈이 없다.
      expect(() => {
        child.write('늦은 줄\n');
      }).not.toThrow();
    },
    TEST_TIMEOUT_MS,
  );

  it(
    '띄우지 못해도 꺼졌다고 한 번 알린다',
    async () => {
      const child = launchHelper(join(directory, '없는 파일'));
      const exit = vi.fn<(reason: string) => void>();
      child.onExit(exit);

      await vi.waitFor(() => {
        expect(exit).toHaveBeenCalledOnce();
      }, PATIENT);

      expect(exit.mock.calls[0]?.[0]).toMatch(/^보조 프로그램을 띄우지 못함 .*ENOENT/u);
    },
    TEST_TIMEOUT_MS,
  );
});
