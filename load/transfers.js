// Posts transfers of 0.01 between accounts and prints throughput and latency.
//
//   SCENARIO=spread    each transfer uses two random accounts out of 200
//   SCENARIO=one-payer every transfer leaves the same account, so all of them
//                      wait for the same row lock
import http from 'k6/http';
import { check, fail } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const SCENARIO = __ENV.SCENARIO || 'spread';
const VUS = Number(__ENV.VUS || 20);
const SECONDS = Number(__ENV.SECONDS || 30);
const ACCOUNTS = 200;

const posted = new Counter('transfers_posted');
const duration = new Trend('transfer_duration', true);

export const options = {
  scenarios: { transfers: { executor: 'constant-vus', vus: VUS, duration: `${SECONDS}s` } },
  setupTimeout: '2m',
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
  thresholds: { checks: ['rate==1'] },
};

const params = {
  headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${__ENV.TOKEN}` },
};

function createAccount(accountType) {
  const response = http.post(`${BASE_URL}/api/v1/accounts`, JSON.stringify({ accountType, currency: 'BRL' }), params);
  if (response.status !== 201) {
    fail(`Could not create an account: ${response.status}. Is TOKEN a valid ADMIN token?`);
  }
  return response.json('accountId');
}

function post(eventType, debit, credit, amount) {
  const entry = (accountId, entryType) => ({ accountId, amount, currency: 'BRL', entryType });
  return http.post(`${BASE_URL}/api/v1/transactions`, JSON.stringify({
    externalId: uuidv4(),
    eventType,
    entries: [entry(debit, 'DEBIT'), entry(credit, 'CREDIT')],
  }), params);
}

export function setup() {
  const funding = createAccount('LIABILITY');
  const accounts = [];
  for (let i = 0; i < ACCOUNTS; i++) {
    const account = createAccount('ASSET');
    if (post('DEPOSIT', account, funding, 1000000).status !== 201) {
      fail('Could not deposit the opening balance');
    }
    accounts.push(account);
  }
  return accounts;
}

export default function (accounts) {
  const payer = SCENARIO === 'one-payer' ? 0 : Math.floor(Math.random() * ACCOUNTS);
  const receiver = (payer + 1 + Math.floor(Math.random() * (ACCOUNTS - 1))) % ACCOUNTS;

  const response = post('TRANSFER', accounts[receiver], accounts[payer], 0.01);

  if (check(response, { 'transfer was posted': (r) => r.status === 201 })) {
    posted.add(1);
  }
  duration.add(response.timings.duration);
}

export function handleSummary(data) {
  const time = data.metrics.transfer_duration.values;
  const count = data.metrics.transfers_posted ? data.metrics.transfers_posted.values.count : 0;
  const failed = data.metrics.checks.values.fails;
  return {
    stdout: `${SCENARIO}: ${VUS} clients, ${SECONDS} s
  posted   ${count} (${(count / SECONDS).toFixed(0)}/s), failed ${failed}
  latency  p50 ${time.med.toFixed(1)} ms, p95 ${time['p(95)'].toFixed(1)} ms, p99 ${time['p(99)'].toFixed(1)} ms, max ${time.max.toFixed(1)} ms
`,
  };
}
