import http from 'k6/http';
import { check, sleep } from 'k6';
import { htmlReport } from 'https://raw.githubusercontent.com/benc-uk/k6-reporter/main/dist/bundle.js';
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.0.1/index.js';

export const options = {
  // keep the session cookie across iterations, like a returning user
  noCookiesReset: true,
  // thresholds on the measured scenario only, so warm-up traffic stays out of the
  // reported numbers (these submetrics also appear in --summary-export)
  thresholds: {
    'http_req_failed{scenario:average_load}': ['rate<0.01'],
    'http_req_duration{scenario:average_load}': ['p(99)<1000'],
    'http_reqs{scenario:average_load}': ['count>0'],
  },
  scenarios: {
    // ARCHITECTURE.md §15: 1 minute at 10% of target load (JIT, pools, caches)
    warm_up: {
      executor: 'constant-vus',
      vus: 2,
      duration: '60s',
      gracefulStop: '0s',
    },
    average_load: {
      executor: 'ramping-vus',
      startTime: '60s',
      stages: [
        { duration: '10s', target: 20 },
        { duration: '50s', target: 20 },
        { duration: '5s', target: 0 },
      ],
    },
  },
};

export default function () {  
  const response = http.get('http://localhost:8080/tables');

  check(response, {
    'status is 200': (r) => r.status === 200,
  });
}

export function handleSummary(data) {
  return {
    'reports/report.spring-boot-readheavy.html': htmlReport(data),
    stdout: textSummary(data, { indent: ' ', enableColors: true }),
  };
}