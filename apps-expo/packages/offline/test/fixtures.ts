import type { JobView } from '../src/jobs';
import { memoOp, stepOp, type Step } from '../src/team';

export const AT = new Date('2026-12-10T00:00:00Z');

export const stepOf = (opId: string, jobId: string, step: Step = 'arrive') => stepOp(jobId, step, AT, () => opId);

export const memoMemo = memoOp('job-m', '주차는 지하 2층', 3, () => 'memo-1');

export const view = (id: string, over: Partial<JobView> = {}): JobView => ({
  id,
  visit_date: '2026-12-10',
  status: 2,
  progress: null,
  version: 0,
  completed_at: null,
  customer_name: '김지은',
  customer_phone: '01012345678',
  ...over,
});
