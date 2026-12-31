(() => {
    const port = window.HaoduoyuAudioPort;
    if (window !== top || typeof port?.postMessage !== 'function') return {};
    const chunk = 192 * 1024;
    let active = false, pending = null;
    port.onmessage = ({data}) => {
        const reply = pending;
        if (!reply || typeof data !== 'string' || !data.startsWith(reply.id + ':')) return;
        pending = null;
        clearTimeout(reply.timer);
        const result = data.slice(reply.id.length + 1);
        if (result === reply.expected || (reply.expected === 'saved' && result === 'cancel')) {
            reply.resolve(result !== 'cancel');
        } else if (result === 'occupied') {
            reply.reject(new Error('文件已有内容，请换个文件名或保存位置'));
        } else if (result === 'unverified') {
            reply.reject(new Error('无法确认文件为空，请换个文件名或保存位置'));
        } else if (result === 'format') {
            reply.reject(new Error('不支持此音频格式，或文件扩展名与音频格式不符'));
        } else reply.reject(new Error('音频未能完整保存，请检查保存位置和可用空间后重试'));
    };

    function send(message, expected) {
        return new Promise((resolve, reject) => {
            const reply = pending = {id: message.id, expected, resolve, reject};
            // The document picker can stay open indefinitely.
            if (expected !== 'saved') reply.timer = setTimeout(() => {
                pending = null;
                reject(new Error('音频传输超时，请重试'));
            }, 60000);
            port.postMessage(JSON.stringify(message));
        });
    }

    function encode(slice) {
        return new Promise((resolve, reject) => {
            const reader = new FileReader();
            reader.onerror = reader.onabort = () => reject(new Error('无法读取音频'));
            reader.onload = () => resolve(reader.result.split(',')[1]);
            reader.readAsDataURL(slice);
        });
    }

    async function saveAudio(blob, filename) {
        if (active) throw new Error('正在保存上一条录音');
        if (!(blob instanceof Blob) || !blob.size || typeof filename !== 'string') throw new Error('无效音频');
        const id = Array.from(crypto.getRandomValues(new Uint8Array(16)),
            byte => byte.toString(16).padStart(2, '0')).join('');
        active = true;
        try {
            const mime = blob.type.split(';')[0].trim().toLowerCase();
            await send({id, op:'begin', mime, filename, size:blob.size}, '0');
            for (let offset = 0; offset < blob.size; offset += chunk) {
                const part = blob.slice(offset, offset + chunk);
                const bytes = await encode(part);
                await send({id, op:'write', offset, bytes}, String(offset + part.size));
            }
            return await send({id, op:'finish'}, 'saved');
        } catch (error) {
            clearTimeout(pending?.timer);
            pending = null;
            port.postMessage(JSON.stringify({id, op:'abort'}));
            throw error;
        } finally {
            active = false;
        }
    }
    return {audioDownload:true, saveAudio};
})()
