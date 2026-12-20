import http from 'k6/http';
import exec from 'k6/execution';
import { SharedArray } from 'k6/data';
import { Counter, Rate, Trend } from 'k6/metrics';

const plan = JSON.parse(open(__ENV.LT_PLAN));
const node = plan.nodes[Number(__ENV.LT_NODE_INDEX || 0)];
const c = plan.config;
const users = new SharedArray('accounts', () => JSON.parse(open(__ENV.LT_ACCOUNTS)));
const began = new Counter('lt_started');
const result = new Trend('lt_result_ms', true);
const success = new Rate('lt_first_success');
const finished = new Counter('lt_finished');
const delay = Math.max(0, (plan.start_ms - Date.now()) / 1000);
const timestamp = value => typeof value === 'string'
  && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(Z|[+-]\d{2}:\d{2})$/.test(value);

export const options = {
  scenarios: { first_ticket: {
    executor: 'constant-arrival-rate', rate: node.rate, timeUnit: '1s',
    duration: `${c.duration_seconds}s`, startTime: `${delay.toFixed(3)}s`,
    preAllocatedVUs: c.preallocated_vus, maxVUs: c.max_vus,
    gracefulStop: `${c.graceful_stop_seconds}s`,
  } },
  thresholds: { lt_first_success: ['rate==1'], dropped_iterations: ['count==0'],
    lt_started: [`count==${node.count}`],
    ...(c.node_count === 1 ? { lt_result_ms: ['p(99)<1000'] } : {}) },
  noConnectionReuse: false, noVUConnectionReuse: false, maxRedirects: 0,
  systemTags: ['status', 'method', 'name', 'scenario', 'error_code'],
  tags: { run: plan.run_id, node: String(node.index) },
  summaryTrendStats: ['avg', 'min', 'max', 'p(95)', 'p(99)'],
};

export function setup() {
  if (Date.now() >= plan.start_ms) throw new Error('Missed common start; create a new plan');
  if (users.length !== node.count) throw new Error('Shard account count mismatch');
  const until = plan.start_ms / 1000 + c.duration_seconds + c.graceful_stop_seconds;
  for (const u of users) if (u.exp <= until) throw new Error('Expired account shard');
}

export default function () {
  const local = exec.scenario.iterationInInstance;
  // Scheduler boundary rounding must not issue a duplicate user or an extra request.
  if (local >= users.length) return;
  const u = users[local];
  const startedMs = Date.now();
  const index = node.offset + local;
  exec.vu.metrics.metadata.record = JSON.stringify({ index, memberId: u.memberId, startedMs });
  began.add(1);
  delete exec.vu.metrics.metadata.record;
  const response = http.post(`${c.target_url}/api/popups/${plan.popup_id}/queue/tickets`, '{}', {
    headers: { Authorization: `Bearer ${u.accessToken}`, 'Content-Type': 'application/json' },
    timeout: `${c.request_timeout_seconds}s`, tags: { name: 'POST first ticket' },
  });
  const finishedMs = Date.now(); // Stop before JSON validation; includes connection preparation.
  let data = null;
  try { data = response.json(); } catch (_) { /* Invalid body remains a failure. */ }
  const payload = data && data.data;
  const t = payload && payload.ticket;
  const ok = response.status === 201 && ['QUEUE_WAITING', 'QUEUE_READY'].includes(data && data.code)
    && payload && String(payload.popupId) === plan.popup_id && t && typeof t.ticketId === 'string'
    && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(t.ticketId)
    && Number.isSafeInteger(t.number) && t.number > 0
    && Object.keys(payload).length === 5 && Object.keys(t).length === 5
    && payload.entry === null && payload.reservationId === null && timestamp(payload.serverTime)
    && timestamp(t.issuedAt)
    && (data.code === 'QUEUE_WAITING' ? t.calledAt === null && t.entryDeadlineAt === null
      : timestamp(t.calledAt) && timestamp(t.entryDeadlineAt));
  const record = { index, memberId: u.memberId, popupId: plan.popup_id,
    ticketId: t && t.ticketId || null, number: t && t.number || null,
    status: response.status, code: data && data.code || 'INVALID_RESPONSE',
    errorCode: response.error_code || 0, ok: Boolean(ok),
    startedMs, finishedMs, elapsedMs: finishedMs - startedMs };
  success.add(Boolean(ok));
  // Metadata is for high-cardinality evidence, not metric tags or console output.
  exec.vu.metrics.metadata.record = JSON.stringify(record);
  result.add(record.elapsedMs);
  delete exec.vu.metrics.metadata.record;
  finished.add(1);
}

export function handleSummary(data) {
  const startedCount = data.metrics.lt_started ? data.metrics.lt_started.values.count : 0;
  const finishedCount = data.metrics.lt_finished ? data.metrics.lt_finished.values.count : 0;
  return { [__ENV.LT_SUMMARY]: JSON.stringify({ metrics: data.metrics,
    interrupted: Math.max(0, startedCount - finishedCount), completed: finishedCount }) };
}
