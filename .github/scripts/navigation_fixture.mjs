// Inject only into the repository's local, temporary Android emulator fixture.
import {readFile,writeFile} from 'node:fs/promises';
if(process.env.GITHUB_ACTIONS!=='true')throw Error('CI only');
const source=await readFile('.github/scripts/pwa_fixture_server.mjs','utf8');
const mock=`
    if (url.pathname.startsWith('/api/reading/drive')) {
      calls.push({method:incoming.method,path:'/api/reading/drive',status:403});
      outgoing.writeHead(403); outgoing.end(); return;
    }
    // Only the book body is a fixture. No real book requests, cloud drive or credentials.
    if (url.pathname.startsWith('/api/reading/public/')) {
      if (!syntheticSession || incoming.method!=='GET' || url.pathname!=='/api/reading/public/lib-24264'
          || !incoming.headers['x-reading-owner'] || incoming.headers['x-reading-layout']!=='local') {
        outgoing.writeHead(403); outgoing.end(); return;
      }
      calls.push({method:'GET',path:url.pathname,synthetic:true});
      outgoing.writeHead(200,{'content-type':'text/plain; charset=utf-8','cache-control':'private, no-store'});
      outgoing.end([
        '第一回 湖上来信','合成试读首段。午后风停，白帆绕过长堤。','这里只验证客户端阅读，不是原著正文。',
        '第二回 长桥相逢','合成续读段落。岸边柳树下，有人提着竹篮。','桥那头的旧书铺亮起了灯。',
        '第三回 清晨归舟','合成试读末段。一只木舟顺流而下。'
      ].join('\\n'));
      return;
    }
    // Only synthetic read-only model availability, no CLI or model requests.
    if (url.pathname.startsWith('/api/v1/buddy') || url.pathname==='/api/v1/auth/buddy-chat-devices') {
      calls.push({method:incoming.method,path:url.pathname,synthetic:true});
      if (!syntheticSession) { outgoing.writeHead(403); outgoing.end(); return; }
      if (incoming.method!=='GET') { outgoing.writeHead(405); outgoing.end(); return; }
      const at=new Date().toISOString(), path=url.pathname, name=path.split('/').at(-1);
      const agents={'agent-aya':{'cli-astra':['medium','high'],'cli-opus':['high']},'agent-erha':{'cli-neon':['high'],'cli-carbon':['high']}};
      const base={agentActivity:{'agent-aya':'idle','agent-erha':'idle'},device:'allowed',grant:'synthetic',agents};
      const row=text=>({role:'buddy',text,id:text,at});
      let data;
      if (path.endsWith('/buddy')) data={chat:true,tasks:[],now:at,signal:{
        at,desk:'ok',aya:{on:true,busy:false},erha:{on:true,busy:false}}};
      else if (name==='buddy-chat-devices') data={state:'allowed',grant:'synthetic',devices:[]};
      else if (name==='chat') data={...base,desk:{on:{aya:'all',erha:'all'}},can:{aya:'',erha:''},
        chats:{aya:{epoch:0,messages:[]},erha:{epoch:0,messages:[]}}};
      else if (Object.hasOwn(agents,name)) data={...base,model:name,can:{[name]:''},desk:{on:{[name]:'all'}},
        chats:{[name]:{epoch:1,messages:[row(name==='agent-aya'?'合成阿雅消息':'合成二哈消息')]}}};
      else { outgoing.writeHead(404); outgoing.end(); return; }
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
if(process.env.NAVIGATION_WEB==='332'){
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
      const sundayScore=url.pathname==='/api/v1/daily-scores' && url.searchParams.get('date')==='2026-05-10'
        && incoming.method==='GET' && result.ok ? (await result.clone().json()).data : null;
      calls.push({...(sundayScore ? {noSeparateScore:sundayScore.score===null && sundayScore.version===0} : {}),
        method: incoming.method`);
if(!final.includes(guard)||!final.includes(mock)||!final.includes(seed)||!final.includes('flag.data.historyRecordings'))throw Error('fixture mismatch');
await writeFile('.github/scripts/navigation_server.mjs',final);

