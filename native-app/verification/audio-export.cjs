// Standalone browser exercise. No Android runtime, website, server or external requests.
// NODE_PATH=<directory containing playwright-core> node native-app/verification/audio-export.cjs
const { chromium } = require('playwright-core');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');

(async () => {
    const browser = await chromium.launch();
    try {
        const context = await browser.newContext();
        await context.route('**/*', route => route.abort());
        const page = await context.newPage();
        const code = readFileSync(join(__dirname, '../android/app/src/main/assets/audio-export.js'), 'utf8');
        let total = 0, chunks = 0, largest = 0;
        const hash = createHash('sha256');
        await page.exposeFunction('sink', async (offset, bytes) => {
            const data = Buffer.from(bytes, 'base64');
            assert.equal(offset, total);
            assert.ok(data.length <= 192 * 1024);
            largest = Math.max(largest, data.length);
            hash.update(data);
            total += data.length;
            if (++chunks === 12) await context.setOffline(true);
        });
        await page.exposeFunction('restoreNetwork', () => context.setOffline(false));
        const details = await page.evaluate(async code => {
            const capabilities = () => eval(code);
            if (capabilities().audioDownload) throw Error('advertised without port');
            let mode = 'saved', waiting = false;
            window.HaoduoyuAudioPort = {
                async postMessage(raw) {
                    const {id, op, offset, bytes, filename, mime} = JSON.parse(raw);
                    if (op === 'abort') return;
                    if (waiting) throw Error('missing backpressure');
                    waiting = true;
                    let ack;
                    if (op === 'begin') {
                        if (mode === 'amr') {
                            if (filename !== '历史.amr' || mime !== 'audio/amr') throw Error('AMR metadata');
                        } else if (filename !== '合成声音-2026-12-31.wav' || mime !== 'audio/wav') throw Error('metadata');
                        ack = '0';
                    } else if (op === 'write') {
                        if (mode === 'saved') await window.sink(offset, bytes);
                        if (mode === 'amr' && atob(bytes) !== '#!AMR\n|') throw Error('AMR payload');
                        ack = mode === 'bad' ? '1' : String(offset + atob(bytes).length);
                    } else if (op === 'finish') ack = mode === 'amr' ? 'saved' : mode;
                    else throw Error('unknown packet');
                    waiting = false;
                    this.onmessage({data:id + ':' + ack});
                }
            };
            const app = capabilities();
            if (!app.audioDownload) throw Error('no export');
            const rate = 8000, seconds = 4116, size = seconds * rate;
            const header = new Uint8Array(44), view = new DataView(header.buffer);
            const tag = (pos, name) => header.set(new TextEncoder().encode(name), pos);
            tag(0, 'RIFF'); tag(8, 'WAVEfmt '); tag(36, 'data');
            for (const [pos, value] of [[4, size+36], [16,16], [24, rate], [28, rate], [40, size]])
                view.setUint32(pos, value, true);
            for (const [pos, value] of [[20,1], [22,1], [32,1], [34,8]]) view.setUint16(pos, value, true);
            const parts = [header];
            for (let start = 0; start < size; start += rate * 300) {
                const part = new Uint8Array(Math.min(rate * 300, size - start));
                for (let i = 0; i < part.length; i++) part[i] = 128 + Math.round(90 * Math.sin((start+i)*0.341));
                parts.push(part);
            }
            const blob = new Blob(parts, {type:'audio/wav'});
            const save = b => app.saveAudio(b, '合成声音-2026-12-31.wav');
            const rejected = promise => promise.then(() => false, () => true);
            const full = save(blob);
            if (!await rejected(save(blob)) || !await full || navigator.onLine) throw Error('transfer');
            await window.restoreNetwork();
            if (!navigator.onLine) throw Error('network not restored');
            mode = 'cancel';
            const small = blob.slice(0, 200, blob.type);
            if (await save(small) !== false) throw Error('cancel');
            mode = 'bad';
            if (!await rejected(save(small))) throw Error('wrong acknowledgement');
            mode = 'error';
            if (!await rejected(save(small))) throw Error('write failure');
            for (const [code, message] of [['occupied','文件已有内容，请换个文件名'], ['unverified','无法确认文件为空，请换个文件名'], ['format','格式']]) {
                mode = code;
                const error = await save(small).then(() => '', e => e.message);
                if (!error.includes(message) || error.includes('空间')) throw Error('misleading error: ' + error);
            }
            mode = 'amr';
            if (!await app.saveAudio(new Blob(['#!AMR\n|'], {type:'audio/amr'}), '历史.amr')) throw Error('AMR');
            return {parts:parts.length-1, seconds, size:blob.size, header:Array.from(header)};
        }, code);

        assert.equal(total, details.size);
        assert.equal(details.parts, 14);
        const expected = createHash('sha256').update(Buffer.from(details.header));
        const block = Buffer.alloc(8000);
        for (let s = 0; s < details.seconds; s++) {
            for (let i = 0; i < block.length; i++) block[i] = 128 + Math.round(90 * Math.sin((s*8000+i)*0.341));
            expected.update(block);
        }
        const sha256 = hash.digest('hex');
        assert.equal(sha256, expected.digest('hex'));
        console.log({browser:browser.version(), parts:details.parts, seconds:details.seconds, total, chunks, largest, sha256});
    } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
