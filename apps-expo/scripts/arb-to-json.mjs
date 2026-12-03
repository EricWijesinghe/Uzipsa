// Builds packages/i18n/src/locales/{ko,en}.json from the ARB files.
// Sources, later ones winning: arb/base (current app copy), arb/v1 (DODA's Version 1 copy), arb/v1-extra.*.json (V1 copy not in either ARB).
// Keys or values that describe automated chat replies or two-factor sign-in are not part of Uzipsa (password only;
// sensitive actions re-ask the password): a V1 value that mentions them falls back to the base value, otherwise the key
// is dropped. `--check` fails when the committed JSON differs. Every Korean key needs an English value.
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', 'packages', 'i18n');
const check = process.argv.includes('--check');
const BANNED_VALUE =
  /\bAI\b|인증 앱|2단계|복구 코드|승인 코드|사장님 코드|authenticator|two-step|two-factor|recovery code|approval code|owner code/i;
const BANNED_KEYS = new Set([
  'chatAiNotice',
  'err_invalid_model',
  'oFlagAi',
  'cRbHoursHint',
  'ruleAiChatRetentionDays',
]);
const isBannedKey = (k) =>
  /^(ai[A-Z]|cMfa|cOwnerCode|oaRecovery|oaTotp|err_mfa_|err_totp_|err_recovery_)/.test(k) || BANNED_KEYS.has(k);

const readJson = (p) => (existsSync(p) ? JSON.parse(readFileSync(p, 'utf8')) : {});
const strings = (o) => Object.fromEntries(Object.entries(o).filter(([k]) => !k.startsWith('@')));

/**
 * Flutter reads ARB apostrophes literally; ICU (i18next-icu) starts a quoted literal at an apostrophe before
 * `{ } # |`, so "'{status}'" would print the placeholder name. Doubling exactly those keeps the Flutter meaning.
 */
export const icuApostrophes = (msg) => msg.replace(/'(?=[{}#|])/g, "''");

function merge(lang) {
  const base = strings(readJson(join(root, 'arb', 'base', `app_${lang}.arb`)));
  const v1 = strings(readJson(join(root, 'arb', 'v1', `app_${lang}.arb`)));
  const extra = readJson(join(root, 'arb', `v1-extra.${lang}.json`));
  const out = {};
  for (const [k, v] of Object.entries({ ...base, ...v1 })) {
    if (isBannedKey(k)) continue;
    if (!BANNED_VALUE.test(v)) out[k] = icuApostrophes(v);
    else if (base[k] !== undefined && !BANNED_VALUE.test(base[k])) out[k] = icuApostrophes(base[k]);
  }
  // Reviewed copy written for Uzipsa: the console's sign-in factor wording (M1.2) is meant, so no filter here.
  for (const [k, v] of Object.entries(extra)) out[k] = icuApostrophes(v);
  return out;
}

/** ICU argument names in a message, e.g. "{n}개" -> ["n"]; plural branches are not arguments. */
export function placeholders(msg) {
  const names = new Set();
  for (const m of msg.matchAll(/\{\s*([A-Za-z_]\w*)\s*(?:[,}])/g)) names.add(m[1]);
  return [...names].sort().join(',');
}

const ko = merge('ko');
const en = merge('en');
const problems = [];
const missingEn = [];
for (const k of Object.keys(ko)) {
  // The owner reviews every app in English: a Korean line with no English copy fails the build.
  if (en[k] === undefined || (en[k].trim() === '' && ko[k].trim() !== '')) {
    missingEn.push(k);
  } else if (placeholders(ko[k]) !== placeholders(en[k])) {
    problems.push(`placeholders differ for ${k}: ko {${placeholders(ko[k])}} en {${placeholders(en[k])}}`);
  }
}
for (const k of Object.keys(en)) if (ko[k] === undefined) delete en[k];
// v1-extra keys are reviewed Uzipsa copy (see merge); the ARB-derived rest must stay clean.
const extraKeys = new Set(['ko', 'en'].flatMap((l) => Object.keys(readJson(join(root, 'arb', `v1-extra.${l}.json`)))));
for (const [k, v] of Object.entries({ ...ko, ...en }))
  if (BANNED_VALUE.test(v) && !extraKeys.has(k)) problems.push(`banned wording in ${k}`);

const sorted = (o) =>
  Object.fromEntries(
    Object.keys(o)
      .sort()
      .map((k) => [k, o[k]]),
  );
const files = {
  'ko.json': JSON.stringify(sorted(ko), null, 1) + '\n',
  'en.json': JSON.stringify(sorted(en), null, 1) + '\n',
};
if (missingEn.length) problems.push(`en: ${missingEn.length} Korean keys have no English copy: ${missingEn.join(' ')}`);
// A Korean line rewritten in v1-extra needs its English rewritten there too, or the English reads the old copy.
const extraKo = readJson(join(root, 'arb', 'v1-extra.ko.json'));
const extraEn = readJson(join(root, 'arb', 'v1-extra.en.json'));
const unpaired = Object.keys(extraKo).filter((k) => !extraEn[k]?.trim());
if (unpaired.length) problems.push(`v1-extra.en.json is missing ${unpaired.length} keys: ${unpaired.join(' ')}`);
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
for (const [name, text] of Object.entries(files)) {
  const path = join(root, 'src', 'locales', name);
  if (check) {
    if (!existsSync(path) || readFileSync(path, 'utf8') !== text) {
      console.error(`${name} is out of date: run npm run i18n`);
      process.exit(1);
    }
  } else writeFileSync(path, text);
}
console.log(`i18n: ${Object.keys(ko).length} keys`);
