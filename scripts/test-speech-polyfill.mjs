import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

const source = readFileSync(new URL(
  '../app/src/main/java/com/example/beast_academy_apk/WebViewScripts.kt', import.meta.url,
), 'utf8');
const polyfill = source.match(/val speechPolyfill = """([\s\S]*?)"""/)[1];

function page(main = true) {
  const requests = [], timers = [], handlers = new Map();
  const bridge = {postMessage: payload => requests.push(JSON.parse(payload))};
  const window = {BeastSpeech: bridge, addEventListener: (type, callback) => handlers.set(type, callback)};
  window.top = main ? window : {};
  Object.defineProperty(window, 'speechSynthesis', {configurable: true, get: () => null});
  runInNewContext(polyfill, {window, EventTarget, Event, setTimeout: callback => timers.push(callback)});
  return {
    synthesis: window.speechSynthesis, requests,
    fire: type => handlers.get(type)(),
    reply: (type, id) => bridge.onmessage({data: JSON.stringify({type, id})}),
    flush: () => timers.splice(0).forEach(callback => callback()),
  };
}

const main = page();
const completed = [];
main.synthesis.speak({text: 'first', onend: () => completed.push('first')});
main.synthesis.cancel();
main.synthesis.speak({text: 'second', onend: () => completed.push('second')});
main.reply('cancel', 1);
main.reply('end', 1);
assert.equal(main.synthesis.speaking, true);
main.reply('end', 2);
assert.deepEqual(completed, ['second']);
assert.equal(main.synthesis.speaking, false);
main.flush();
assert.deepEqual(main.requests, [
  {type: 'connect'}, {type: 'speak', id: 1, text: 'first'},
  {type: 'cancel'}, {type: 'speak', id: 2, text: 'second'},
]);

main.synthesis.speak({text: 'leaving', onend: () => completed.push('leaving')});
main.fire('pagehide');
main.reply('end', 3);
assert.deepEqual(completed, ['second']);
assert.equal(main.synthesis.speaking, false);
main.fire('pageshow');
assert.deepEqual(main.requests.slice(-2), [{type: 'disconnect'}, {type: 'connect'}]);
assert.deepEqual(page(false).requests, []);
console.log('Speech polyfill checks passed.');
