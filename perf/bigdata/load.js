// Mixed load on the local big-data stack. Run it with perf/bigdata/load.sh.
import { check } from 'k6';
import http from 'k6/http';

const ORDERS = 'http://order-service:8080/api/v1';
const INVENTORY = 'http://inventory-service:8081/api/v1';
const PRODUCTS = Number(__ENV.PRODUCTS || 100000);
const CUSTOMERS = Number(__ENV.CUSTOMERS || 200000);
const WORDS = ['walnut stylus', 'keybord', 'ergonomic mouse', 'usb hub', 'bamboo desk lamp', 'BIG-0004242', 'titanium tripod'];

export const options = {
  scenarios: {
    mixed: {
      executor: 'ramping-vus',
      startVUs: 1,
      stages: [
        { duration: '10s', target: Number(__ENV.VUS || 30) },
        { duration: __ENV.HOLD || '50s', target: Number(__ENV.VUS || 30) },
      ],
      gracefulRampDown: '5s',
    },
  },
  thresholds: Object.assign(
    { checks: ['rate>0.99'] },
    // Listing each name here makes k6 report its percentiles separately.
    ...['customer orders', 'orders page', 'dashboard', 'search', 'product', 'recommendations', 'place order'].map((name) => ({
      [`http_req_duration{name:${name}}`]: ['max>=0'],
    })),
  ),
  summaryTrendStats: ['count', 'med', 'p(95)', 'p(99)', 'max'],
};

// The same skew as the seeded data: low numbers are the popular ones.
const skewed = (n) => Math.floor(n * Math.random() ** 3);
const sku = () => `BIG-${String(1 + skewed(PRODUCTS)).padStart(7, '0')}`;
const get = (name, url) => check(http.get(url, { tags: { name } }), { [`${name} is 200`]: (r) => r.status === 200 });

// Fill the services' caches first, as a running system would have them. Not part of the results.
export function setup() {
  http.get(`${ORDERS}/recommendations?limit=4`, { timeout: '120s', tags: { name: 'warm-up' } });
}

export default function () {
  const dice = Math.random();
  if (dice < 0.25) get('customer orders', `${ORDERS}/orders/page?customerId=cust-${skewed(CUSTOMERS)}&limit=20`);
  else if (dice < 0.4) {
    const first = http.get(`${ORDERS}/orders/page?status=SHIPPED&limit=20`, { tags: { name: 'orders page' } });
    check(first, { 'orders page is 200': (r) => r.status === 200 });
    get('orders page', `${ORDERS}/orders/page?status=SHIPPED&limit=20&cursor=${first.json('nextCursor')}`);
  } else if (dice < 0.45) get('dashboard', `${ORDERS}/orders/dashboard?days=30`);
  else if (dice < 0.65) get('search', `${INVENTORY}/inventory/search?q=${encodeURIComponent(WORDS[Math.floor(Math.random() * WORDS.length)])}`);
  else if (dice < 0.85) get('product', `${INVENTORY}/inventory/${sku()}`);
  else if (dice < 0.9) get('recommendations', `${ORDERS}/recommendations?sku=${sku()}&limit=4`);
  else {
    const body = JSON.stringify({ customerId: `load-${__VU}`, lines: [{ sku: sku(), quantity: 1, unitPrice: 9.99 }] });
    const placed = http.post(`${ORDERS}/orders`, body, { headers: { 'Content-Type': 'application/json' }, tags: { name: 'place order' } });
    check(placed, { 'order is confirmed': (r) => r.status === 201 && r.json('status') === 'CONFIRMED' });
  }
}
