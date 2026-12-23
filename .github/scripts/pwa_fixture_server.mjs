// Loopback-only data for PWA/APK side-by-side screenshots. Runs the website's own Worker
// (haoduoyu-web at the production commit) on an ephemeral Miniflare D1 with synthetic records,
// in the site's public-workspace mode like production. Records come from .github/pwa-parity/dataset.json,
// the dataset the independent PWA baseline (branch claude/pwa-visual-baseline, 90c63fa) also uses,
// written at the same Beijing clock times. Static files come from the website checkout
// (byte-identical to production, checked by CI), so the browser and the APK show the same front end
// and the same data. They go out with the Content-Security-Policy the Worker sends with its own pages,
// which makes a browser drop inline styles and scripts as it does on the website. Nothing here contacts
// the production website.
//
// Usage: node pwa_fixture_server.mjs <haoduoyu-web checkout> <web public dir> <dataset.json> [port]
import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
import {createHash, randomUUID} from 'node:crypto';
import {join, resolve} from 'node:path';
import {pathToFileURL} from 'node:url';

const [webDir, assetDir, datasetPath, portArg] = process.argv.slice(2);
const port = Number(portArg || 8797);
const origin = 'http://127.0.0.1:' + port;
const load = path => import(pathToFileURL(resolve(webDir, path)).href);

// Seeding sets the Worker clock to each record's Beijing time, then returns to real time.
const NativeDate = Date;
let offset = 0;
globalThis.Date = class extends NativeDate {
  constructor(...args) { super(...(args.length ? args : [NativeDate.now() + offset])); }
  static now() { return NativeDate.now() + offset; }
};

const {fixture} = await load('tests/harness.mjs');
const {beijingDay, shift} = await load('src/lib/time.mjs');
const worker = (await load('dist/server/index.js')).default;
const dataset = JSON.parse(await readFile(datasetPath, 'utf8'));

const types = {html: 'text/html; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8',
  svg: 'image/svg+xml', webmanifest: 'application/manifest+json', png: 'image/png'};
const files = new Set(['index.html', 'app.js', 'tokens.css', 'style.css', 'memos.css', 'glass.css', 'workbench.css', 'mobile.css',
  'sw.js', 'skin-init.js', 'sw-update.css', 'offline.css', 'review.css', 'favicon.svg', 'manifest.webmanifest', 'icon-192.png', 'icon-512.png',
  'native-record-pcm.js']);
const app = await fixture(null, {persist: false, origin});
const session = await app.login();
const owner = (await app.request('/api/v1/auth/me', {session})).data.id;
const environment = {DB: app.db, SITE_ORIGIN: origin, DAILY_NOTES_OWNER_ID: owner, MEMOS_OWNER_ID: owner,
  PUBLIC_BUSINESS_MODE: '1', PUBLIC_BUSINESS_USER_ID: owner, PUBLIC_BUSINESS_ACCOUNT_IDS: '[]'};
// Voice walkthrough only (VOICE_WALKTHROUGH=1): the site's own /speech/realtime handler runs unchanged, and its two
// OpenAI requests (client_secrets, then calls) are answered here. POST /__speech?mode=fail makes OpenAI refuse the
// session description, as a stand-in for any handshake failure; &transcript= sets what the whole recording "says".
// Nothing leaves the runner.
const lecture = process.env.LECTURE_WALKTHROUGH === '1';
let slowFlag = false, lastDelayedCheck = 0, createFault = '';
if (lecture) {
  environment.RECORDING_LIBRARY = '1';
  environment.RECORDING_AUDIO = app.db;
  environment.RECORDING_FREE_AI = {run: async model => model.includes('whisper')
    ? {text: '今天我们从一杯咖啡的价格，来理解需求变化和市场供给之间的关系。'}
    : {response: JSON.stringify({title:'供给与需求',one_line:'从咖啡的价格理解市场供需。',points:['价格会影响购买意愿。'],
      outline:[{at:'00:00',text:'咖啡价格与需求'}]})}};
}
const walkthrough = process.env.VOICE_WALKTHROUGH === '1';
const voice = {mode: 'ok', calls: [], transcript: '明早八点去取快递'};
if (walkthrough) {
  environment.OPENAI_API_KEY = 'synthetic-walkthrough-placeholder';
  environment.SPEECH_FETCH = async (url, init = {}) => {
    const step = url.endsWith('/client_secrets') ? 'secret' : url.endsWith('/calls') ? 'call' : 'other';
    let session = null;
    if (step === 'secret') try { session = JSON.parse(init.body).session; } catch { /* recorded as null */ }
    voice.calls.push({step, mode: voice.mode, session, contentType: init.headers?.['Content-Type'] ?? null,
      bearer: /^Bearer ek_synthetic/.test(init.headers?.Authorization || '') ? 'temporary key' : 'server key', at: NativeDate.now()});
    if (step === 'secret' && voice.mode === 'fail')
      return Response.json({error: {type: 'invalid_request_error', code: 'synthetic_refusal', message: 'synthetic'}}, {status: 400});
    if (step === 'secret') return Response.json({value: 'ek_synthetic_walkthrough', expires_at: Math.floor(NativeDate.now() / 1000) + 60});
    if (step === 'call') return new Response('v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=synthetic\r\nt=0 0\r\n',
      {status: 201, headers: {'Content-Type': 'application/sdp'}});
    return new Response('', {status: 404});
  };
}

async function send(method, path, body) {
  const response = await worker.fetch(new Request(origin + path, {method,
    headers: {'Content-Type': 'application/json', Origin: origin, 'X-Public-Business': '1'},
    body: JSON.stringify(body)}), environment);
  const text = await response.text();
  if (!response.ok) throw new Error(method + ' ' + path + ' ' + response.status + ' ' + text.slice(0, 300));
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
const adjusted = [];
function at(date, time, label) {
  const stamp = NativeDate.parse(date + 'T' + time + ':00+08:00');
  if (stamp > NativeDate.now()) adjusted.push(label + ' (ahead of clock)');
  offset = stamp - NativeDate.now();
}
const seeded = {day, todos: [], future: [], notes: [], adjusted};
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

const calls = [];
// Deterministic readings for the two device-entered sentences. Successful writes
// still go through the website Worker and its real isolated database.
const tomorrow = shift(day, 1);
const readings = new Map([
  ['明天买牛奶', {when:'day', date:tomorrow, text:'买牛奶'}],
  ['下周修雨伞', {when:'next_week', period:periodFor('next_week'), text:'修雨伞'}],
  ['下周还图书', {when:'next_week', period:periodFor('next_week'), text:'还图书'}],
  ['下周取干洗', {when:'next_week', period:periodFor('next_week'), text:'取干洗'}],
  ['下周取快递', {when:'next_week', period:periodFor('next_week'), text:'取快递'}],
]);
function draftResponse(method, path, payload) {
  if (method === 'POST' && path === '/api/v1/todo-parse' && readings.has(payload.text)) {
    return Response.json({data:{needs_model:true, kind:'once', ...readings.get(payload.text)}});
  }
  return null;
}
// Fault only the first period PATCH for these two synthetic rows. A held
// request never commits, even when its client process dies before the reply.
const firstPatch = new Map(), interrupted = {};
let release, holdSuccessfulPath;
async function periodFault(method, path, payload) {
  if (method === 'POST' && path === '/api/v1/unscheduled-todos' && ['还图书', '取干洗', '修雨伞'].includes(payload.text))
    firstPatch.set(path + '/' + payload.id + '/period', payload.text);
  if (method !== 'PATCH' || !firstPatch.has(path)) return null;
  const title = firstPatch.get(path);
  firstPatch.delete(path);
  if (title === '修雨伞') { holdSuccessfulPath = path; return null; }
  interrupted[title] = {path, period:payload.period, state:title === '还图书' ? 'held' : 'rejected'};
  if (title === '还图书') await new Promise(resolve => { release = resolve; });
  return Response.json({error:{code:'SYNTHETIC_PERIOD_FAILURE', message:'合成周次未保存'}}, {status:400});
}
// Only the widget job injects synthetic sessions only at loopback.
// No test credential is sent to the device or its logs.
let syntheticSession;
const recordingScope = createHash('sha256').update('recording-owner:' + owner).digest('hex');
const loginTest = process.env.WIDGET_LOGIN_TEST === '1';
if (loginTest) {
  // Synthetic D1 only. Do not provide external service credentials.
  environment.RECORDING_LIBRARY = '1';
  environment.RECORDING_AUDIO = app.db;
  environment.ANDROID_LONG_RECORDING = '1';
}
let rejectNextVoiceNote = false;
let focusSummaryGate, scopeGate;
let staticRoot = loginTest && process.env.PREVIOUS_ASSETS || assetDir;
// Static files are read from disk and never pass through the Worker. Ask it once for its policy.
const policy = (await worker.fetch(new Request(origin + '/'), environment)).headers.get('Content-Security-Policy');
if (!policy) throw new Error('The website Worker sent no Content-Security-Policy');
const server = createServer(async (incoming, outgoing) => {
  const url = new URL(incoming.url, origin);
  try {
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__notes_scope') {
      const count = scopeGate?.count || 0;
      if (url.searchParams.has('hold')) {
        scopeGate = {...Promise.withResolvers(), count:0};
      } else if (url.searchParams.has('release')) {
        scopeGate?.resolve();
        scopeGate = undefined;
      }
      outgoing.end(JSON.stringify({count}));
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__focus_summary') {
      const count = focusSummaryGate?.count || 0;
      if (url.searchParams.has('hold')) {
        focusSummaryGate = {...Promise.withResolvers(), count:0};
      } else if (url.searchParams.has('release')) {
        focusSummaryGate?.resolve();
        focusSummaryGate = undefined;
      }
      outgoing.end(JSON.stringify({count}));
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__upgrade_shell') {
      staticRoot = assetDir;
      outgoing.writeHead(204);
      outgoing.end();
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__fail_voice_note') {
      rejectNextVoiceNote = true;
      outgoing.writeHead(204);
      outgoing.end();
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__widget_public') {
      syntheticSession = undefined;
      delete environment.LOGIN_REQUIRED;
      delete environment.DIARY_PAGE;
      outgoing.writeHead(204);
      outgoing.end();
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__widget_login') {
      syntheticSession = await app.login();
      environment.LOGIN_REQUIRED = '1';
      environment.DIARY_PAGE = '1';
      outgoing.writeHead(204);
      outgoing.end();
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__disconnect') {
      outgoing.writeHead(204, {Connection: 'close'});
      outgoing.end(() => server.closeAllConnections());
      return;
    }
    if (loginTest && incoming.method === 'POST' && url.pathname === '/__widget_expire') {
      await app.db.prepare('UPDATE matrix_sessions SET expires_at=? WHERE user_id=?')
        .bind('2000-01-01T00:00:00.000Z',owner).run();
      outgoing.writeHead(204);
      outgoing.end();
      return;
    }
    if (url.pathname === '/__app_info') {
      // Earliest page script, on a dedicated probe so production assets remain byte-identical.
      outgoing.writeHead(200, {'Content-Type':'text/html; charset=utf-8', 'Cache-Control':'no-store'});
      outgoing.end(`<!doctype html><html><head><script>
        const initial = window.HaoduoyuApp;
        function record(atStart) {
          const meta = window.HaoduoyuApp;
          if (!meta) return;
          Reflect.set(meta, 'version', 'modified');
          Reflect.set(window, 'HaoduoyuApp', {});
          window.probeResult = {atStart, version:meta.version, buildTime:meta.buildTime,
            emptyTextQueue:Array.isArray(window.__haoduoyuTextPending) && window.__haoduoyuTextPending.length === 0,
            frozen:Object.isFrozen(meta), protected:!Object.getOwnPropertyDescriptor(window,'HaoduoyuApp').configurable &&
            window.HaoduoyuApp === meta && meta.version !== 'modified'};
        }
        record(Boolean(initial));
        window.addEventListener('haoduoyu-app-ready', () => record(false));
      </script></head><body></body></html>`);
      return;
    }
    if (url.pathname === '/__fixture') {
      outgoing.writeHead(200, {'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store'});
      outgoing.end(JSON.stringify({synthetic: true, origin, ...seeded}));
      return;
    }
    if (url.pathname === '/__period') {
      if (incoming.method === 'POST') release?.();
      outgoing.writeHead(200, {'Content-Type':'application/json', 'Cache-Control':'no-store'});
      outgoing.end(JSON.stringify(interrupted));
      return;
    }
    if (lecture && url.pathname === '/__create-fault' && incoming.method === 'POST') {
      createFault = url.searchParams.get('once');
      outgoing.end(JSON.stringify(createFault));
      return;
    }
    if (lecture && url.pathname === '/__lecture-signal') {
      if (incoming.method === 'POST') {
        slowFlag = url.searchParams.get('slow') === '1';
        lastDelayedCheck = 0;
      }
      outgoing.end(JSON.stringify({slowFlag, elapsed: lastDelayedCheck ? NativeDate.now() - lastDelayedCheck : 0}));
      return;
    }
    if (lecture && url.pathname === '/__lecture' && incoming.method === 'POST') {
      environment.RECORDING_AI_HARD_FREE = url.searchParams.get('enabled') === '0' ? '0' : '1';
      outgoing.end('true');
      return;
    }
    if (url.pathname === '/__speech' && walkthrough) {
      if (incoming.method === 'POST' && ['ok', 'fail'].includes(url.searchParams.get('mode'))) voice.mode = url.searchParams.get('mode');
      if (incoming.method === 'POST' && url.searchParams.get('transcript')) voice.transcript = url.searchParams.get('transcript').slice(0, 200);
      outgoing.writeHead(200, {'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store'});
      outgoing.end(JSON.stringify(voice));
      return;
    }
    if (url.pathname === '/__calls') {
      outgoing.writeHead(200, {'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store'});
      outgoing.end(JSON.stringify(calls));
      return;
    }
    if (url.pathname.startsWith('/api/')) {
      const chunks = [];
      for await (const chunk of incoming) chunks.push(chunk);
      const body = Buffer.concat(chunks);
      const headers = new Headers();
      for (const [name, value] of Object.entries(incoming.headers))
        if (!['host', 'origin', 'connection', 'content-length'].includes(name)) headers.set(name, String(value));
      if (syntheticSession) headers.set('Cookie',syntheticSession.cookie);
      if (incoming.headers.origin) headers.set('Origin', incoming.headers.origin);
      if (lecture && slowFlag && url.pathname === '/api/v1/recordings/enabled') {
        lastDelayedCheck = NativeDate.now();
        await new Promise(resolve => setTimeout(resolve, 12000));
      }
      const payload = body.length && headers.get('content-type')?.includes('application/json') ? JSON.parse(body) : {};
      const speech = url.pathname === '/api/v1/speech/transcribe' && incoming.method === 'POST';
      const sameOwner = headers.get('X-Recording-Owner') === recordingScope;
      const speechReply = speech && loginTest && !sameOwner
        ? Response.json({error:{code:'RECORDING_OWNER_CHANGED'}}, {status:403})
        : speech && body.length > 32 && headers.get('content-type')?.startsWith('audio/')
        ? Response.json({data:{text:walkthrough ? voice.transcript : '合成语音'}}) : null;
      const fault = lecture && incoming.method === 'POST' && url.pathname === '/api/v1/recordings' ? createFault : '';
      if (fault) createFault = '';
      const refused = fault === 'reject' ? Response.json({error:{code:'VALIDATION_ERROR'}}, {status:422}) : null;
      const noteFault = loginTest && incoming.method === 'PUT' && url.pathname.startsWith('/api/v1/note-entries/')
        && (headers.get('X-Fixture-Save') === 'fail' || (rejectNextVoiceNote && payload.text === '合成语音')) ? Response.json({error:{code:'SYNTHETIC_FAILURE'}}, {status:503}) : null;
      if (noteFault) rejectNextVoiceNote = false;
      const result = noteFault ?? refused ?? speechReply ?? draftResponse(incoming.method, url.pathname, payload)
        ?? await periodFault(incoming.method, url.pathname, payload) ?? await worker.fetch(
        new Request(url, {method: incoming.method, headers,
          ...(['GET', 'HEAD'].includes(incoming.method) || !body.length ? {} : {body})}), environment);
      calls.push({method: incoming.method, path: url.pathname + url.search, status: result.status,
        agent: incoming.headers['x-haoduoyu-shell'] === 'apk' || /; wv\)/.test(incoming.headers['user-agent'] || '') ? 'apk' : 'browser',
        publicWrite: headers.get('X-Public-Business') === '1', origin: headers.get('Origin'),
        ...(loginTest && url.pathname === '/api/v1/recordings/enabled' ? {
          androidGrant: headers.get('X-Recording-Client') === 'android-v1',
          publicWorkspace: !syntheticSession && environment.LOGIN_REQUIRED !== '1',
          unauthorized: result.status === 401 && (await result.clone().json()).error?.code === 'UNAUTHORIZED'
        } : {}),
        ...(fault ? {fault} : {}),
        text: payload.text, id:payload.id, date:payload.date, period:payload.period,
        ...(speech ? {sameOwner, audioBytes:body.length, mime:headers.get('content-type')} : {}),
        ...(loginTest && url.pathname.startsWith('/api/v1/recordings/') && ['POST','PUT'].includes(incoming.method)
          ? {sameOwner, prefer:headers.get('Prefer'), sha256:createHash('sha256').update(body).digest('hex')} : {}),
        completed: payload.completed, fields: Object.keys(payload).sort(),
        at: NativeDate.now()});
      // The real Worker committed the row. Lose only its response, once.
      if (fault === 'lose' && result.ok) { outgoing.destroy(); return; }
      if (url.pathname === holdSuccessfulPath && incoming.method === 'PATCH' && result.ok) {
        holdSuccessfulPath = null;
        interrupted['修雨伞'] = {path:url.pathname, period:payload.period, state:'committed'};
        await new Promise(resolve => { release = resolve; });
      }
      if (scopeGate && url.pathname === '/api/v1/workbench-snapshot/scope' && result.ok) {
        scopeGate.count++;
        await scopeGate.promise;
      }
      if (focusSummaryGate && url.pathname === '/api/v1/focus/summary' && result.ok) {
        focusSummaryGate.count++;
        await focusSummaryGate.promise;
      }
      const out = {};
      for (const [name, value] of result.headers) if (!['content-encoding', 'content-length'].includes(name)) out[name] = value;
      outgoing.writeHead(result.status, out);
      outgoing.end(Buffer.from(await result.arrayBuffer()));
      return;
    }
    const name = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
    if (incoming.method === 'GET' && files.has(name)) {
      outgoing.writeHead(200, {'Content-Type': types[name.split('.').pop()], 'Cache-Control': 'no-cache',
        'Content-Security-Policy': policy});
      outgoing.end(await readFile(join(staticRoot, name)));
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
