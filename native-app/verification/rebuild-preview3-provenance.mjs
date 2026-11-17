import {createRequire} from 'node:module';
import {readFile,writeFile} from 'node:fs/promises';
import {createHash} from 'node:crypto';
import {dirname,join} from 'node:path';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';
const root=String.raw`C:\Users\Thinkpad\Documents\Codex\2026-11-03\task-2\safe-notes-release`;
const require=createRequire(join(root,'package.json'));
const {build}=require('esbuild');
const result=await build({absWorkingDir:root,entryPoints:['src/worker.mjs'],bundle:true,format:'esm',platform:'neutral',target:'es2022',external:['node:*'],write:false,metafile:true});
const bytes=result.outputFiles[0].contents,existing=await readFile(join(root,'dist/server/index.js'));
const hash=bytes=>createHash('sha256').update(bytes).digest('hex');
const sourcePaths=Object.keys(result.metafile.inputs).sort();
const hashes=async()=>Object.fromEntries(await Promise.all(sourcePaths.map(async path=>[path,hash(await readFile(join(root,path)))])));
const before=await hashes();
const checked=await build({absWorkingDir:root,entryPoints:['src/worker.mjs'],bundle:true,format:'esm',platform:'neutral',target:'es2022',external:['node:*'],write:false});
const after=await hashes();assert.deepEqual(after,before);assert.equal(hash(checked.outputFiles[0].contents),hash(bytes));
const receipt={observed_utc:new Date().toISOString(),source_root:root,source_head:(await readFile(join(root,'.git/HEAD'),'utf8')).trim(),
 source_input_count:Object.keys(result.metafile.inputs).length,bytes:bytes.length,sha256:hash(bytes),existing_sha256:hash(existing),matches_existing_dist:hash(bytes)===hash(existing),write_files:false,
 source_inputs_stable:true,source_sha256:before,
 production_control_plane_refetched:false,production_business_records_accessed:false,credentials_read:false};
await writeFile(join(dirname(fileURLToPath(import.meta.url)),'preview3-source-provenance.json'),JSON.stringify(receipt,null,2)+'\n');
console.log(JSON.stringify({...receipt,source_sha256_count:Object.keys(before).length,source_sha256:undefined}));
