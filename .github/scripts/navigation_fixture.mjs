// Inject only into the repository's local, temporary Android emulator fixture.
import {readFile,writeFile} from 'node:fs/promises';
if(process.env.GITHUB_ACTIONS!=='true')throw Error('CI only');
const source=await readFile('.github/scripts/pwa_fixture_server.mjs','utf8');
const mock=`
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

