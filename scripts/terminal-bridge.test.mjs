import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { runInNewContext } from "node:vm";

test("terminal accepts only current messages, coalesces frames and never echoes output", () => {
  const source = readFileSync(new URL("../apps/android/app/src/main/assets/terminal/terminal-bridge.js", import.meta.url), "utf8");
  const fixtures = JSON.parse(readFileSync(new URL("../packages/protocol/fixtures/webview-bridge.v1.json", import.meta.url)));
  const messages = [], writes = [];
  let receive, onKey, options;
  class Terminal {
    constructor(config) { this.options = options = config; }
    parser = { registerOscHandler() {} };
    open() {}
    resize() {}
    reset() {}
    onKey(fn) { onKey = fn; }
    write(data, done) { writes.push({data, done}); }
  }
  const host = {addEventListener() {}, querySelector() {}};
  runInNewContext(source, {
    TextEncoder, Terminal, atob, btoa,
    ResizeObserver: class { observe() {} },
    document: {getElementById: () => host, body: {style:{}}},
    window: {
      scrollTo() {},
      addEventListener(_, fn) { receive = msg => fn({data: JSON.stringify(msg)}); },
      Orchbee: {postMessage(data) { messages.push(JSON.parse(data)); }},
    },
  });
  const [init,,, ,screen,,mode] = fixtures;
  receive(init);
  receive({...mode, seq:"2"});
  for (const invalid of [{v:2}, {epoch:"4"}, {viewId:"right"}, {seq:"2"}, {type:"other"}])
    receive({...screen, ...invalid});
  for (const invalid of [{width:4097}, {height:0}, {bytes:"!"}, {full:false}])
    receive({...screen, payload:{...screen.payload, screen:{...screen.payload.screen,...invalid}}});
  assert.equal(writes.length, 0);
  assert.equal(options.allowTransparency, true);
  assert.equal(options.theme.background, "#00000000");
  assert.equal(options.theme.cursor, "#FFD236");
  receive({...fixtures[3], payload:{fontSp:13, theme:"light"}});
  assert.equal(options.theme.background, "#00000000");
  assert.equal(options.theme.cursor, "#0D6A7D");
  assert.equal(options.fontSize, 13);
  for (const seq of ["5", "6", "7"]) {
    const bytes = btoa("\x1b]52;c;YQ==\x07\x1b[6n" + seq);
    receive({...screen, seq, payload:{...screen.payload, screen:{...screen.payload.screen, sequence:seq, bytes}}});
  }
  assert.equal(writes.length, 1);
  writes[0].done();
  assert.equal(writes.length, 2);
  assert.equal(writes[1].data.at(-1), "7".charCodeAt(0));
  receive(fixtures.at(-1));
  writes[1].done();
  assert.deepEqual(messages.map(m => m.type), ["ready", "rendered"]);
  onKey({key:"x", domEvent:{isTrusted:false}});
  onKey({key:"字".repeat(5462), domEvent:{isTrusted:true}});
  assert.equal(messages.length, 2);
  onKey({key:"字", domEvent:{isTrusted:true}});
  assert.equal(messages.at(-1).payload.text, "字");
});
