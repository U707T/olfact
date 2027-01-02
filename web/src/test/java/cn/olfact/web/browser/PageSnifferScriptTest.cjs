// node --test web/src/test/java/cn/olfact/web/browser/PageSnifferScriptTest.cjs
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const source = fs.readFileSync(path.resolve(__dirname,
  '../../../../../../main/java/cn/olfact/web/browser/PageSnifferScript.kt'), 'utf8');
const script = source.split('private val SCRIPT: String = """')[1].split('"""')[0]
  .replace('__IFACE__', '"bridge"').replace('__CAP__', '"cap"')
  .replace(/__\w+_EXTS__/g, '[]')
  .replace('${PageSnifferBridge.MAX_ITEMS_PER_REPORT}', '64')
  .replace('${PageSnifferBridge.MAX_PAYLOAD_CHARS}', '131072');

function page() {
  const nodes = {}, entries = [], timers = [], rows = [];
  let scan;
  let queryCount = 0;
  const context = {
    URL: class extends URL {}, location: {href: 'https://example.test/'},
    performance: {getEntriesByType: () => entries},
    document: {hidden: false, querySelectorAll: selector => {
      queryCount++;
      return nodes[selector] || [];
    }, addEventListener() {}},
    bridge: {report(cap, data) {
      const batch = JSON.parse(data);
      if (data.length <= 131072 && batch.length <= 64) rows.push(...batch);
    }},
    addEventListener() {}, setInterval(fn) { scan = fn; },
    setTimeout(fn, ms) { if (ms === 600) timers.push(fn); return 1; }
  };
  context.top = context.window = context;
  vm.runInNewContext(script, context);
  return {nodes, entries, context, queries: () => queryCount, run() {
    scan();
    for (let i = 0; timers.length; i++) {
      assert.ok(i < 100, 'queue did not drain');
      timers.shift()();
    }
    return rows.splice(0);
  }};
}

test('DOM adds late duration and download title once, retaining earlier fields', () => {
  const {nodes, run} = page();
  const video = {src: '/clip'};
  nodes['video, audio'] = [video];
  assert.equal(run().length, 1);
  assert.equal(run().length, 0);
  video.duration = 12;
  assert.equal(run()[0].duration, 12000);
  nodes['a[href], area[href]'] = [{href: video.src, hasAttribute: () => true, getAttribute: () => 'clip.mp4'}];
  const [item] = run();
  assert.equal(item.title, 'clip.mp4');
  assert.equal(item.duration, 12000);
  assert.equal(item.kind, 'video');
  assert.equal(item.pageUrl, 'https://example.test/');
  assert.equal(run().length, 0);
});

test('missing bridge and hidden document skip DOM queries and reports, then resume in place', () => {
  const p = page();
  p.nodes['video, audio'] = [{src: '/first'}];
  assert.equal(p.run().length, 1);
  const bridge = p.context.bridge;
  p.context.bridge = undefined;
  p.entries.push({name: '/while-disabled'});
  const queries = p.queries();
  assert.equal(p.run().length, 0);
  assert.equal(p.queries(), queries);

  p.context.bridge = bridge;
  p.context.document.hidden = true;
  p.entries.push({name: '/while-hidden'});
  assert.equal(p.run().length, 0);
  assert.equal(p.queries(), queries);

  p.context.document.hidden = false;
  const rows = p.run();
  assert.deepEqual(rows.map(row => row.url), [
    'https://example.test/while-disabled',
    'https://example.test/while-hidden'
  ]);
  assert.ok(p.queries() > queries);
});

test('full queue retries DOM and performance entries and splits long batches', () => {
  const {nodes, entries, run} = page();
  for (let i = 0; i < 401; i++) entries.push({name: '/' + i + 'a'.repeat(3000)});
  nodes['video, audio'] = [{src: '/clip'}];
  assert.equal(run().length, 400);
  assert.deepEqual(run().map(row => row.by), ['perf', 'dom']);
  assert.equal(run().length, 0);
});

test('long lived DOM forgets the oldest URL without losing recent ones', () => {
  const {nodes, run} = page();
  for (let i = 0; i < 13; i++) {
    nodes['img, picture source, input[type=image]'] = Array.from({length: 200}, (_, j) => ({src: '/' + (200 * i + j)}));
    assert.equal(run().length, 200);
  }
  nodes['img, picture source, input[type=image]'] = [{src: '/0'}, {src: '/2599'}];
  assert.deepEqual(run().map(row => row.url), ['https://example.test/0']);
});
