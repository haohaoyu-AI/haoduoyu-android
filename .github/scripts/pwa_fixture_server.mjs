// Loopback-only data for PWA/APK side-by-side screenshots. Runs the website's own Worker
// (haoduoyu-web at the production commit) on an ephemeral Miniflare D1 with synthetic records.
// Static files come from the APK's packaged copy (byte-identical to production, checked by CI),
// so the browser and the APK show the same front end and the same data. Every API request is
// answered as the synthetic owner. Nothing here contacts the production website.
//
// Usage: node pwa_fixture_server.mjs <haoduoyu-web checkout> <packaged pwa dir> [port]
import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
import {join, resolve} from 'node:path';
import {pathToFileURL} from 'node:url';

const [webDir, assetDir, portArg] = process.argv.slice(2);
const port = Number(portArg || 8797);
const origin = 'http://127.0.0.1:' + port;
const load = path => import(pathToFileURL(resolve(webDir, path)).href);
const {fixture} = await load('tests/harness.mjs');
const {beijingDay} = await load('src/lib/time.mjs');
const worker = (await load('dist/server/index.js')).default;

const types = {html: 'text/html; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8',
  svg: 'image/svg+xml', webmanifest: 'application/manifest+json', png: 'image/png'};
const files = new Set(['index.html', 'app.js', 'tokens.css', 'style.css', 'memos.css', 'glass.css', 'workbench.css', 'mobile.css',
  'sw-update.css', 'offline.css', 'review.css', 'favicon.svg', 'manifest.webmanifest', 'icon-192.png', 'icon-512.png']);
const accounts = ['toutiao-haoduoyu', 'zhihu-haoduoyu', 'wechat-xiaoyuer'];
const app = await fixture(null, {persist: false, origin});
const session = await app.login();
const owner = (await app.request('/api/v1/auth/me', {session})).data.id;
const environment = {DB: app.db, SITE_ORIGIN: origin, DAILY_NOTES_OWNER_ID: owner, MEMOS_OWNER_ID: owner,
  PUBLIC_BUSINESS_MODE: '1', PUBLIC_BUSINESS_USER_ID: owner, PUBLIC_BUSINESS_ACCOUNT_IDS: JSON.stringify(accounts)};
const today = beijingDay(Date.now());
const addDays = (day, n) => new Date(Date.parse(day + 'T00:00:00Z') + n * 86400000).toISOString().slice(0, 10);

async function call(method, path, body) {
  const headers = {Cookie: session.cookie, 'X-CSRF-Token': session.csrfToken, Origin: origin, Accept: 'application/json'};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await worker.fetch(new Request(origin + '/api/v1' + path,
    {method, headers, body: body === undefined ? undefined : JSON.stringify(body)}), environment);
  const text = await response.text();
  if (!response.ok) throw new Error(`${method} ${path} -> ${response.status} ${text.slice(0, 300)}`);
  return JSON.parse(text).data;
}

const seeded = {today, todos: [], future: [], notes: []};
for (const [text, done] of [['合成待办：整理本周内容复盘', false], ['合成待办：给小鱼回电话', false],
  ['合成待办：核对本月账单', true], ['合成待办：晚上散步三十分钟', false]]) {
  const id = randomUUID();
  const row = await call('POST', '/todos', {id, date: today, text});
  if (done) await call('PATCH', '/todos/' + id, {completed: true, version: row.version});
  seeded.todos.push({id, text, done});
}
for (const [text, due] of [['合成未来：更新简历作品集', addDays(today, 2)], ['合成未来：预约体检', null],
  ['合成未来：研究新相机', null]]) {
  const id = randomUUID();
  const row = await call('POST', '/unscheduled-todos', {id, text});
  if (due) {
    try { await call('PATCH', '/unscheduled-todos/' + id, {period: null, due_date: due, version: row.version}); }
    catch (error) { console.error('due date not set: ' + error.message); }
  }
  seeded.future.push({id, text, due});
}
const stamp = new Date().toISOString();
for (const [category, text] of [['life', '合成碎碎念：今天的咖啡有点苦，但是阳光很好。'], ['life', '合成碎碎念：下班路上看到一只橘猫。'],
  ['work', '合成工作记录：上午把复盘提纲理了一遍。']]) {
  const id = randomUUID();
  await app.db.prepare('INSERT INTO matrix_note_entries(user_id,id,category,date,text,version,change_seq,created_at,updated_at,deleted_at) VALUES(?,?,?,?,?,1,1,?,?,NULL)')
    .bind(owner, id, category, today, text, stamp, stamp).run();
  seeded.notes.push({id, category, text});
}

const server = createServer(async (incoming, outgoing) => {
  const url = new URL(incoming.url, origin);
  try {
    if (url.pathname === '/__fixture') {
      outgoing.writeHead(200, {'Content-Type': 'application/json', 'Cache-Control': 'no-store'});
      outgoing.end(JSON.stringify({synthetic: true, origin, ...seeded}));
      return;
    }
    if (url.pathname.startsWith('/api/')) {
      const chunks = [];
      for await (const chunk of incoming) chunks.push(chunk);
      const body = Buffer.concat(chunks);
      const headers = new Headers();
      for (const [name, value] of Object.entries(incoming.headers))
        if (!['host', 'cookie', 'origin', 'connection', 'content-length'].includes(name)) headers.set(name, String(value));
      headers.set('Cookie', session.cookie);
      if (!['GET', 'HEAD'].includes(incoming.method)) headers.set('Origin', origin);
      const result = await worker.fetch(new Request(origin + url.pathname + url.search, {method: incoming.method, headers,
        ...(['GET', 'HEAD'].includes(incoming.method) || !body.length ? {} : {body})}), environment);
      const out = {};
      for (const [name, value] of result.headers) if (!['set-cookie', 'content-encoding', 'content-length'].includes(name)) out[name] = value;
      outgoing.writeHead(result.status, out);
      outgoing.end(Buffer.from(await result.arrayBuffer()));
      return;
    }
    const name = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
    if (incoming.method === 'GET' && files.has(name)) {
      outgoing.writeHead(200, {'Content-Type': types[name.split('.').pop()], 'Cache-Control': 'no-cache'});
      outgoing.end(await readFile(join(assetDir, name)));
      return;
    }
    outgoing.writeHead(404, {'Content-Type': 'text/plain'});
    outgoing.end('Not found');
  } catch (error) {
    console.error(error);
    outgoing.writeHead(500, {'Content-Type': 'application/json'});
    outgoing.end(JSON.stringify({error: {code: 'SYNTHETIC_FIXTURE_ERROR', message: 'Synthetic fixture request failed'}}));
  }
});
// The emulator reaches the runner's loopback as 10.0.2.2.
await new Promise(done => server.listen(port, '127.0.0.1', done));
console.log('synthetic fixture ready ' + origin + ' ' + JSON.stringify(seeded));
async function close() { server.close(); await app.mf.dispose(); process.exit(0); }
process.on('SIGTERM', close);
process.on('SIGINT', close);
