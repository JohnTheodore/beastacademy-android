import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

test('evaluation exceptions do not publish state or prevent capturing the next target', () => {
  const output = mkdtempSync(join(tmpdir(), 'beast-cdp-mock-'));
  try {
    const mock = `
      globalThis.fetch = async url => ({
        ok: true,
        json: async () => url.pathname === '/json/list' ? ['bad', 'good'].map(id => ({
          id, type: 'page', url: 'https://beastacademy.com/school',
          webSocketDebuggerUrl: 'ws://localhost/stub/' + id
        })) : {Browser: 'mock'}
      });
      globalThis.WebSocket = class {
        constructor(url) {
          this.url = url;
          queueMicrotask(() => this.onopen());
        }
        send(raw) {
          const {id, method} = JSON.parse(raw);
          if (method !== 'Runtime.evaluate') throw Error(method);
          const result = this.url.pathname.endsWith('/bad')
            ? {exceptionDetails: {text: 'evaluation rejected'}}
            : {result: {value: {timeOrigin: 42}}};
          queueMicrotask(() => this.onmessage({data: JSON.stringify({id, result})}));
        }
        close() {}
      };
    `;
    const script = fileURLToPath(new URL('./capture-webview-state.mjs', import.meta.url));
    const result = spawnSync(process.execPath, [
      '--import', `data:text/javascript,${encodeURIComponent(mock)}`,
      script, 'http://127.0.0.1:9999', output,
    ], {encoding: 'utf8'});
    assert.equal(result.status, 1);
    assert.match(result.stdout, /Target bad:.*evaluation rejected/);
    assert.deepEqual(readdirSync(output).sort(), ['cdp-state-good.json', 'cdp-targets.json', 'cdp-version.json']);
    const state = JSON.parse(readFileSync(join(output, 'cdp-state-good.json'), 'utf8'));
    assert.equal(state.result.value.timeOrigin, 42);
  } finally {
    rmSync(output, {recursive: true, force: true});
  }
});
