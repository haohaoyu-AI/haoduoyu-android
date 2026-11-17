import assert from 'node:assert/strict';
import {execFile} from 'node:child_process';
import {createHash, randomUUID} from 'node:crypto';
import {mkdtemp, mkdir, readFile, realpath, rm, writeFile} from 'node:fs/promises';
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {tmpdir} from 'node:os';
import {basename, delimiter, dirname, isAbsolute, join, relative, resolve} from 'node:path';
import {promisify} from 'node:util';
import {fileURLToPath, pathToFileURL} from 'node:url';

// Test-only integration. No Android app, source configuration or production data is modified.
// The Java production identity constant is used only by the in-process Worker dispatch.
const DEFAULT_SERVER = String.raw`C:\Users\Thinkpad\Documents\Codex\2026-11-03\task-2\safe-notes-release`;
const LOGICAL_ORIGIN = 'https://haoduoyu.xyz';
const verificationRoot = dirname(fileURLToPath(import.meta.url));
const workspace = resolve(verificationRoot, '..', '..');
const sourceRoot = join(workspace, 'native-app', 'android', 'app', 'src', 'main', 'java', 'xyz', 'haoduoyu', 'personal', 'offline');
const toolsRoot = resolve(process.env.HAODUOYU_ANDROID_TOOLS || join(workspace, 'tools-portable'));
const jdk = join(process.env.JAVA_HOME || join(toolsRoot, 'jdk', 'jdk-17.0.20.1+1'), 'bin');
const executableSuffix = process.platform === 'win32' ? '.exe' : '';
const jsonJar = join(toolsRoot, 'domain-deps', 'json-20240303.jar');
const nativeNames = ['ApiClient.java','JsonUtil.java','LocalRepository.java','SyncEngine.java','NoteLabelsProtocol.java','LabelRepository.java','LabelSyncEngine.java'];
const args = process.argv.slice(2);
assert.ok(args.length <= 1 && !args[0]?.startsWith('--'), 'Usage: node native-worker-integration.mjs [local-server-root]');
assert.ok(!args[0] || !/^[a-z]+:\/\//i.test(args[0]), 'Server root must be a local directory');
const serverRoot = await realpath(resolve(args[0] || DEFAULT_SERVER));
const runtime = JSON.parse(await readFile(join(serverRoot, 'runtime.json'), 'utf8'));
const workerPath = join(serverRoot, 'dist', 'server', 'index.js');
const workerBytes = await readFile(workerPath);
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
const requireFromServer = createRequire(join(serverRoot, 'package.json'));
const {Miniflare} = requireFromServer('miniflare');
const {applyLocalSchemaMigrations} = await import(pathToFileURL(join(serverRoot, 'scripts', 'migration-contract.mjs')).href);
const runFile = promisify(execFile);
const startedAt = new Date();
const tempParent = await realpath(tmpdir());
const tempRoot = await mkdtemp(join(tempParent, 'haoduoyu-native-worker-integration-'));
const results = [];
const sourceHashes = [];
let stage = 'compile-current-native-core';
let failure;
let allFixturesDisposed = true;
let totalOutboundAttempts = 0;

async function runCase(name, classes) {
  const fixtureRoot = join(tempRoot, name);
  await mkdir(fixtureRoot);
  const stateDirectory = join(fixtureRoot, 'java-state');
  await mkdir(stateDirectory);
  const owner = randomUUID();
  let mf, bridge;
  let outboundAttempts = 0;
  let httpRequests = 0;
  let businessWrites = 0;
  const routeCounts = {};
  const before = Date.now();
  try {
    mf = new Miniflare({
      modules: true, cf: false, rootPath: fixtureRoot, scriptPath: workerPath,
      modulesRoot: dirname(workerPath), compatibilityDate: runtime.compatibility_date,
      compatibilityFlags: runtime.compatibility_flags, d1Databases: ['DB'],
      d1Persist: join(fixtureRoot, 'd1'), host: '127.0.0.1', port: 0,
      bindings: {
        SITE_ORIGIN: LOGICAL_ORIGIN, PUBLIC_BUSINESS_MODE: '1', PUBLIC_BUSINESS_USER_ID: owner,
        PUBLIC_BUSINESS_ACCOUNT_IDS: '[]', DAILY_NOTES_OWNER_ID: owner, MEMOS_OWNER_ID: owner
      },
      outboundService: () => {
        outboundAttempts++;
        return new Response('External requests disabled by the native integration fixture', {status: 502});
      }
    });
    const db = await mf.getD1Database('DB');
    await applyLocalSchemaMigrations(db);
    await db.prepare('INSERT INTO matrix_users(id,username,password_hash,created_at) VALUES(?,?,?,?)')
      .bind(owner, 'synthetic-native-integration-owner', 'SYNTHETIC-NOT-A-LOGIN-HASH', new Date().toISOString()).run();
    await db.prepare('INSERT INTO matrix_control(id,initialized,revision) VALUES(1,1,0) ON CONFLICT(id) DO UPDATE SET initialized=1,revision=0').run();

    bridge = createServer(async (request, response) => {
      try {
        assert.equal(request.socket.remoteAddress, '127.0.0.1', 'Only a local test client may reach the bridge');
        const path = request.url || '';
        assert.ok(path.startsWith('/api/v1/') && !/[\\\r\n#]/.test(path) && !path.includes('/../'));
        assert.equal(request.headers.authorization, undefined, 'Test bridge may not receive credentials');
        assert.equal(request.headers.cookie, undefined, 'Test bridge may not receive a user session');
        const url = new URL(path, LOGICAL_ORIGIN);
        assert.equal(url.origin, LOGICAL_ORIGIN);
        const allowed = /^\/api\/v1\/(?:auth\/me|workbench-snapshot(?:\/index)?|articles|todos(?:\/[a-f0-9-]{36}(?:\/restore)?)?|unscheduled-todos(?:\/[a-f0-9-]{36}(?:\/(?:restore|move|complete-today))?)?|note-entries\/(?:labels|[a-f0-9-]{36}(?:\/restore)?|operations\/[a-f0-9-]{36})|memos\/(?:groups\/[a-f0-9-]{36}(?:\/restore)?|notes\/[a-f0-9-]{36}(?:\/restore)?|operations\/[a-f0-9-]{36}))$/;
        assert.match(url.pathname, allowed, 'Only the reviewed core API paths are dispatched');
        const method = request.method || 'GET';
        assert.ok(['GET', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(method));
        const headers = new Headers({Accept: 'application/json'});
        const writing = !['GET', 'HEAD'].includes(method);
        for(const [name,expected] of [['x-note-labels-version','3'],['x-note-labels-archive','1']])if(request.headers[name]!==undefined){assert.equal(request.headers[name],expected);headers.set(name,expected);}
        if (writing) {
          assert.equal(request.headers.origin, LOGICAL_ORIGIN);
          assert.equal(request.headers['x-public-business'], '1');
          headers.set('Origin', LOGICAL_ORIGIN);
          headers.set('X-Public-Business', '1');
          headers.set('Content-Type', 'application/json; charset=utf-8');
          businessWrites++;
        }
        const chunks = [];
        let size = 0;
        for await (const chunk of request) {
          size += chunk.length;
          assert.ok(size <= 262144, 'Synthetic bridge body exceeded the existing request budget');
          chunks.push(chunk);
        }
        httpRequests++;
        const route = url.pathname.replace(/[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}/g, ':uuid');
        routeCounts[method + ' ' + route] = (routeCounts[method + ' ' + route] || 0) + 1;
        // dispatchFetch routes directly to this local Miniflare Worker, never to DNS or production.
        const result = await mf.dispatchFetch(LOGICAL_ORIGIN + path, {
          method, headers, redirect: 'manual', body: writing ? Buffer.concat(chunks) : undefined
        });
        response.writeHead(result.status, {
          'Content-Type': 'application/json',
          ...(result.headers.has('Retry-After') ? {'Retry-After': result.headers.get('Retry-After')} : {})
        });
        response.end(await result.text());
      } catch {
        response.writeHead(500, {'Content-Type': 'application/json'});
        response.end(JSON.stringify({error: {code: 'SYNTHETIC_BRIDGE_REJECTED', message: 'Local test bridge rejected this request'}}));
      }
    });
    await new Promise((resolve, reject) => {
      bridge.once('error', reject);
      bridge.listen(0, '127.0.0.1', resolve);
    });
    const address = bridge.address();
    assert.ok(address && typeof address === 'object' && address.address === '127.0.0.1');
    const result = await runFile(join(jdk, 'java' + executableSuffix), [
      '-Dfile.encoding=UTF-8', '-cp', classes + delimiter + jsonJar,
      'xyz.haoduoyu.personal.offline.Preview3WorkerIntegration', name,
      'http://127.0.0.1:' + address.port, stateDirectory
    ], {windowsHide: true, timeout: 90000, maxBuffer: 1024 * 1024});
    const java = JSON.parse(result.stdout.trim());
    assert.equal(java.status, 'passed');
    assert.equal(java.operations_remaining, 0);
    assert.equal(java.requests, httpRequests);
    assert.equal(java.business_writes, businessWrites);
    assert.equal(outboundAttempts, 0);
    const state = {};
    for (const [key, table] of [['todos','matrix_todos'],['notes','matrix_note_entries'],['groups','matrix_memo_groups'],['memos','matrix_memo_notes'],['future','matrix_unscheduled_todos']]) {
      const rows = (await db.prepare(`SELECT version,deleted_at FROM ${table} WHERE user_id=?`).bind(owner).all()).results;
      state[key] = {count: rows.length, versions: rows.map(row => row.version), active: rows.filter(row => row.deleted_at === null).length};
    }
    if (name === 'todo') assert.deepEqual(state.todos, {count: 1, versions: [4], active: 1});
    if (name === 'note') assert.deepEqual(state.notes, {count: 1, versions: [4], active: 1});
    if (name === 'memo') {
      assert.deepEqual(state.groups, {count: 1, versions: [1], active: 1});
      assert.deepEqual(state.memos, {count: 1, versions: [4], active: 1});
    }
    if (name === 'lost-note-reply') {
      assert.deepEqual(state.notes, {count: 1, versions: [1], active: 1});
      assert.equal(java.note_puts, 1);
      assert.equal(java.injected_after_worker_commit, 1);
      assert.ok(java.receipt_reads >= 1);
      const receiptCount = await db.prepare("SELECT count(*) AS count FROM matrix_idempotency WHERE key LIKE 'note-entry:%'").first();
      assert.equal(receiptCount.count, 1);
    }
    if(name==='future-move-reply-loss'){assert.deepEqual(state.future,{count:1,versions:[2],active:0});assert.deepEqual(state.todos,{count:1,versions:[1],active:1});assert.equal(java.injected_after_worker_commit,1);}
    if(name==='labels-v3-reply-loss'){assert.deepEqual(state.notes,{count:1,versions:[1],active:1});assert.equal(java.note_puts,1);assert.equal(java.injected_after_worker_commit,3);assert.equal((await db.prepare("SELECT count(*) AS n FROM matrix_note_labels WHERE user_id=? AND name='native-registry-temp'").bind(owner).first()).n,0);}
    assert.deepEqual((await db.prepare('PRAGMA foreign_key_check').all()).results, []);
    results.push({name, status: 'passed', duration_ms: Date.now() - before, java, server_state_summary: state, route_counts: routeCounts});
    console.log(`PASS native Java to Worker: ${name}`);
  } catch (error) {
    const detail = typeof error.stderr === 'string' ? error.stderr.slice(0, 3000) : undefined;
    if (detail) console.error(detail);
    throw error;
  } finally {
    totalOutboundAttempts += outboundAttempts;
    if (bridge) {
      bridge.closeAllConnections();
      await new Promise(resolve => bridge.close(resolve));
    }
    if (mf) {
      try { await mf.dispose(); } catch (error) { allFixturesDisposed = false; throw error; }
    }
  }
}

try {
  for (const name of nativeNames) sourceHashes.push({name, sha256: sha256(await readFile(join(sourceRoot, name)))});
  const classes = join(tempRoot, 'classes');
  await mkdir(classes);
  await runFile(join(jdk, 'javac' + executableSuffix), [
    '-encoding', 'UTF-8', '--release', '17', '-cp', jsonJar, '-d', classes,
    ...nativeNames.map(name => join(sourceRoot, name)), join(verificationRoot, 'Preview3WorkerIntegration.java')
  ], {windowsHide: true, timeout: 120000, maxBuffer: 1024 * 1024});
  for (const name of ['todo','note','memo','lost-note-reply','future-move-reply-loss','labels-v3-reply-loss']) {
    stage = 'run-' + name;
    await runCase(name, classes);
  }
  stage = 'verify-native-source-fingerprints';
  for (const source of sourceHashes) assert.equal(sha256(await readFile(join(sourceRoot, source.name))), source.sha256, 'Native source changed during integration');
} catch (error) {
  failure = error;
} finally {
  const rel = relative(tempParent, tempRoot);
  assert.ok(rel && !isAbsolute(rel) && !rel.startsWith('..') && basename(tempRoot).startsWith('haoduoyu-native-worker-integration-'), 'Refusing to remove an unverified temporary path');
  await rm(tempRoot, {recursive: true, force: true});
}

const summary = {
  status: failure ? 'failed' : 'passed', started_at: startedAt.toISOString(), finished_at: new Date().toISOString(),
  duration_ms: Date.now() - startedAt.getTime(), checks_count: results.length, passed: results.length,
  server_root: serverRoot, worker: {bytes: workerBytes.length, sha256: sha256(workerBytes)},
  native_source_root: sourceRoot, native_sources: sourceHashes,
  execution: 'Actual Java ApiClient/SyncEngine/LocalRepository/JsonUtil compiled with portable JDK 17; test HttpClient over 127.0.0.1 bridge to real Miniflare Worker and isolated D1',
  isolation: {physical_network: '127.0.0.1 only', logical_worker_origin: LOGICAL_ORIGIN, worker_outbound_service: 'deny-all', production_credentials_loaded: false, separate_synthetic_fixture_per_case: true},
  outbound_attempts: totalOutboundAttempts, all_fixtures_disposed: allFixturesDisposed, temporary_data_removed: true,
  checks: results, production_sync_verified: false, android_transport_verified: false, android_sqlite_verified: false,
  fault_injection: 'One test-only application transport IOException after the real committed 200 reply; recovery reloads the test file Store and creates a new SyncEngine',
  ...(failure ? {error: {stage, name: failure.name, message: failure.message,
    ...(typeof failure.cause?.message === 'string' && /connect EACCES 127\.0\.0\.1:\d+/.test(failure.cause.message)
      ? {cause: 'Local 127.0.0.1 connection denied (EACCES)'} : {})}} : {})
};
await writeFile(join(verificationRoot, 'native-preview3-integration-results.json'), JSON.stringify(summary, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(summary, null, 2));
if (failure) process.exitCode = 1;
