import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(99)<1000'],
  },
  scenarios: {
    average_load: {
      executor: 'ramping-vus',
      stages: [
        { duration: '10s', target: 20 },
        { duration: '50s', target: 20 },
        { duration: '5s', target: 0 },
      ],
    },
  },
};

export default function () {
  const response = http.get('http://localhost:8000/hello');

  check(response, {
    'status is 200': (r) => r.status === 200,
  });

  sleep(1);
}