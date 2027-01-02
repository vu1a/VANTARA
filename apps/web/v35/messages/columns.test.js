import { expect, it } from 'vitest';
import { clampColumn } from './columns.js';
it('العمود بين حديه، ولا يأكل المحادثة', () => {
  expect([clampColumn('side', 100, 900), clampColumn('side', 450, 900), clampColumn('side', 900, 900), clampColumn('info', 500, 300)]).toEqual([260, 450, 620, 300]);
});
