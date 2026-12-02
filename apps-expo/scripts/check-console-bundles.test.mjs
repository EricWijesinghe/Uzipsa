import assert from 'node:assert/strict';
import { test } from 'node:test';

import { DEV_ROUTES, problems } from './check-console-bundles.mjs';

test('each console variant carries only its own sections', () => {
  const routes = DEV_ROUTES.map((r) => `"${r}"`).join(';');
  const both = `a="__ADMIN_ONLY__";b="__DEV_ONLY__";${routes}`;
  assert.deepEqual(problems('developer', both), []);
  assert.deepEqual(problems('developer', `a="__ADMIN_ONLY__";${routes}`), ['developer: missing __DEV_ONLY__']);
  assert.deepEqual(problems('web', 'a="__ADMIN_ONLY__";get("/v1/admin/features")'), []);
  assert.deepEqual(problems('web', both), ['web: carries __DEV_ONLY__', ...DEV_ROUTES.map((r) => `web: carries ${r}`)]);
  assert.deepEqual(problems('admin', 'a="__ADMIN_ONLY__";get("/v1/admin/features")'), []);
  assert.deepEqual(problems('admin', `a="__ADMIN_ONLY__";\`/v1/admin/features/\${n}\``), [
    'admin: carries /v1/admin/features/',
  ]);
  assert.deepEqual(problems('admin', both), [
    'admin: carries __DEV_ONLY__',
    ...DEV_ROUTES.map((r) => `admin: carries ${r}`),
  ]);
  assert.deepEqual(problems('staff', 'x=1'), []);
  assert.deepEqual(problems('staff', both), [
    'staff: carries __ADMIN_ONLY__',
    'staff: carries __DEV_ONLY__',
    ...DEV_ROUTES.map((r) => `staff: carries ${r}`),
  ]);
});

test('an empty export or an unknown variant fails', () => {
  assert.deepEqual(problems('staff', ''), ['no bundle found']);
  assert.deepEqual(problems('dev', 'x'), ['unknown variant dev']);
});
