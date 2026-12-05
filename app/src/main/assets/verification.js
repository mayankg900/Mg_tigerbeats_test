function applyTruePeakLimiterJS(buf, ceilingDb = -1.0, reuseInput = false) {
  const sr = buf.sampleRate;
  const n = buf.length;
  const numCh = buf.numberOfChannels;
  const inL = buf.getChannelData(0);
  const inR = numCh > 1 ? buf.getChannelData(1) : inL;
  const out = reuseInput ? buf : new AudioBuffer({ length: n, numberOfChannels: numCh, sampleRate: sr });
  const outL = out.getChannelData(0);
  const outR = numCh > 1 ? out.getChannelData(1) : null;

  const p1Taps = new Float32Array([-0.0033, 0.0145, -0.0428, 0.1124, -0.2642, 0.8992, 0.3715, -0.1235, 0.0492, -0.0178, 0.0051, -0.0003]);
  const p2Taps = new Float32Array([-0.0042, 0.0188, -0.0568, 0.1538, -0.3852, 0.7736, 0.7736, -0.3852, 0.1538, -0.0568, 0.0188, -0.0042]);
  const p3Taps = new Float32Array([-0.0003, 0.0051, -0.0178, 0.0492, -0.1235, 0.3715, 0.8992, -0.2642, 0.1124, -0.0428, 0.0145, -0.0033]);
  const norm = t => { let s = 0; for (let i = 0; i < t.length; i++) s += t[i]; for (let i = 0; i < t.length; i++) t[i] /= s; };
  norm(p1Taps); norm(p2Taps); norm(p3Taps);

  const detect4x = (hist, pos, s) => {
    hist[pos] = s;
    let pk = Math.abs(s), v1 = 0, v2 = 0, v3 = 0;
    for (let k = 0; k < 12; k++) {
      const h = hist[(pos - k + 16) & 15];
      v1 += h * p1Taps[k]; v2 += h * p2Taps[k]; v3 += h * p3Taps[k];
    }
    const a1 = Math.abs(v1), a2 = Math.abs(v2), a3 = Math.abs(v3);
    if (a1 > pk) pk = a1; if (a2 > pk) pk = a2; if (a3 > pk) pk = a3;
    return pk;
  };

  const ceil = Math.pow(10, ceilingDb / 20);
  const la = Math.max(16, Math.round(0.002 * sr));
  const bufSize = 512, mask = bufSize - 1;
  const delayL = new Float32Array(bufSize);
  const delayR = new Float32Array(bufSize);
  const reqGainBuf = new Float32Array(bufSize);
  reqGainBuf.fill(1.0);
  let writeIdx = 0, histPos = 0, envGain = 1.0;
  const histL = new Float32Array(16), histR = new Float32Array(16);
  const relCoef = Math.exp(-1.0 / (0.050 * sr));

  // Run n + la samples so lookahead latency is compensated in offline files
  for (let i = 0; i < n + la; i++) {
    const sL = i < n ? inL[i] : 0;
    const sR = i < n ? inR[i] : 0;
    histPos = (histPos + 1) & 15;
    const tpL = detect4x(histL, histPos, sL);
    const tpR = detect4x(histR, histPos, sR);
    const tp = tpL > tpR ? tpL : tpR;
    const reqG = tp > ceil ? (ceil / tp) : 1.0;

    const wIdx = writeIdx;
    delayL[wIdx] = sL;
    delayR[wIdx] = sR;
    reqGainBuf[wIdx] = reqG;
    const rIdx = (wIdx - la + bufSize) & mask;
    writeIdx = (wIdx + 1) & mask;

    let minReq = reqGainBuf[rIdx];
    if (reqG < minReq) minReq = reqG;
    const m1 = reqGainBuf[(rIdx + (la >> 2)) & mask];
    const m2 = reqGainBuf[(rIdx + (la >> 1)) & mask];
    const m3 = reqGainBuf[(rIdx + ((la * 3) >> 2)) & mask];
    if (m1 < minReq) minReq = m1;
    if (m2 < minReq) minReq = m2;
    if (m3 < minReq) minReq = m3;

    if (minReq < envGain) {
      const maxDrop = Math.max(0.0001, (envGain - minReq) * 0.25);
      envGain = Math.max(minReq, envGain - maxDrop);
    } else {
      envGain = minReq + relCoef * (envGain - minReq);
    }
    const readReq = reqGainBuf[rIdx];
    if (envGain > readReq) envGain = readReq;

    if (i >= la) {
      const outIdx = i - la;
      let yL = delayL[rIdx] * envGain;
      let yR = delayR[rIdx] * envGain;
      if (yL > ceil) yL = ceil; else if (yL < -ceil) yL = -ceil;
      if (yR > ceil) yR = ceil; else if (yR < -ceil) yR = -ceil;
      outL[outIdx] = yL;
      if (outR) outR[outIdx] = yR;
    }
  }
  // Second-stage inter-sample true-peak verification & micro-trim so 4x oversampled true peak never exceeds ceilingDb
  const postTpDb = measureTruePeakDbTP(out);
  if (postTpDb > ceilingDb) {
    const trimLin = Math.pow(10, (ceilingDb - postTpDb - 0.01) / 20);
    for (let c = 0; c < numCh; c++) {
      const ch = out.getChannelData(c);
      for (let i = 0; i < n; i++) ch[i] *= trimLin;
    }
  }
  return out;
}

/* Measure 4x Oversampled True Peak (dBTP) of an AudioBuffer */
function measureTruePeakDbTP(buf) {
  if (!buf) return -120;
  const p1Taps = new Float32Array([-0.0033, 0.0145, -0.0428, 0.1124, -0.2642, 0.8992, 0.3715, -0.1235, 0.0492, -0.0178, 0.0051, -0.0003]);
  const p2Taps = new Float32Array([-0.0042, 0.0188, -0.0568, 0.1538, -0.3852, 0.7736, 0.7736, -0.3852, 0.1538, -0.0568, 0.0188, -0.0042]);
  const p3Taps = new Float32Array([-0.0003, 0.0051, -0.0178, 0.0492, -0.1235, 0.3715, 0.8992, -0.2642, 0.1124, -0.0428, 0.0145, -0.0033]);
  const norm = t => { let s = 0; for (let i = 0; i < t.length; i++) s += t[i]; for (let i = 0; i < t.length; i++) t[i] /= s; };
  norm(p1Taps); norm(p2Taps); norm(p3Taps);

  let maxTp = 0;
  for (let c = 0; c < buf.numberOfChannels; c++) {
    const ch = buf.getChannelData(c);
    const hist = new Float32Array(16);
    let pos = 0;
    for (let i = 0; i < ch.length; i++) {
      pos = (pos + 1) & 15;
      const s = ch[i];
      hist[pos] = s;
      const a0 = Math.abs(s);
      if (a0 > maxTp) maxTp = a0;
      let v1 = 0, v2 = 0, v3 = 0;
      for (let k = 0; k < 12; k++) {
        const h = hist[(pos - k + 16) & 15];
        v1 += h * p1Taps[k]; v2 += h * p2Taps[k]; v3 += h * p3Taps[k];
      }
      const a1 = Math.abs(v1), a2 = Math.abs(v2), a3 = Math.abs(v3);
      if (a1 > maxTp) maxTp = a1;
      if (a2 > maxTp) maxTp = a2;
      if (a3 > maxTp) maxTp = a3;
    }
  }
  return linToDb(maxTp);
}
