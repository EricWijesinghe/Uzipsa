import assert from 'node:assert/strict';
import { test } from 'node:test';

import { problems } from './check-console-bundles.mjs';

test('each console variant carries only its own sections', () => {
  const both = 'a="__ADMIN_ONLY__";b="__DEV_ONLY__"';
  assert.deepEqual(problems('developer', both), []);
  assert.deepEqual(problems('developer', 'a="__ADMIN_ONLY__"'), ['developer: missing __DEV_ONLY__']);
  assert.deepEqual(problems('web', 'a="__ADMIN_ONLY__"'), []);
  assert.deepEqual(problems('web', both), ['web: carries __DEV_ONLY__']);
  assert.deepEqual(problems('admin', 'a="__ADMIN_ONLY__"'), []);
  assert.deepEqual(problems('admin', both), ['admin: carries __DEV_ONLY__']);
  assert.deepEqual(problems('staff', 'x=1'), []);
  assert.deepEqual(problems('staff', both), ['staff: carries __ADMIN_ONLY__', 'staff: carries __DEV_ONLY__']);
});

test('an empty export or an unknown variant fails', () => {
  assert.deepEqual(problems('staff', ''), ['no bundle found']);
  assert.deepEqual(problems('dev', 'x'), ['unknown variant dev']);
});
