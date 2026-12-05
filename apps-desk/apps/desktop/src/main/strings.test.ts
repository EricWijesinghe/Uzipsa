import { readdirSync, readFileSync } from 'node:fs';
import { join, relative, sep } from 'node:path';

import { EN } from '@desk/ui/i18n-table';
import * as ts from 'typescript';
import { describe, expect, it } from 'vitest';

// 화면에 보이는 한국어 문구마다 영어가 있는지 본다. 한국어 문구가 곧 영어 표의 열쇠다(t('폴더 열기')).
const DESK = join(import.meta.dirname, '../../../..');
const ROOTS = ['apps/desktop/src/renderer/src', 'packages/ui/src', 'packages/api/src/errors'];
const EXTRA_FILES = ['apps/desktop/src/main/tray.ts', 'packages/api/src/schema/quote.ts'];
// 연결 기록(문제를 살필 때 읽는 파일)과 조사 붙이기는 화면 문구가 아니다.
const SKIPPED =
  /\.test\.|[/\\]test-[^/\\]*$|[/\\]testing[/\\]|app[/\\]connection-log\.ts$|josa\.ts$|\.d\.ts$/;
// 고객에게 읽어 주거나 보내는 글은 고객의 말(한국어)로 둔다.
const CUSTOMER_TEXT = [/^`안녕하세요, /, /^`\[\$\{found\.brandName\}\]/];
const HANGUL = /[가-힣]/;

function sourceFiles(dir: string): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) {
      return sourceFiles(path);
    }
    return /\.tsx?$/.test(entry.name) && !SKIPPED.test(path) ? [path] : [];
  });
}

// 개발자가 읽는 글(던지는 오류, 연결 기록)은 거른다.
function forDevelopers(node: ts.Node, file: ts.SourceFile): boolean {
  const found = ts.findAncestor(
    node.parent,
    (parent) =>
      (ts.isNewExpression(parent) && parent.expression.getText(file).endsWith('Error')) ||
      (ts.isCallExpression(parent) &&
        /(^|\.)(log|writeLog)$|^console\./.test(parent.expression.getText(file))),
  );
  return found !== undefined;
}

function isKeyLike(node: ts.Node): boolean {
  const parent = node.parent;
  return (
    ts.isImportDeclaration(parent) ||
    ts.isLiteralTypeNode(parent) ||
    ts.isCaseClause(parent) ||
    (ts.isPropertyAssignment(parent) && parent.name === node) ||
    (ts.isBinaryExpression(parent) && /^[!=]==?$/.test(parent.operatorToken.getText()))
  );
}

interface Found {
  readonly keys: Map<string, string>;
  readonly templates: string[];
}

function scan(): Found {
  const keys = new Map<string, string>();
  const templates: string[] = [];
  const files = [
    ...ROOTS.flatMap((root) => sourceFiles(join(DESK, root))),
    ...EXTRA_FILES.map((file) => join(DESK, file)),
  ];
  for (const path of files) {
    const text = readFileSync(path, 'utf8');
    const kind = path.endsWith('x') ? ts.ScriptKind.TSX : ts.ScriptKind.TS;
    const file = ts.createSourceFile(path, text, ts.ScriptTarget.Latest, true, kind);
    const where = (node: ts.Node): string =>
      `${relative(DESK, path).split(sep).join('/')}:${String(file.getLineAndCharacterOfPosition(node.getStart(file)).line + 1)}`;
    const visit = (node: ts.Node): void => {
      if (ts.isTemplateExpression(node)) {
        const source = node.getText(file);
        const literal = [
          node.head.text,
          ...node.templateSpans.map((span) => span.literal.text),
        ].join('');
        if (
          HANGUL.test(literal) &&
          !forDevelopers(node, file) &&
          !CUSTOMER_TEXT.some((re) => re.test(source))
        ) {
          templates.push(`${where(node)} ${source}`);
        }
      } else if (
        ts.isStringLiteral(node) ||
        ts.isNoSubstitutionTemplateLiteral(node) ||
        ts.isJsxText(node)
      ) {
        const value = ts.isJsxText(node) ? node.text.trim().replace(/\s+/g, ' ') : node.text;
        if (HANGUL.test(value) && !isKeyLike(node) && !forDevelopers(node, file)) {
          keys.set(value, where(node));
        }
      }
      ts.forEachChild(node, visit);
    };
    visit(file);
  }
  return { keys, templates };
}

const found = scan();
const placeholders = (text: string): string[] =>
  [...text.matchAll(/\{(\d)(?::[^}]+)?\}/g)].map((match) => match[1] ?? '').sort();

describe('화면 문구의 영어', () => {
  it('한국어 문구마다 영어가 있다', () => {
    const missing = [...found.keys]
      .filter(([ko]) => EN[ko] === undefined)
      .map(([ko, at]) => `${at} ${ko}`);
    expect(missing).toStrictEqual([]);
  });

  it('값이 끼는 문구는 t() 의 자리 표시({0})로 적는다 — 템플릿 문자열은 영어로 바꿀 수 없다', () => {
    expect(found.templates).toStrictEqual([]);
  });

  it('영어 문구는 한국어와 같은 자리 표시를 쓴다', () => {
    const wrong = Object.entries(EN).filter(
      ([ko, en]) => placeholders(ko).join() !== placeholders(en).join(),
    );
    expect(wrong).toStrictEqual([]);
  });

  it('영어 표에 쓰지 않는 문구가 남아 있지 않다', () => {
    // main 이 창 제목으로 넘기는 글(녹취 인증)은 main/index.ts 에 있다.
    const mainText = readFileSync(join(DESK, 'apps/desktop/src/main/index.ts'), 'utf8');
    const unused = Object.keys(EN).filter(
      (ko) => !found.keys.has(ko) && !mainText.includes(`'${ko}'`),
    );
    expect(unused).toStrictEqual([]);
  });

  it('영어 문구에는 한글이 없다(언어 이름 한국어만 빼고)', () => {
    const korean = Object.entries(EN).filter(([ko, en]) => ko !== '한국어' && HANGUL.test(en));
    expect(korean).toStrictEqual([]);
  });
});
