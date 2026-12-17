import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import test from 'node:test';
import {chromium} from 'playwright';

const source = readFileSync(new URL(
  '../app/src/main/java/com/example/beast_academy_apk/WebViewScripts.kt', import.meta.url,
), 'utf8');
const pause = source.match(/val pauseAudio = """([\s\S]*?)"""/)[1];
const lifecycle = source.match(/val audioLifecycle = """([\s\S]*?)"""/)[1].replace('$pauseAudio', pause);

test('Web Audio suspends without a global Howler.pause and resumes on interaction', async t => {
  const browser = await chromium.launch({args: ['--autoplay-policy=no-user-gesture-required']});
  t.after(() => browser.close());
  const page = await browser.newPage({hasTouch: true});
  await page.evaluate(async () => {
    window.Howler = {ctx: new AudioContext()};
    await Howler.ctx.resume();
  });
  await page.addScriptTag({content: lifecycle});
  const state = () => page.evaluate(() => Howler.ctx.state);
  assert.equal(await state(), 'running');
  for (const input of [() => page.touchscreen.tap(10, 10), () => page.mouse.click(10, 10)]) {
    await page.evaluate(pause);
    await page.waitForFunction(() => Howler.ctx.state === 'suspended', null, {timeout: 3000});
    await page.evaluate(pause);
    assert.equal(await state(), 'suspended');
    await input();
    await page.waitForFunction(() => Howler.ctx.state === 'running', null, {timeout: 3000});
  }
});
