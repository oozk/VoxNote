// Hands the microphone's sound to the page in blocks of a tenth of a second.
registerProcessor('capture', class extends AudioWorkletProcessor {
  constructor() { super(); this.b = new Float32Array(1600); this.n = 0; }
  process([input]) {
    const c = input[0];
    if (c) for (let i = 0; i < c.length; i++) {
      this.b[this.n++] = c[i];
      if (this.n === 1600) { this.port.postMessage(this.b); this.b = new Float32Array(1600); this.n = 0; }
    }
    return true;
  }
});
