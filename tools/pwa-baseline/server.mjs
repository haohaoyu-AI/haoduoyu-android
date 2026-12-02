// Synthetic loopback fixture for the Android visual baseline.
// CI copies this file into a checkout of the deployed website commit (tests/ only, never committed there).
// It serves that commit's real frontend, service worker and Worker against a temporary D1 database.
// Nothing here contacts production; every record comes from tools/pwa-baseline/dataset.json.
import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
import {fixture} from './harness.mjs';
import {frontendBundle} from '../scripts/frontend-build.mjs';
import {buildServiceWorkerAssets, shellAssetPaths} from '../scripts/service-worker-build.mjs';
import worker from '../dist/server/index.js';
import {beijingDay, shift} from '../src/lib/time.mjs';

// Seeding sets the Worker clock to each record's Beijing time, then returns to real time.
const NativeDate = Date;
let offset = 0;
globalThis.Date = class extends NativeDate {
  constructor(...args) { super(...(args.length ? args : [NativeDate.now() + offset])); }
  static now() { return NativeDate.now() + offset; }
};

const dataset = JSON.parse(await readFile(process.env.BASELINE_DATASET, 'utf8'));
const root = new URL('../', import.meta.url), paths = [...shellAssetPaths.filter(path => path !== '/'), '/offline.css'];
const assets = {};
for (const path of paths) assets[path] = path === '/app.js' ? await frontendBundle(root.pathname) :
  await readFile(new URL('public' + path, root), 'utf8');
const shell = buildServiceWorkerAssets({indexHtml: await readFile(new URL('public/index.html', root), 'utf8'),
  swSource: await readFile(new URL('public/sw.js', root), 'utf8'), assets});
const shellVersion = (shell.indexHtml.match(/haoduoyu-shell-version" content="([0-9a-f]+)"/) || [])[1] || null;
const committedVersion = ((await readFile(new URL('public/index.html', root), 'utf8'))
  .match(/haoduoyu-shell-version" content="([0-9a-f]+)"/) || [])[1] || null;

let environment;
const calls = [], adjusted = [];
const server = createServer(async (incoming, outgoing) => {
  try {
    const url = new URL(incoming.url, 'http://localhost');
    if (url.pathname === '/__baseline/info') {
      outgoing.writeHead(200, {'Content-Type': 'application/json; charset=utf-8'});
      outgoing.end(JSON.stringify({synthetic: true, day, shellVersion, committedVersion, adjusted, seeded})); return;
    }
    if (url.pathname === '/__baseline/calls') {
      outgoing.writeHead(200, {'Content-Type': 'application/json; charset=utf-8'}); outgoing.end(JSON.stringify(calls)); return;
    }
    if (url.pathname === '/__baseline/seed-extra') {
      const count = Math.min(40, Number(url.searchParams.get('count') || 0));
      for (let i = 1; i <= count; i++) await send('POST', '/api/v1/todos', {id: randomUUID(), date: day, text: '用于滚动的合成待办 ' + i});
      outgoing.writeHead(200, {'Content-Type': 'application/json'}); outgoing.end(JSON.stringify({added: count})); return;
    }
    if (url.pathname.startsWith('/api/v1/')) {
      const chunks = []; for await (const chunk of incoming) chunks.push(chunk);
      const body = Buffer.concat(chunks), row = {path: url.pathname, method: incoming.method, at: NativeDate.now()};
      if (body.length) try { const value = JSON.parse(body.toString()); if (typeof value.text === 'string') row.text = value.text; } catch {}
      calls.push(row);
      const response = await worker.fetch(new Request(environment.SITE_ORIGIN + incoming.url, {method: incoming.method,
        headers: incoming.headers, ...(body.length ? {body} : {})}), environment);
      row.status = response.status;
      outgoing.writeHead(response.status, Object.fromEntries(response.headers));
      outgoing.end(Buffer.from(await response.arrayBuffer())); return;
    }
    const data = url.pathname === '/' ? shell.indexHtml : url.pathname === '/sw.js' ? shell.swSource : assets[url.pathname];
    const type = url.pathname.endsWith('.js') ? 'text/javascript' : url.pathname.endsWith('.css') ? 'text/css' :
      url.pathname.endsWith('.svg') ? 'image/svg+xml' : url.pathname.endsWith('.webmanifest') ? 'application/manifest+json' : 'text/html';
    outgoing.writeHead(data === undefined ? 404 : 200, {'Content-Type': type + '; charset=utf-8',
      'Cache-Control': 'no-store', 'Service-Worker-Allowed': '/'});
    outgoing.end(data ?? 'Synthetic fixture: not found');
  } catch (error) {
    outgoing.writeHead(500, {'Content-Type': 'application/json'});
    outgoing.end(JSON.stringify({error: {message: error.message}}));
  }
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const origin = 'http://127.0.0.1:' + server.address().port;
const app = await fixture(null, {persist: false, origin});
const session = await app.login(), owner = (await app.request('/api/v1/auth/me', {session})).data.id;
environment = {DB: app.db, SITE_ORIGIN: origin, DAILY_NOTES_OWNER_ID: owner, MEMOS_OWNER_ID: owner,
  PUBLIC_BUSINESS_MODE: '1', PUBLIC_BUSINESS_USER_ID: owner, PUBLIC_BUSINESS_ACCOUNT_IDS: '[]'};

async function send(method, path, body) {
  const response = await worker.fetch(new Request(origin + path, {method,
    headers: {'Content-Type': 'application/json', Origin: origin, 'X-Public-Business': '1'},
    body: JSON.stringify(body)}), environment);
  const text = await response.text();
  if (!response.ok) throw new Error(method + ' ' + path + ' ' + response.status + ' ' + text);
  return text ? JSON.parse(text) : null;
}

const day = beijingDay(NativeDate.now());
const isoWeek = value => {
  const date = new NativeDate(value + 'T00:00:00Z'), weekday = date.getUTCDay() || 7;
  date.setUTCDate(date.getUTCDate() + 4 - weekday);
  const start = new NativeDate(NativeDate.UTC(date.getUTCFullYear(), 0, 1));
  return date.getUTCFullYear() + '-W' + String(Math.ceil(((date - start) / 86400000 + 1) / 7)).padStart(2, '0');
};
const periodFor = name => name === 'this_week' ? isoWeek(day) : name === 'next_week' ? isoWeek(shift(day, 7)) :
  name === 'this_month' ? day.slice(0, 7) : name === 'next_month' ?
    new NativeDate(NativeDate.UTC(+day.slice(0, 4), +day.slice(5, 7), 1)).toISOString().slice(0, 7) : null;
// Each record is written at its Beijing clock time; a time still ahead of now is moved to just before now.
let fallback = 0;
function at(date, time, label) {
  let stamp = NativeDate.parse(date + 'T' + time + ':00+08:00');
  if (stamp > NativeDate.now() - 60000) { stamp = NativeDate.now() - (20 - fallback++) * 60000; adjusted.push(label); }
  offset = stamp - NativeDate.now();
}
const seeded = {todos: [], future: [], notes: []};
const yesterday = shift(day, -1);
for (const note of dataset.notes_yesterday) {
  at(yesterday, note.at, note.text);
  await send('PUT', '/api/v1/note-entries/' + randomUUID(), {category: note.category, date: yesterday, text: note.text, version: 0, save_id: randomUUID()});
}
for (const todo of dataset.todos_today) {
  at(day, todo.at, todo.text);
  const id = randomUUID();
  await send('POST', '/api/v1/todos', {id, date: day, text: todo.text});
  if (todo.completed) await send('PATCH', '/api/v1/todos/' + id, {completed: true, version: 1});
  seeded.todos.push({id, text: todo.text, completed: Boolean(todo.completed)});
}
for (const item of dataset.future) {
  at(day, item.at, item.text);
  const id = randomUUID();
  await send('POST', '/api/v1/unscheduled-todos', {id, text: item.text});
  const period = item.period ? periodFor(item.period) : null, due = item.due_in_days ? shift(day, item.due_in_days) : null;
  if (period || due) await send('PATCH', '/api/v1/unscheduled-todos/' + id + '/period', {period, version: 1, ...(due ? {due_date: due} : {})});
  seeded.future.push({id, text: item.text, period, due_date: due});
}
for (const note of dataset.notes_today) {
  at(day, note.at, note.text);
  const id = randomUUID();
  await send('PUT', '/api/v1/note-entries/' + id, {category: note.category, date: day, text: note.text, version: 0, save_id: randomUUID()});
  seeded.notes.push({id, text: note.text, category: note.category});
}
offset = 0;
console.log(origin);
for (const signal of ['SIGTERM', 'SIGINT']) process.once(signal, async () => {
  server.closeAllConnections(); server.close(); await app.mf.dispose(); process.exit(0);
});
