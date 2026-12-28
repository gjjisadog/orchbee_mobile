"use strict";
(() => {
  const host = document.getElementById("terminal");
  const bytes = new TextEncoder();
  let term, viewId, epoch, stream, pending;
  let incoming = 0n, outgoing = 0n, generation = 0;
  let busy = false, readOnly = true;

  const exact = (obj, keys) => obj && typeof obj === "object" && !Array.isArray(obj) &&
    Object.keys(obj).sort().join(" ") === keys && Object.keys(obj).every(k => !k.includes(" "));
  const id = s => typeof s === "string" && s.length && !/\p{Cc}/u.test(s);
  const dec = s => typeof s === "string" && /^(0|[1-9][0-9]{0,19})$/.test(s) && BigInt(s) < 2n**64n;
  const dim = n => Number.isInteger(n) && n >= 1 && n <= 4096;
  const grid = (w, h) => dim(w) && dim(h) && w*h <= 262144;
  const style = p => ["light","dark"].includes(p.theme) && typeof p.fontSp === "number" &&
    p.fontSp >= 10 && p.fontSp <= 24;

  function send(type, payload) {
    window.Orchbee.postMessage(JSON.stringify({v:1, viewId, epoch, seq:String(++outgoing), type, payload}));
  }

  function suggest() {
    const rect = host.querySelector(".xterm-screen")?.getBoundingClientRect();
    if (!rect?.width || !rect.height) return;
    const cols = Math.floor(innerWidth * term.cols / rect.width);
    const rows = Math.floor(innerHeight * term.rows / rect.height);
    if (grid(cols, rows)) send("grid", {cols, rows});
  }

  function applyStyle(p) {
    term.options.fontSize = p.fontSp;
    term.options.fontFamily = '"JetBrains Mono", ui-monospace, "Roboto Mono", monospace';
    const theme = p.theme === "light" ? {
      background:"#00000000", foreground:"#141414", cursor:"#0D6A7D", cursorAccent:"#FFFFFF",
      black:"#141414", red:"#B33132", green:"#16703A", yellow:"#895900",
      blue:"#245DA9", magenta:"#873C91", cyan:"#0D6A7D", white:"#68696C",
      brightBlack:"#61656A", brightRed:"#CA3936", brightGreen:"#008338", brightYellow:"#A26800",
      brightBlue:"#126BC2", brightMagenta:"#A33C96", brightCyan:"#007984", brightWhite:"#484A4C",
    } : {
      background:"#00000000", foreground:"#E4E4E6", cursor:"#FFD236", cursorAccent:"#0A0A0A",
      black:"#141416", red:"#FF5F57", green:"#28C840", yellow:"#FEBC2E",
      blue:"#72A7F7", magenta:"#CF93E5", cyan:"#58C1CB", white:"#E4E4E6",
      brightBlack:"#888A8B", brightRed:"#FF8982", brightGreen:"#77E28A", brightYellow:"#FFD236",
      brightBlue:"#9AC5FF", brightMagenta:"#E8AEFF", brightCyan:"#88DDE7", brightWhite:"#FFFFFF",
    };
    document.body.style.background = theme.background;
    term.options.theme = theme;
  }

  function init(p) {
    term = new Terminal({cols:p.cols, rows:p.rows, scrollback:0, disableStdin:true, allowTransparency:true,
      allowProposedApi:true, linkHandler:{activate() {}}});
    applyStyle(p);
    term.open(host);
    for (const osc of [8,52]) term.parser.registerOscHandler(osc, () => true);
    // onData includes terminal replies. Only trusted keyboard events may produce input.
    term.onKey(({key, domEvent}) => {
      if (!readOnly && domEvent.isTrusted && !domEvent.isComposing && key && bytes.encode(key).length <= 16384)
        send("input", {text:key});
    });
    host.addEventListener("wheel", e => {
      if (readOnly || !e.isTrusted || !e.deltaY) return;
      e.preventDefault();
      send("scroll", {direction:e.deltaY < 0 ? "up" : "down", lines:Math.min(100, Math.ceil(Math.abs(e.deltaY)/16))});
    }, {passive:false});
    host.addEventListener("pointerup", e => {
      if (!e.isTrusted) return;
      const text = term.getSelection();
      if (text && bytes.encode(text).length <= 65536) send("selection", {text});
    });
    new ResizeObserver(suggest).observe(document.documentElement);
    send("ready", {});
    suggest();
  }

  function valid(p) {
    if (!exact(p, "screen streamId") || !id(p.streamId)) return false;
    const s = p.screen;
    const base = "bytes encoding full generation height revision sequence";
    if (!(exact(s, base + " width") ||
        (exact(s, base + " sourceHeight sourceWidth width") && grid(s.sourceWidth,s.sourceHeight)) ||
        (exact(s, base + " startRow totalRows width") && dec(s.startRow) && dec(s.totalRows)))) return false;
    return s.encoding === "ansi" && s.full === true && grid(s.width,s.height) &&
      dec(s.generation) && dec(s.revision) && dec(s.sequence) &&
      typeof s.bytes === "string" && s.bytes.length <= 8388608 && btoa(atob(s.bytes)) === s.bytes;
  }

  function reset() {
    generation++;
    pending = stream = undefined;
    term.reset();
  }

  function render(p) {
    if (stream !== p.streamId) { reset(); stream = p.streamId; }
    if (busy) { pending = p; return; }
    busy = true;
    const ticket = generation, s = p.screen;
    term.resize(s.width, s.height);
    term.reset();
    const content = atob(s.bytes);
    const data = new Uint8Array(content.length + 8);
    data.set([24,27,91,50,74,27,91,72]); // CAN, erase display, home
    for (let i=0; i<content.length; i++) data[i+8] = content.charCodeAt(i);
    term.write(data, () => {
      busy = false;
      if (ticket === generation) window.scrollTo(window.scrollX, document.body.scrollHeight);
      if (ticket === generation) send("rendered", {streamId:p.streamId, sequence:s.sequence});
      else term.reset();
      const next = pending;
      pending = undefined;
      if (next) render(next);
    });
  }

  window.addEventListener("message", event => {
    try {
      if (typeof event.data !== "string") return;
      const m = JSON.parse(event.data);
      if (!exact(m, "epoch payload seq type v viewId") || m.v !== 1 || !id(m.viewId) ||
          !dec(m.epoch) || !dec(m.seq) || BigInt(m.seq) <= incoming) return;
      const p = m.payload;
      if (!term) {
        if (m.type !== "init" || !exact(p,"cols fontSp rows theme") || !grid(p.cols,p.rows) || !style(p)) return;
        viewId = m.viewId;
        epoch = m.epoch;
        init(p);
      } else {
        if (viewId !== m.viewId || epoch !== m.epoch) return;
        if (m.type === "screen" && valid(p)) render(p);
        else if (m.type === "reset" && exact(p,"")) reset();
        else if (m.type === "style" && exact(p,"fontSp theme") && style(p)) { applyStyle(p); suggest(); }
        else if (m.type === "mode" && exact(p,"readOnly") && typeof p.readOnly === "boolean") {
          term.options.disableStdin = readOnly = p.readOnly;
        } else return;
      }
      incoming = BigInt(m.seq);
    } catch { /* Drop malformed envelopes without logging terminal data. */ }
  });
})();
