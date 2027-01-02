// Runs TinyASR beside the page, so the page stays responsive. Audio comes in as 16 kHz mono float blocks.
let x, mem, models = 0, session = 0, pack = null, queue = [], pumping = false, run = 0;
let heard = 0, worked = 0;
const enc = new TextEncoder(), dec = new TextDecoder();

function put(bytes) {
  const p = x.tinylid_alloc(bytes.length);
  if (!p) throw new Error('This PC has too little free memory for the browser.');
  new Uint8Array(mem.buffer).set(bytes, p);
  return p;
}
const putText = s => { const b = enc.encode(s + '\0'); return [put(b), b.length]; };
function text(p) {
  if (!p) return '';
  const u = new Uint8Array(mem.buffer);
  let e = p;
  while (u[e]) e++;
  return dec.decode(u.slice(p, e));
}
function withError(call) {
  const e = put(new Uint8Array(512));
  const r = call(e, 512), why = r ? '' : text(e);
  x.tinylid_dealloc(e, 512);
  if (!r) throw new Error(why || 'The speech engine could not start.');
  return r;
}

async function init(builds) {
  let error;
  for (const b of builds) {            // fastest first; older browsers take the second
    try {
      const { instance } = await WebAssembly.instantiate(b, { env: { now: () => performance.now() / 1000 } });
      x = instance.exports; mem = x.memory;
      return;
    } catch (e) { error = e; }
  }
  throw error;
}

function load(name, asr, vad) {
  stop();
  if (models) { x.tinyasr_free(models); models = 0; }
  const a = put(asr), v = put(vad);
  try { models = withError((e, n) => x.tinyasr_load(a, asr.length, v, vad.length, e, n)); }
  finally { x.tinylid_dealloc(a, asr.length); x.tinylid_dealloc(v, vad.length); }
  pack = name;
}

function setWords(words) {
  if (!session) return;
  const [p, n] = putText(words.join('\n'));
  x.tinyasr_session_set_phrases(session, p, 1.3);
  x.tinylid_dealloc(p, n);
}

function start(m) {
  stop();
  const [l, n] = putText(m.lang);
  try { session = withError((e, k) => x.vox_session_new(models, l, 1, e, k)   /* low CPU, as the phone app does */); }
  finally { x.tinylid_dealloc(l, n); }
  setWords(m.words);
  run = m.run; heard = worked = 0; queue = [];
}

function stop() { if (session) { x.tinyasr_session_free(session); session = 0; } queue = []; }

function timed(call) {
  const t = performance.now();
  const events = JSON.parse(text(call()) || '[]');
  worked += (performance.now() - t) / 1000;
  return events;
}

function pump() {
  pumping = false;
  if (!session || !queue.length) return;
  // everything that waited goes in at once, at most a second at a time
  let n = 0, k = 0;
  while (k < queue.length && n < 16000) n += queue[k++].length;
  const pcm = new Float32Array(n);
  let o = 0;
  for (const b of queue.splice(0, k)) { pcm.set(b, o); o += b.length; }
  const p = put(new Uint8Array(pcm.buffer));
  const events = timed(() => x.tinyasr_session_push(session, p, n));
  x.tinylid_dealloc(p, n * 4);
  heard += n / 16000;
  postMessage({ type: 'events', run, events, heard, worked });
  later();
}
function later() { if (!pumping && queue.length) { pumping = true; setTimeout(pump); } }

onmessage = async ({ data: m }) => {
  try {
    if (m.type === 'init') { await init(m.builds); postMessage({ type: 'ready' }); }
    else if (m.type === 'load') { const t = performance.now(); load(m.name, m.asr, m.vad); postMessage({ type: 'loaded', name: pack, ms: performance.now() - t }); }
    else if (m.type === 'start') { start(m); postMessage({ type: 'started', run }); }
    else if (m.type === 'words') setWords(m.words);
    else if (m.type === 'pcm') { if (session && m.run === run) { queue.push(m.pcm); later(); } }
    else if (m.type === 'finish') {
      if (!session || m.run !== run) return;
      while (queue.length) pump();
      const events = timed(() => x.tinyasr_session_finish(session));
      postMessage({ type: 'events', run, events, heard, worked });
      stop();
      postMessage({ type: 'finished', run });
    }
  } catch (e) { postMessage({ type: 'error', message: String(e && e.message || e) }); }
};
