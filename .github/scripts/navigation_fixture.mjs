// Inject only into the repository's local, temporary Android emulator fixture.
import {readFile,writeFile} from 'node:fs/promises';
if(process.env.GITHUB_ACTIONS!=='true')throw Error('CI only');
const source=await readFile('.github/scripts/pwa_fixture_server.mjs','utf8');
const mock=`
    // Only synthetic read-only model availability, no CLI or model requests.
    if (url.pathname.startsWith('/api/v1/buddy') || url.pathname==='/api/v1/auth/buddy-chat-devices') {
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
const seed=`
Object.assign(environment,{RECORDING_LIBRARY:'1',DIARY_PAGE:'1',DRIVE_ARCHIVE_PRIVATE_READ:'1',DRIVE_ARCHIVE_SYNC_TOKEN:randomUUID()+randomUUID()});
await app.db.prepare("INSERT INTO matrix_drive_archive(id,kind,source,date,title,body,drive_path,audio_json,visibility,fingerprint) VALUES(?, 'diary','obsidian',?,?,?,?,'[]','public',?)")
  .bind('may-6','2026-05-06','五月漫步','合成五月日记，湖面有风。','synthetic/may.md','b'.repeat(64)).run();
// Use the fixture's synthetic sign-in and in-process D1. No network call.
const weeklySeed = await worker.fetch(new Request(origin+'/api/v1/assistant/weekly',{
  method:'POST',headers:{'Content-Type':'application/json',Origin:origin,'X-Public-Business':'1',Cookie:session.cookie},
  body:JSON.stringify({week:'2026-05-04',version:0,markdown:'## 合成周小结\\n\\n五月第一周，沿湖散步，傍晚有风。'})
}),{...environment,LOGIN_REQUIRED:'1'});
if(!weeklySeed.ok)throw Error('Synthetic weekly seed returned '+weeklySeed.status);
types.webp='image/webp';
for(const file of await (await import('node:fs/promises')).readdir(assetDir))if(file.endsWith('.webp'))files.add(file);
`;
const final=source.replace("    if (url.pathname.startsWith('/api/')) {",mock+"    if (url.pathname.startsWith('/api/')) {")
  .replace('const calls = [];',seed+'const calls = [];')
  .replace('      const result = noteFault','      let result = noteFault')
  .replace('      calls.push({method: incoming.method',`      if(url.pathname==='/api/v1/recordings/enabled' && result.ok){
        const flag=await result.clone().json();flag.data.historyRecordings=true;result=Response.json(flag);
      }
      calls.push({method: incoming.method`);
if(!final.includes(mock)||!final.includes(seed)||!final.includes('flag.data.historyRecordings'))throw Error('fixture mismatch');
await writeFile('.github/scripts/navigation_server.mjs',final);

