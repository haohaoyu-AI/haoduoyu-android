import assert from 'node:assert/strict';
import {isAbsolute, resolve, sep} from 'node:path';
import {pathToFileURL} from 'node:url';

// Read-only local backend source for portable contract checks. Never a URL.
const supplied = process.env.HAODUOYU_BACKEND_ROOT;
if (supplied) assert.ok(isAbsolute(supplied) && !/^[a-z]+:\/\//i.test(supplied),
  'HAODUOYU_BACKEND_ROOT must name an existing absolute local backend directory');
const base = supplied ? pathToFileURL(resolve(supplied) + sep) : new URL('../../', import.meta.url);
export const backendUrl = relative => {
  assert.ok(!relative.startsWith('/') && !relative.split('/').includes('..'));
  return new URL(relative, base);
};
