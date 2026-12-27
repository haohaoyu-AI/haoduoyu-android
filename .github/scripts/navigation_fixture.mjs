// Inject only into the repository's local, temporary Android emulator fixture.
import {readFile,writeFile} from 'node:fs/promises';
if(process.env.GITHUB_ACTIONS!=='true')throw Error('CI only');
const source=await readFile('.github/scripts/pwa_fixture_server.mjs','utf8');
// Inject into the loopback server only. No dispatcher, real account or service keys.
const homeFixture=String.raw`
const {webcrypto}=await import('node:crypto');
const {subtle}=webcrypto,curve={name:'ECDH',namedCurve:'P-256'};
const hex=value=>createHash('sha256').update(value).digest('hex');
const b64=value=>Buffer.from(value).toString('base64');
const pendingViews=new Map();
// The first walkthrough retains the original agent-only snapshot. After Settings,
// two synthetic Orca snapshots straddle leaving and reopening the buddy page.
let homeRound=0;
function homeSample(who,round) {
  const [provider,model,effort,busy,question,answer]={
    aya:[['Codex','Aster-1','max',false,'合成提问：花市在哪？','合成近况：花市在南岸。'],
         ['Codex','Aster-2','high',true,'合成提问：花市几点开？','合成近况：花市八点开。']],
    erha:[['Claude','Pine-1','persistent',true,'合成提问：书店在哪？','合成近况：书店在北桥。'],
          ['Claude','Pine-2','medium',false,'合成提问：书店几点关？','合成近况：书店六点关。']]
  }[who][round-1];
  const version=hex([who,provider,model,effort].join('/')),revision=hex(version+answer);
  const info={provider,model,effort,busy,version,revision,history:true,options:[]};
  const messages=[{id:hex(revision+'-me'),role:'me',text:question,at:'2026-05-10T01:00:00Z'},
                  {id:hex(revision+'-reply'),role:'buddy',text:answer,at:'2026-05-10T01:00:05Z'}];
  // One overlapping site row exercises the client's merge by id. Only the
  // encrypted reply can supply the answer.
  const chat={epoch:0,messages:[{...messages[0],id:'home-'+messages[0].id,epoch:0,state:'done'}]};
  return {info,messages,chat};
}
async function sealHome(who,{id,key,version,revision},{info,messages}) {
  const remote=await subtle.importKey('raw',Buffer.from(key,'base64'),curve,false,[]);
  const pair=await subtle.generateKey(curve,false,['deriveKey']);
  const secret=await subtle.deriveKey({name:'ECDH',public:remote},pair.privateKey,{name:'AES-GCM',length:256},false,['encrypt']);
  const iv=webcrypto.getRandomValues(new Uint8Array(12));
  const additionalData=Buffer.from(['buddy-home-1',who,id,version].join('\n'));
  const plain=Buffer.from(JSON.stringify({who,id,version,revision,busy:info.busy,more:false,messages}));
  const sealed=await subtle.encrypt({name:'AES-GCM',iv,additionalData},secret,plain);
  return {key:b64(await subtle.exportKey('raw',pair.publicKey)),iv:b64(iv),data:b64(sealed)};
}
async function homeRead(incoming,who,round) {
  const headers=incoming.headers;
  if(!round || !syntheticSession || headers.origin!==origin || headers['x-public-business']!=='1' ||
     headers['x-buddy-chat']!=='1' || headers['x-buddy-grant']!=='synthetic' ||
     headers['content-type']!=='application/json' || headers.authorization)return;
  const chunks=[];
  for await(const chunk of incoming)chunks.push(chunk);
  const body=JSON.parse(Buffer.concat(chunks)),fields=Object.keys(body).sort().join();
  const {op,id,key,version,revision}=body,sample=homeSample(who,round);
  if(typeof id!=='string'||!/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id) ||
     version!==sample.info.version || revision!==sample.info.revision)return;
  if(op==='start' && fields==='id,key,op,revision,version' && typeof key==='string' &&
     key.length===88 && !pendingViews.has(id)) {
    const box=await sealHome(who,body,sample);
    pendingViews.set(id,{who,revision,box,session:syntheticSession});
    setTimeout(()=>pendingViews.delete(id),45000).unref();
    return {op,data:{id,pending:true}};
  }
  const row=pendingViews.get(id);
  if(op==='read' && fields==='id,op,revision,version' && row?.who===who &&
     row.revision===revision && row.session===syntheticSession) {
    pendingViews.delete(id);
    return {op,data:{id,pending:false,box:row.box}};
  }
}
`;
// The reader companion may send one question. A fixed synthetic desk answers it here.
const readerFixture=String.raw`
const {readingQuestion}=process.env.NAVIGATION_WEB==='334'?await load('reading/question.mjs'):{};
const readerSample={title:'浮生六记',chapterTitle:'第一回 雨后小院',quote:'霁，是雨停以后天色转晴。',
  answer:'「霁」读 jì，指雨雪停止、天空放晴。这是合成回答，只供走查。'};
let readerAsked;
async function readerAsk(incoming) {
  const headers=incoming.headers;
  if(readerAsked || !readingQuestion || !syntheticSession || headers.origin!==origin || headers['x-public-business']!=='1' ||
     headers['x-buddy-chat']!=='1' || headers['x-buddy-grant']!=='synthetic' ||
     headers['content-type']!=='application/json' || headers.authorization)return;
  const chunks=[];
  for await(const chunk of incoming)chunks.push(chunk);
  const body=JSON.parse(Buffer.concat(chunks)),{id,model,title,chapterTitle,quote,question}=body;
  // Only the selected sentence, its location and the lookup question. No thoughts, notes or history.
  if(Object.keys(body).sort().join()!=='chapterTitle,id,model,question,quote,title' ||
     typeof id!=='string' || !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id) || model!=='cli-astra' ||
     title!==readerSample.title || chapterTitle!==readerSample.chapterTitle || quote!==readerSample.quote)return;
  const word=/^「(.{1,4})」怎么读、什么意思、在这句里怎么讲？$/u.exec(question)?.[1];
  if(!word?.includes('霁') || !quote.includes(word))return;
  const text=readingQuestion(body);
  if(!text)return;
  readerAsked={id,model,session:syntheticSession,reads:0};
  return {op:'ask',text,data:{message:{id,model,role:'me',state:'queued',text}}};
}
function readerReply(headers,query) {
  if(headers['x-public-business']!=='1' || headers['x-buddy-chat']!=='1')return;
  if(!query.size)return {grant:'synthetic',models:['cli-astra','cli-opus']};
  if([...query.keys()].join()!=='id' || headers['x-buddy-grant']!=='synthetic')return;
  const id=query.get('id');
  if(readerAsked?.id!==id || readerAsked.session!==syntheticSession)return {id,found:false};
  const {model}=readerAsked;
  // The first receipt is still being worked on. The page must ask again for the answer.
  return readerAsked.reads++?{id,found:true,model,state:'done',answer:readerSample.answer,at:new Date().toISOString()}
    :{id,found:true,model,state:'taken'};
}
`;
const mock=`
    // Reject and record every other API write before the in-process Worker.
    if((url.pathname.startsWith('/api/') || url.pathname.startsWith('/reading/')) && incoming.method!=='GET') {
      const path=url.pathname,round=homeRound;
      const call={method:incoming.method,path,synthetic:true,status:405};
      calls.push(call);
      const who=path==='/api/v1/buddy/chat/aya/home'?'aya':path==='/api/v1/buddy/chat/erha/home'?'erha':null;
      let view;
      if(who && incoming.method==='POST' && incoming.url===path) {
        try {view=await homeRead(incoming,who,round);} catch { /* reject malformed envelopes without logging their contents */ }
      } else if(path==='/api/v1/buddy/chat/reader' && incoming.method==='POST' && incoming.url===path) {
        try {view=await readerAsk(incoming);} catch { /* same rule for a malformed question */ }
      }
      if(!view) {outgoing.writeHead(405);outgoing.end();return;}
      Object.assign(call,{status:200,op:view.op,round,text:view.text});
      outgoing.writeHead(200,{'content-type':'application/json','cache-control':'private, no-store'});
      outgoing.end(JSON.stringify({data:view.data}));return;
    }
    if (url.pathname.startsWith('/api/reading/drive')) {
      calls.push({method:incoming.method,path:'/api/reading/drive',status:403});
      outgoing.writeHead(403); outgoing.end(); return;
    }
    // Only the book body is a fixture. No real book requests, cloud drive or credentials.
    if (url.pathname.startsWith('/api/reading/public/')) {
      const companionBook=url.pathname==='/api/reading/public/lib-25192';
      if (!syntheticSession || incoming.method!=='GET' || !(companionBook || url.pathname==='/api/reading/public/lib-24264')
          || !incoming.headers['x-reading-owner'] || incoming.headers['x-reading-layout']!=='local') {
        outgoing.writeHead(403); outgoing.end(); return;
      }
      calls.push({method:'GET',path:url.pathname,synthetic:true});
      outgoing.writeHead(200,{'content-type':'text/plain; charset=utf-8','cache-control':'private, no-store'});
      // A separate, longer book for the companion. The original three short chapters stay unchanged.
      if (companionBook) {
        outgoing.end(['第一回 雨后小院','霁，是雨停以后天色转晴。檐下的水滴慢慢停了。',
          '院里的猫踩着湿石板走来，又在窗台边坐下。','这里只验证客户端阅读，不是原著正文。','第二回 山路来信',
          ...Array.from({length:20},(_,i)=>'合成随笔第 '+(i+1)+' 段。山路绕过竹林，溪水在石头间慢慢流过，远处有人推着小车往桥边走去。'),
          '第三回 灯下','合成试读末段。灯下只剩翻书的声音。'].join('\\n'));
        return;
      }
      outgoing.end([
        '第一回 湖上来信','合成试读首段。午后风停，白帆绕过长堤。','这里只验证客户端阅读，不是原著正文。',
        '第二回 长桥相逢','合成续读段落。岸边柳树下，有人提着竹篮。','桥那头的旧书铺亮起了灯。',
        '第三回 清晨归舟','合成试读末段。一只木舟顺流而下。'
      ].join('\\n'));
      return;
    }
    // Only synthetic read-only model availability, no CLI or model requests.
    if (url.pathname.startsWith('/api/v1/buddy') || url.pathname==='/api/v1/auth/buddy-chat-devices') {
      const call={method:incoming.method,path:url.pathname,synthetic:true,status:403};
      calls.push(call);
      if (!syntheticSession) { outgoing.writeHead(403); outgoing.end(); return; }
      const at=new Date().toISOString(), path=url.pathname, name=path.split('/').at(-1);
      const agents={'agent-aya':{'cli-astra':['medium','high'],'cli-opus':['high']},'agent-erha':{'cli-neon':['high'],'cli-carbon':['high']}};
      const base={agentActivity:{'agent-aya':'idle','agent-erha':'idle'},device:'allowed',grant:'synthetic',agents};
      const row=text=>({role:'buddy',text,id:text,at});
      let data;
      if (path.endsWith('/buddy')) data={chat:true,tasks:[],now:at,signal:{
        at,desk:'ok',aya:{on:true,busy:false},erha:{on:true,busy:false}}};
      else if (name==='buddy-chat-devices') data={state:'allowed',grant:'synthetic',devices:[]};
      else if (name==='chat') {
        data={...base,desk:{on:{aya:'all',erha:'all'}},can:{aya:'',erha:''},
          chats:{aya:{epoch:0,messages:[]},erha:{epoch:0,messages:[]}}};
        if(homeRound) {
          if(incoming.headers['x-buddy-viewing']==='1' && calls.some(c=>c.path==='/api/v1/buddy/chat/cli-opus' && c.status===200))
            homeRound=2;
          const aya=homeSample('aya',homeRound),erha=homeSample('erha',homeRound);
          data.home={aya:aya.info,erha:erha.info};
          data.chats={aya:aya.chat,erha:erha.chat};
        }
      }
      else if (path==='/api/v1/buddy/chat/reader') {
        data=readerReply(incoming.headers,url.searchParams);
        if(!data) { outgoing.writeHead(403);outgoing.end();return; }
      }
      else if (Object.hasOwn(agents,name)) data={...base,model:name,can:{[name]:''},desk:{on:{[name]:'all'}},
        chats:{[name]:{epoch:1,messages:[row(name==='agent-aya'?'合成阿雅消息':'合成二哈消息')]}}};
      else if (path==='/api/v1/buddy/chat/cli-opus') data={device:'allowed',grant:'synthetic',model:name,
        can:{[name]:''},desk:{on:{[name]:'all'}},chats:{[name]:{epoch:1,messages:[row('合成直聊：独立记录')]}}};
      else { call.status=404;outgoing.writeHead(404); outgoing.end(); return; }
      call.status=200;
      outgoing.writeHead(200,{'content-type':'application/json','cache-control':'no-store'});
      outgoing.end(JSON.stringify({data}));return;
    }
    if(url.pathname==='/api/v1/history-recordings'){
      const selected=url.searchParams.get('from')==='2026-05-01'&&url.searchParams.get('to')==='2026-05-31';
      const items=selected?[{title:'合成录音',date:'2026-05-06',status:'normal',duration_ms:75000,detail_id:'one',result_status:'ready'}]:[];
      outgoing.writeHead(200,{'content-type':'application/json'});
      outgoing.end(JSON.stringify({data:{result_version:1,items,next:null}}));return;
    }
    if(url.pathname==='/api/v1/history-recordings/details/one'){
      outgoing.writeHead(200,{'content-type':'application/json'});
      outgoing.end(JSON.stringify({data:{result_version:1,result_status:'ready',detail_id:'one',ai_summary:'合成摘要',transcript:'合成转写'}}));return;
    }
`;
const guard=`
// Keep fixture traffic on loopback, including any fetch initiated by the in-process Worker.
const localFetch=globalThis.fetch;
globalThis.fetch=(input,init)=>{
  const target=new URL(input.url||input);
  if (!['127.0.0.1','localhost','[::1]'].includes(target.hostname))throw Error('External request blocked');
  return localFetch(input,{...init,redirect:'error'});
};
`;
const seed=`
${homeFixture}${readerFixture}
Object.assign(environment,{RECORDING_LIBRARY:'1',DIARY_PAGE:'1',DRIVE_ARCHIVE_PRIVATE_READ:'1',DRIVE_ARCHIVE_SYNC_TOKEN:randomUUID()+randomUUID()});
for(const [id,date,title,body,fingerprint] of [
  ['may-6','2026-05-06','五月漫步','合成五月日记，湖面有风。','b'],
  ['may-10','2026-05-10','周日漫步','合成周日日记，公园有花。','c']
]){
  await app.db.prepare("INSERT INTO matrix_drive_archive(id,kind,source,date,title,body,drive_path,audio_json,visibility,fingerprint) VALUES(?, 'diary','obsidian',?,?,?,?,'[]','public',?)")
    .bind(id,date,title,body,'synthetic/'+id+'.md',fingerprint.repeat(64)).run();
}
// Use the fixture's synthetic sign-in and in-process D1. No network call.
for(const [week,markdown] of [
  ['2026-04-27','## 合成跨月小结\\n\\n四月末到五月初，天气转暖。'],
  ['2026-05-04','## 合成周小结\\n\\n五月第一周，沿湖散步，傍晚有风。']
]){
  const weeklySeed = await worker.fetch(new Request(origin+'/api/v1/assistant/weekly',{
    method:'POST',headers:{'Content-Type':'application/json',Origin:origin,'X-Public-Business':'1',Cookie:session.cookie},
    body:JSON.stringify({week,version:0,markdown})
  }),{...environment,LOGIN_REQUIRED:'1'});
  if(!weeklySeed.ok)throw Error('Synthetic weekly seed returned '+weeklySeed.status);
}
if(process.env.NAVIGATION_WEB==='334'){
  // Report connectivity only. Let the actual Worker decide eligibility and the pause reason.
  environment.aiResourceBridge={async list(context) {
    return context.owner===owner?[{kind:'cli',owner,provider:'openai',model:'gpt-demo',reported:true,checkedAt:Date.now()}]:[];
  }};
  await (await load('tests/workbench-navigation-seed.mjs')).seedNavigationExamples(worker,app,environment,session,day);
  // Give the existing Sunday diary an archive score only. Leave May 6 unscored,
  // and let the real local Worker return its normal empty daily score on May 10.
  await app.db.prepare("UPDATE matrix_drive_archive SET score=8 WHERE id='may-10' AND date='2026-05-10'").run();
  // The business day comes from the fixture's Beijing clock. The dated May samples
  // above stay independent of this week's and a previous year's memories.
  const past=Number(day.slice(0,4))-6;
  const anniversary=[past,past-1,past-2,past-3,past-4].map(y=>y+day.slice(4)).find(d=>shift(d,0)===d);
  seeded.anniversary=anniversary;
  const dates=[anniversary,shift(day,-7),...Array.from({length:6},(_,i)=>shift(day,-i-1))];
  for(const [i,date] of dates.entries()){
    const body=i===0?'合成往年日记，桥边的白鹭飞走了。':i===1?'合成上周日记，沿湖散步。':'合成日记，午后在窗边读了一本新书。';
    await app.db.prepare("INSERT INTO matrix_drive_archive(id,kind,source,date,title,body,drive_path,audio_json,visibility,fingerprint) VALUES(?, 'diary','obsidian',?,?,?,?,'[]','public',?)")
      .bind('revisit-'+date,date,'合成散步记录 '+date,body,'synthetic/'+date+'.md',String(i+1).padStart(64,'0')).run();
  }
  for(const [version,markdown] of [[0,'五月旧稿，保留在历史版本。'],[1,'## 合成五月小结\\n\\n这个月学会了折纸船。']]){
    const result=await worker.fetch(new Request(origin+'/api/v1/assistant/monthly',{
      method:'POST',headers:{'Content-Type':'application/json',Origin:origin,'X-Public-Business':'1',Cookie:session.cookie},
      body:JSON.stringify({month:'2026-05',version,markdown})
    }),{...environment,LOGIN_REQUIRED:'1'});
    if(!result.ok || (await result.json()).data.version!==version+1)throw Error('Synthetic monthly seed failed');
  }
}
types.webp='image/webp';
for(const file of await (await import('node:fs/promises')).readdir(assetDir))if(file.endsWith('.webp'))files.add(file);
`;
// Serve the candidate's packed reading assets (including /reading/) via its compiled Worker.
const final=source.replace("    if (url.pathname.startsWith('/api/')) {",mock+"    if (url.pathname.startsWith('/api/') || url.pathname.startsWith('/reading/')) {")
  .replace('const {fixture} =',guard+'const {fixture} =')
  .replace('const calls = [];',seed+'const calls = [];')
  .replace('      const result = noteFault','      let result = noteFault')
  .replace('      calls.push({method: incoming.method',`      if(url.pathname==='/api/v1/recordings/enabled' && result.ok){
        const flag=await result.clone().json();flag.data.historyRecordings=true;result=Response.json(flag);
      }
      if(url.pathname==='/api/v1/ai-providers' && result.ok && syntheticSession && process.env.NAVIGATION_WEB==='334'){
        // Simulate a previously selected automatic mode in the GET DTO only. Never save settings.
        const dto=await result.json(),bodyFeature=dto.data.features.find(f=>f.id==='body');
        if(bodyFeature.automatic.next!==null || bodyFeature.now!==null || !bodyFeature.automatic.reason)
          throw Error('Expected no eligible source in synthetic workspace');
        bodyFeature.automatic.enabled=true;
        dto.data.providers.find(p=>p.id==='openai').account.gift_usd=8;
        result=Response.json(dto,{headers:{'cache-control':'private, no-store'}});
        homeRound ||= 1;
      }
      const sundayScore=url.pathname==='/api/v1/daily-scores' && url.searchParams.get('date')==='2026-05-10'
        && incoming.method==='GET' && result.ok ? (await result.clone().json()).data : null;
      calls.push({...(sundayScore ? {noSeparateScore:sundayScore.score===null && sundayScore.version===0} : {}),
        method: incoming.method`);
if(!final.includes(guard)||!final.includes(mock)||!final.includes(seed)||!final.includes('flag.data.historyRecordings'))throw Error('fixture mismatch');
await writeFile('.github/scripts/navigation_server.mjs',final);

