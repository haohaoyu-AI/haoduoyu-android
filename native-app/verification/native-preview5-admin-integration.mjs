import assert from 'node:assert/strict';
import {execFile} from 'node:child_process';
import {createHash} from 'node:crypto';
import {mkdtemp, mkdir, readFile, realpath, rm, writeFile} from 'node:fs/promises';
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {tmpdir} from 'node:os';
import {basename, delimiter, dirname, isAbsolute, join, relative, resolve} from 'node:path';
import {promisify} from 'node:util';
import {fileURLToPath, pathToFileURL} from 'node:url';

/**
 * Read-only native readers against the real, unmodified, locally frozen Worker.
 * The backend is NOT read from production and this test performs no deployment.
 * Only synthetic rows are seeded in a newly created temporary D1 database.
 * No login/bootstrap/key-creation request or external request is permitted.
 * Usage: JAVA_HOME=... HAODUOYU_ANDROID_TOOLS=... node this.mjs backend [source]
 * source is the xyz/haoduoyu/personal Java package directory. When copied to the
 * normal verification directory its default resolves to the real app sources.
 */
assert.ok(process.argv.length === 3 || process.argv.length === 4, 'Supply reviewed local backend and optional native package directory');
for (const value of process.argv.slice(2)) assert.ok(!/^[a-z]+:\/\//i.test(value), 'Local directories only');
const backend = await realpath(resolve(process.argv[2]));
const here = dirname(fileURLToPath(import.meta.url));
const source = await realpath(resolve(process.argv[3] || join(here, '../android/app/src/main/java/xyz/haoduoyu/personal')));
const tools = await realpath(resolve(process.env.HAODUOYU_ANDROID_TOOLS || 'tools-portable'));
assert.ok(process.env.JAVA_HOME, 'Use the approved, already installed JDK');
const javaBin = join(process.env.JAVA_HOME, 'bin'), suffix = process.platform === 'win32' ? '.exe' : '';
const jar = join(tools, 'domain-deps/json-20240303.jar');
const worker = join(backend, 'dist/server/index.js');
const workerBytes = await readFile(worker);
const runtimeBytes = await readFile(join(backend, 'runtime.json'));
const runtime = JSON.parse(runtimeBytes);
const {Miniflare} = createRequire(join(backend, 'package.json'))('miniflare');
const {applyLocalSchemaMigrations} = await import(pathToFileURL(join(backend, 'scripts/migration-contract.mjs')).href);
const hash = value => createHash('sha256').update(value).digest('hex');
const run = promisify(execFile);
const parent = await realpath(tmpdir()), temp = await mkdtemp(join(parent, 'haoduoyu-native-admin-'));
const inputs = ['offline/ApiClient.java', 'offline/JsonUtil.java', 'modules/ModuleApi.java', 'modules/ModuleData.java', 'modules/AuditReader.java', 'modules/PublicationCsv.java'];
const fingerprints = Object.fromEntries(await Promise.all(inputs.map(async name => [name, hash(await readFile(join(source, name)))])));
const harnessFingerprints = Object.fromEntries(await Promise.all(['Preview5AdminIntegration.java', 'native-preview5-admin-integration.mjs'].map(async name => [name, hash(await readFile(join(here, name)))])));
const origin = 'https://synthetic-admin-contract.invalid';
// Public, hardcoded fixture credentials. These are never valid outside this temporary database.
const owner = '11111111-1111-4111-8111-111111111111';
const accountA = '22222222-2222-4222-8222-222222222222';
const accountB = '33333333-3333-4333-8333-333333333333';
const session = 'a'.repeat(64), expired = 'b'.repeat(64), key = 'hdy_' + 'c'.repeat(64);
const stamp = '2026-11-01T00:00:00.000Z';
const columns = ['id', 'account_name', 'platform', 'title', 'url', 'published_at', 'started_at', 'duration_seconds', 'production_mode', 'summary', 'notes'];
const publicName = '=合成公开账号', privateName = 'Synthetic private account';
const richTitle = '中文😀 café e\u0301 "引号", next\nline\r\nlast';
const publicTitles = ['=1+1', '+SUM(1)', '-SUM(1)', '@SUM(1)', ' \t=SUM(1,2)', richTitle];
const publications = publicTitles.map((title, index) => ({
  id: 'synthetic-publication-' + index, account_id: accountA, account_name: publicName, platform: 'toutiao', title,
  url: index === 5 ? null : 'https://example.invalid/synthetic/' + index,
  published_at: `2026-11-0${index + 1}T01:00:00.000Z`, started_at: index === 5 ? null : `2026-11-0${index + 1}T00:00:00.000Z`,
  duration_seconds: index === 5 ? null : 3600, production_mode: 'manual',
  summary: index === 5 ? 'SUMMARY 中文, "quoted"\rCR\nLF\r\nCRLF 😀' : '=SYNTHETIC_SUMMARY(' + index + ')',
  notes: index === 5 ? '  @SYNTHETIC_NOTE("x,y")' : 'ordinary note ' + index,
  status: 'published',
}));
publications.push({id: 'synthetic-private-publication', account_id: accountB, account_name: privateName, platform: 'zhihu',
  title: 'PRIVATE-SCOPE-MARKER 中文', url: 'https://example.invalid/private-synthetic', published_at: '2026-11-07T01:00:00.000Z',
  started_at: '2026-11-07T00:30:00.000Z', duration_seconds: 1800, production_mode: 'mixed', summary: 'private synthetic summary', notes: '', status: 'published'});

// Independent fixture oracle: no server serializer/parser is imported.
function expectedCsv(rows) {
  const field = raw => {
    let value = raw === null || raw === undefined ? '' : String(raw);
    if (value.trimStart().startsWith('=') || value.trimStart().startsWith('+') || value.trimStart().startsWith('-') || value.trimStart().startsWith('@')) value = "'" + value;
    return '"' + value.split('"').join('""') + '"';
  };
  const sorted = [...rows].sort((a, b) => b.published_at.localeCompare(a.published_at) || a.id.localeCompare(b.id));
  return Buffer.from('\uFEFF' + [columns.map(field).join(','), ...sorted.map(row => columns.map(column => field(row[column])).join(','))].join('\r\n'), 'utf8');
}
function metadata(bytes, rows) {
  return {byte_length: bytes.length, row_count: rows, sha256: hash(bytes), column_count: 11, format: 'haoduoyu-publications-csv-v1'};
}
function auditRows(count) {
  return Array.from({length: count}, (_, i) => {
    const action = i === 203 ? 'PUT /accounts/synthetic-publication-5' : i === 202 ? 'POST /articles' : 'article.update';
    const entity = i === 202 ? 'synthetic-missing-article' : i === 201 ? null : 'synthetic-publication-5';
    return {id: '44444444-4444-4444-8444-' + String(i + 1).padStart(12, '0'), actor: 'synthetic-admin-actor', action,
      entity_id: entity, entity_label: entity === 'synthetic-publication-5' && i !== 203 ? richTitle : null,
      created_at: new Date(Date.parse(stamp) + Math.floor(i / 2) * 1000).toISOString()};
  });
}
const quoteIdentifier = name => '"' + name.replaceAll('"', '""') + '"';
const canonical = value => Array.isArray(value) ? value.map(canonical) : value && typeof value === 'object'
  ? Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])])) : value;
const serialize = value => JSON.stringify(canonical(value));
async function snapshot(db) {
  const tables = (await db.prepare("SELECT name FROM sqlite_schema WHERE type='table' AND name LIKE 'matrix_%' ORDER BY name").all()).results.map(row => row.name);
  const result = {};
  for (const name of tables) result[name] = (await db.prepare('SELECT * FROM ' + quoteIdentifier(name)).all()).results.map(row => canonical(row)).sort((a, b) => serialize(a).localeCompare(serialize(b)));
  return result;
}
function compareSnapshots(before, after) {
  assert.deepEqual(Object.keys(after), Object.keys(before), 'Business schema must not change during reads');
  const metadataChanges = [];
  for (const name of Object.keys(before)) {
    if (name === 'matrix_sessions' || name === 'matrix_api_keys') {
      const stableAuth = rows => rows.map(row => Object.fromEntries(Object.entries(row).filter(([key]) => !['last_used_at', 'last_seen_at'].includes(key))));
      assert.deepEqual(stableAuth(after[name]), stableAuth(before[name]), name + ': identity/permission state changed');
      if (serialize(after[name]) !== serialize(before[name])) metadataChanges.push(name);
    } else assert.deepEqual(after[name], before[name], name + ': read-only business state changed');
  }
  const business = Object.fromEntries(Object.entries(before).filter(([name]) => name !== 'matrix_sessions' && name !== 'matrix_api_keys'));
  return {tables_compared: Object.keys(before).length, business_tables_compared: Object.keys(business).length,
    business_state_sha256: hash(serialize(business)), business_state_unchanged: true,
    auth_identity_and_permission_state_unchanged: true, auth_usage_metadata_changed_tables: metadataChanges};
}

let error, outbound = 0, totalRequests = 0, removed = false;
const fixtures = [], started = new Date();
try {
  const classes = join(temp, 'classes'); await mkdir(classes);
  await run(join(javaBin, 'javac' + suffix), ['-encoding', 'UTF-8', '--release', '17', '-cp', jar, '-d', classes,
    ...inputs.map(name => join(source, name)), join(here, 'Preview5AdminIntegration.java')], {timeout: 120000, maxBuffer: 1048576});
  for (const config of [
    {name: 'populated-explicit-scope', articleRows: publications, auditCount: 205, scope: [accountA], denials: true},
    {name: 'populated-empty-public-scope', articleRows: publications, auditCount: 0, scope: [], denials: false},
    {name: 'empty-database', articleRows: [], auditCount: 0, scope: [], denials: false},
  ]) {
    let mf, bridge;
    const trace = [], bridgeErrors = [], rawAudits = auditRows(config.auditCount);
    const expectedAudits = [...rawAudits].reverse().slice(0, 200);
    const allCsv = expectedCsv(config.articleRows), publicRows = config.articleRows.filter(row => config.scope.includes(row.account_id));
    const publicCsv = expectedCsv(publicRows);
    const tests = [{kind: 'audit', identity: 'session', status: 200, rows: expectedAudits}];
    if (config.denials) tests.push(
      {kind: 'audit', identity: 'public', status: 401, code: 'UNAUTHORIZED'},
      {kind: 'audit', identity: 'key', status: 403, code: 'FORBIDDEN'},
      {kind: 'audit', identity: 'expired', status: 401, code: 'UNAUTHORIZED'});
    tests.push({kind: 'csv', identity: 'session', status: 200, metadata: metadata(allCsv, config.articleRows.length)},
      {kind: 'csv', identity: 'public', status: 200, metadata: metadata(publicCsv, publicRows.length)});
    if (config.denials) tests.push({kind: 'csv', identity: 'key', status: 403, code: 'FORBIDDEN'});
    const fixtureDir = join(temp, config.name); await mkdir(fixtureDir);
    const manifestFile = join(fixtureDir, 'synthetic-manifest.json');
    await writeFile(manifestFile, JSON.stringify({fixture: config.name, tests}));
    try {
      mf = new Miniflare({modules: true, cf: false, rootPath: fixtureDir, scriptPath: worker, modulesRoot: dirname(worker),
        compatibilityDate: runtime.compatibility_date, compatibilityFlags: runtime.compatibility_flags,
        d1Databases: ['DB'], d1Persist: join(fixtureDir, 'd1'), host: '127.0.0.1', port: 0,
        bindings: {SITE_ORIGIN: origin, PUBLIC_BUSINESS_MODE: '1', PUBLIC_BUSINESS_USER_ID: owner,
          PUBLIC_BUSINESS_ACCOUNT_IDS: JSON.stringify(config.scope), DAILY_NOTES_OWNER_ID: owner, MEMOS_OWNER_ID: owner},
        outboundService: () => { outbound++; return new Response('DENIED: synthetic read-only contract forbids outbound', {status: 502}); }});
      const db = await mf.getD1Database('DB');
      await applyLocalSchemaMigrations(db);
      await db.batch([
        db.prepare('INSERT INTO matrix_users(id,username,password_hash,created_at) VALUES(?,?,?,?)').bind(owner, 'SYNTHETIC-NOT-A-REAL-USER', 'SYNTHETIC-NOT-A-LOGIN-HASH', stamp),
        db.prepare('INSERT INTO matrix_sessions(token_hash,user_id,expires_at) VALUES(?,?,?)').bind(hash(session), owner, '2099-01-01T00:00:00.000Z'),
        db.prepare('INSERT INTO matrix_sessions(token_hash,user_id,expires_at) VALUES(?,?,?)').bind(hash(expired), owner, '2000-01-01T00:00:00.000Z'),
        db.prepare('INSERT INTO matrix_api_keys(id,name,token_hash,account_ids_json,permissions_json,created_at) VALUES(?,?,?,?,?,?)').bind('synthetic-key-id', 'SYNTHETIC-READ-KEY', hash(key), JSON.stringify([accountA]), '["read"]', stamp),
        db.prepare('INSERT INTO matrix_control(id,initialized,revision) VALUES(1,1,0) ON CONFLICT(id) DO UPDATE SET initialized=1,revision=0'),
      ]);
      if (config.articleRows.length) {
        await db.batch([
          db.prepare('INSERT INTO matrix_accounts(id,platform,name,active,created_at) VALUES(?,?,?,?,?)').bind(accountA, 'toutiao', publicName, 1, stamp),
          db.prepare('INSERT INTO matrix_accounts(id,platform,name,active,created_at) VALUES(?,?,?,?,?)').bind(accountB, 'zhihu', privateName, 1, stamp),
        ]);
        const seedArticle = row => db.prepare('INSERT INTO matrix_articles(id,account_id,title,url,published_at,started_at,production_mode,summary,notes,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)')
          .bind(row.id, row.account_id, row.title, row.url, row.published_at, row.started_at, row.production_mode, row.summary, row.notes, row.status, stamp, stamp);
        await db.batch(config.articleRows.map(seedArticle));
        await db.batch(['drafting', 'illustrated', 'draft_saved', 'failed', null].map((status, index) => seedArticle({
          ...config.articleRows[0], id: 'synthetic-unpublished-' + index, title: 'UNPUBLISHED-MARKER-' + index, url: null,
          published_at: null, started_at: null, summary: '', notes: '', status,
        })));
      }
      for (let start = 0; start < rawAudits.length; start += 50) await db.batch(rawAudits.slice(start, start + 50).map(row =>
        db.prepare('INSERT INTO matrix_audit(id,actor,action,entity_id,detail_json,created_at) VALUES(?,?,?,?,?,?)')
          .bind(row.id, row.actor, row.action, row.entity_id, JSON.stringify({marker: 'SYNTHETIC-DETAIL-NOT-FOR-CACHE', nested: {fake_token: 'SYNTHETIC-DETAIL-NOT-FOR-CACHE'}}), row.created_at)));
      // Seeding is complete before the before-state capture. From now on only GETs are accepted.
      const before = await snapshot(db);
      bridge = createServer(async (request, response) => {
        try {
          assert.equal(request.socket.remoteAddress, '127.0.0.1');
          assert.equal(request.method, 'GET');
          assert.ok(['/api/v1/audit', '/api/v1/export'].includes(request.url));
          assert.equal(request.headers.authorization, undefined); assert.equal(request.headers.cookie, undefined);
          assert.equal(request.headers['content-length'], undefined); assert.equal(request.headers['transfer-encoding'], undefined);
          const identity = request.headers['x-synthetic-identity'];
          assert.ok(['session', 'public', 'key', 'expired'].includes(identity));
          const test = tests[trace.length]; assert.ok(test, 'No unplanned request');
          assert.equal(identity, test.identity); assert.equal(request.url, test.kind === 'audit' ? '/api/v1/audit' : '/api/v1/export');
          const headers = {Accept: test.kind === 'audit' ? 'application/json' : 'text/csv'};
          if (identity === 'session' || identity === 'expired') headers.Cookie = 'matrix_session=' + (identity === 'session' ? session : expired);
          if (identity === 'key') headers.Authorization = 'Bearer ' + key;
          const result = await mf.dispatchFetch(origin + request.url, {method: 'GET', headers, redirect: 'manual'});
          const bytes = Buffer.from(await result.arrayBuffer());
          assert.equal(result.status, test.status);
          if (result.status === 200 && test.kind === 'csv') {
            const expected = identity === 'session' ? allCsv : publicCsv;
            assert.ok(bytes.equals(expected), 'Raw CSV bytes differ: BOM, CRLF, column order, formula protection, Unicode or scope');
            assert.equal(bytes.includes(Buffer.from('UNPUBLISHED-MARKER')), false, 'Only published rows may be exported');
            if (identity === 'public') assert.equal(bytes.includes(Buffer.from('PRIVATE-SCOPE-MARKER')), false, 'Public export leaked the private account');
          } else {
            const json = JSON.parse(bytes.toString('utf8'));
            if (result.status === 200) {
              assert.equal(json.data.length, expectedAudits.length);
              const projected = json.data.map(({detail, ...row}) => {
                assert.equal(detail.marker, 'SYNTHETIC-DETAIL-NOT-FOR-CACHE', 'Worker raw detail must exist to test app projection');
                return row;
              });
              assert.deepEqual(projected, expectedAudits);
            } else { assert.equal(json.error.code, test.code); assert.equal(Object.hasOwn(json, 'data'), false); }
          }
          trace.push({method: 'GET', path: request.url, identity, status: result.status, byte_length: bytes.length, sha256: hash(bytes)});
          totalRequests++;
          const forwarded = {'Content-Type': result.headers.get('content-type')};
          if (result.headers.has('content-disposition')) forwarded['Content-Disposition'] = result.headers.get('content-disposition');
          response.writeHead(result.status, forwarded); response.end(bytes);
        } catch (failure) {
          bridgeErrors.push(failure.message);
          response.writeHead(500, {'Content-Type': 'application/json'});
          response.end(JSON.stringify({error: {code: 'SYNTHETIC_BRIDGE_REJECTED', message: failure.message}}));
        }
      });
      await new Promise((resolve, reject) => { bridge.once('error', reject); bridge.listen(0, '127.0.0.1', resolve); });
      const address = bridge.address(); assert.equal(address.address, '127.0.0.1');
      let java, javaError;
      try {
        const result = await run(join(javaBin, 'java' + suffix), ['-Dfile.encoding=UTF-8', '-cp', classes + delimiter + jar,
          'xyz.haoduoyu.personal.modules.Preview5AdminIntegration', 'http://127.0.0.1:' + address.port, manifestFile], {timeout: 90000, maxBuffer: 2097152});
        java = JSON.parse(result.stdout.trim());
      } catch (failure) { javaError = failure; }
      const invariants = compareSnapshots(before, await snapshot(db));
      fixtures.push({name: config.name, status: javaError || bridgeErrors.length ? 'failed' : 'passed',
        seeded_audit_rows: rawAudits.length, seeded_published_rows: config.articleRows.length,
        seeded_nonpublished_rows: config.articleRows.length ? 5 : 0, public_scope: config.scope,
        invariants, trace, java, bridge_errors: bridgeErrors});
      assert.deepEqual(bridgeErrors, [], 'Bridge verification failed');
      if (javaError) throw javaError;
      assert.equal(java.status, 'passed'); assert.equal(trace.length, tests.length); assert.equal(java.requests, tests.length);
      assert.equal(outbound, 0, 'No outbound network attempt permitted');
    } finally {
      if (bridge) await new Promise(resolve => { bridge.closeAllConnections(); bridge.close(resolve); });
      if (mf) await mf.dispose();
    }
  }
  assert.equal(totalRequests, 13); assert.equal(outbound, 0);
  for (const [name, expected] of Object.entries(fingerprints)) assert.equal(hash(await readFile(join(source, name))), expected, 'Native source changed during test: ' + name);
  assert.equal(hash(await readFile(worker)), hash(workerBytes), 'Worker changed during test');
} catch (failure) {
  error = {name: failure.name, message: failure.message, ...(failure.stderr ? {stderr: String(failure.stderr).slice(0, 6000)} : {})};
} finally {
  const rel = relative(parent, temp);
  assert.ok(rel && !isAbsolute(rel) && !rel.startsWith('..') && basename(temp).startsWith('haoduoyu-native-admin-'));
  await rm(temp, {recursive: true, force: true}); removed = true;
}
const receipt = {status: error ? 'failed' : 'passed', started_at: started.toISOString(), finished_at: new Date().toISOString(),
  backend_provenance: 'Local frozen earlier production snapshot reported as commit 7bdda95; no live production read or candidate deployment',
  worker_sha256: hash(workerBytes), runtime_sha256: hash(runtimeBytes), source_sha256: fingerprints, harness_sha256: harnessFingerprints,
  dependency_sha256: {'json-20240303.jar': hash(await readFile(jar)), 'migration-contract.mjs': hash(await readFile(join(backend, 'scripts/migration-contract.mjs')))},
  fixtures, checks_count: 13, passed: fixtures.reduce((count, fixture) => count + (fixture.status === 'passed' ? fixture.trace.length : 0), 0),
  requests: totalRequests, outbound_attempts: outbound, business_writes_during_reader_requests: error ? null : 0,
  business_write_verification: 'GET-only bridge plus all application-table before/after snapshots; fixture setup excluded',
  fixture_seed_writes: true, production_data_used: false, real_credentials_used: false,
  login_bootstrap_or_key_creation_flow_executed: false,
  android_transport_verified: false, android_sqlite_verified: false, device_verified: false, temporary_data_removed: removed,
  ...(error ? {error} : {})};
await writeFile(join(here, 'native-preview5-admin-integration-results.json'), JSON.stringify(receipt, null, 2) + '\n');
console.log(JSON.stringify(receipt, null, 2));
if (error) process.exitCode = 1;
