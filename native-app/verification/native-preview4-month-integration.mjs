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

// Read-only native month code against one isolated real Worker/D1 fixture.
assert.equal(process.argv.length, 3, 'Supply one reviewed local backend directory');
assert.ok(!/^[a-z]+:\/\//i.test(process.argv[2]));
const backend=await realpath(resolve(process.argv[2]));
const here=dirname(fileURLToPath(import.meta.url));
const source=resolve(here,'../android/app/src/main/java/xyz/haoduoyu/personal');
const tools=resolve(process.env.HAODUOYU_ANDROID_TOOLS || 'tools-portable');
assert.ok(process.env.JAVA_HOME, 'Use the already approved JDK');
const javaBin=join(process.env.JAVA_HOME,'bin'), suffix=process.platform==='win32'?'.exe':'';
const jar=join(tools,'domain-deps/json-20240303.jar');
const worker=join(backend,'dist/server/index.js'), workerBytes=await readFile(worker);
const runtime=JSON.parse(await readFile(join(backend,'runtime.json'),'utf8'));
const {Miniflare}=createRequire(join(backend,'package.json'))('miniflare');
const {applyLocalSchemaMigrations}=await import(pathToFileURL(join(backend,'scripts/migration-contract.mjs')).href);
const hash=bytes=>createHash('sha256').update(bytes).digest('hex');
const run=promisify(execFile), parent=await realpath(tmpdir()), temp=await mkdtemp(join(parent,'haoduoyu-native-month-'));
const inputs=['offline/ApiClient.java','offline/JsonUtil.java','modules/ModuleApi.java','modules/ModuleData.java','modules/TodoMonthReader.java'];
const fingerprints=Object.fromEntries(await Promise.all(inputs.map(async name=>[name,hash(await readFile(join(source,name)))])));
let mf,bridge,error,result,outbound=0,requests=0;const paths=[];const started=new Date();
try {
  const classes=join(temp,'classes');await mkdir(classes);
  await run(join(javaBin,'javac'+suffix),['-encoding','UTF-8','--release','17','-cp',jar,'-d',classes,...inputs.map(n=>join(source,n)),join(here,'Preview4MonthIntegration.java')],{timeout:120000,maxBuffer:1048576});
  const owner=randomUUID(),origin='https://haoduoyu.xyz';
  mf=new Miniflare({modules:true,cf:false,rootPath:temp,scriptPath:worker,modulesRoot:dirname(worker),compatibilityDate:runtime.compatibility_date,compatibilityFlags:runtime.compatibility_flags,d1Databases:['DB'],d1Persist:join(temp,'d1'),host:'127.0.0.1',port:0,
    bindings:{SITE_ORIGIN:origin,PUBLIC_BUSINESS_MODE:'1',PUBLIC_BUSINESS_USER_ID:owner,PUBLIC_BUSINESS_ACCOUNT_IDS:'[]',DAILY_NOTES_OWNER_ID:owner,MEMOS_OWNER_ID:owner},
    outboundService:()=>{outbound++;return new Response('No external requests in this synthetic fixture',{status:502});}});
  const db=await mf.getD1Database('DB');await applyLocalSchemaMigrations(db);
  await db.prepare('INSERT INTO matrix_users(id,username,password_hash,created_at) VALUES(?,?,?,?)').bind(owner,'synthetic-month-owner','SYNTHETIC-NOT-A-LOGIN-HASH','2026-11-01T00:00:00.000Z').run();
  await db.prepare('INSERT INTO matrix_control(id,initialized,revision) VALUES(1,1,0) ON CONFLICT(id) DO UPDATE SET initialized=1,revision=0').run();
  for(const [date,text,done] of [['2026-11-03','Synthetic month body 😀',0],['2026-11-03','Synthetic completed',1],['2026-11-15','Synthetic other date',0]])
    await db.prepare('INSERT INTO matrix_todos(user_id,id,date,text,completed,version,created_at,updated_at) VALUES(?,?,?,?,?,1,?,?)').bind(owner,randomUUID(),date,text,done,date+'T00:00:00.000Z',date+'T00:00:00.000Z').run();
  const snapshot=async()=>JSON.stringify((await db.prepare('SELECT * FROM matrix_todos ORDER BY id').all()).results);
  const before=await snapshot();
  bridge=createServer(async(req,res)=>{try{
    assert.equal(req.socket.remoteAddress,'127.0.0.1');assert.equal(req.method,'GET');assert.equal(req.headers.authorization,undefined);assert.equal(req.headers.cookie,undefined);
    assert.match(req.url,/^\/api\/v1\/(?:auth\/me|todos\?date=2026-11-[0-9]{2})$/);
    requests++;paths.push(req.url);const response=await mf.dispatchFetch(origin+req.url,{method:'GET',headers:{Accept:'application/json'},redirect:'manual'});
    res.writeHead(response.status,{'Content-Type':'application/json'});res.end(Buffer.from(await response.arrayBuffer()));
  }catch(failure){res.writeHead(500,{'Content-Type':'application/json'});res.end(JSON.stringify({error:{code:'SYNTHETIC_BRIDGE_REJECTED',message:failure.message}}));}});
  await new Promise((resolve,reject)=>{bridge.once('error',reject);bridge.listen(0,'127.0.0.1',resolve);});
  const address=bridge.address();assert.equal(address.address,'127.0.0.1');
  const java=await run(join(javaBin,'java'+suffix),['-Dfile.encoding=UTF-8','-cp',classes+delimiter+jar,'xyz.haoduoyu.personal.modules.Preview4MonthIntegration','http://127.0.0.1:'+address.port],{timeout:90000,maxBuffer:1048576});
  result=JSON.parse(java.stdout.trim());assert.equal(result.status,'passed');assert.equal(requests,31);assert.equal(new Set(paths).size,31);assert.equal(outbound,0);assert.equal(await snapshot(),before);
  for(const [name,expected]of Object.entries(fingerprints))assert.equal(hash(await readFile(join(source,name))),expected);
}catch(failure){error={name:failure.name,message:failure.message,...(failure.stderr?{stderr:String(failure.stderr).slice(0,3000)}:{})};}
finally{
  if(bridge)await new Promise(resolve=>{bridge.closeAllConnections();bridge.close(resolve);});
  if(mf)await mf.dispose();
  const rel=relative(parent,temp);assert.ok(rel&&!isAbsolute(rel)&&!rel.startsWith('..')&&basename(temp).startsWith('haoduoyu-native-month-'));
  await rm(temp,{recursive:true,force:true});
}
const receipt={status:error?'failed':'passed',started_at:started.toISOString(),finished_at:new Date().toISOString(),checks_count:1,passed:error?0:1,worker_sha256:hash(workerBytes),source_sha256:fingerprints,java:result,requests,outbound_attempts:outbound,business_writes:0,production_data_used:false,android_transport_verified:false,android_sqlite_verified:false,temporary_data_removed:true,...(error?{error}:{})};
await writeFile(join(here,'native-preview4-month-integration-results.json'),JSON.stringify(receipt,null,2)+'\n');
console.log(JSON.stringify(receipt,null,2));if(error)process.exitCode=1;
