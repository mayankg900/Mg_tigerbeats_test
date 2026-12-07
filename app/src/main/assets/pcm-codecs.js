function str2bytes(s) {
  const b = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) b[i] = s.charCodeAt(i) & 0xff;
  return b;
}

/* Encode WAV (16-bit gets TPDF Dither per Principle 3; strictly capped at -1.0 dBTP) */
function pcmWav(buf, bitDepth = 16, title = 'Master Export', stream = null) {
  const numCh = Math.min(2, buf.numberOfChannels);
  const sr = buf.sampleRate, len = buf.length;
  const bytesPer = bitDepth / 8, dataSize = len * numCh * bytesPer;
  const blockAlign = numCh * bytesPer, byteRate = sr * blockAlign;
  const info = [
    ['IART', 'MG Studio DAW V6.0'],
    ['INAM', title],
    ['ICOP', '© MG. All Rights Reserved.']
  ];
  let infoSize = 4;
  const infoChunks = info.map(([id, val]) => {
    const v = str2bytes(val + '\0'); const pad = v.length % 2;
    infoSize += 8 + v.length + pad; return { id, v, pad };
  });
  const total = 12 + 24 + (8 + infoSize) + 8 + dataSize;
  const ab = new ArrayBuffer(total);
  const dv = new DataView(ab);
  let o = 0;
  const wStr = s => { for (let i = 0; i < s.length; i++) dv.setUint8(o++, s.charCodeAt(i)); };
  const wU32 = v => { dv.setUint32(o, v, true); o += 4; };
  const wU16 = v => { dv.setUint16(o, v, true); o += 2; };
  wStr('RIFF'); wU32(total - 8); wStr('WAVE');
  wStr('fmt '); wU32(16); wU16(1); wU16(numCh); wU32(sr); wU32(byteRate); wU16(blockAlign); wU16(bitDepth);
  wStr('LIST'); wU32(infoSize); wStr('INFO');
  for (const c of infoChunks) {
    wStr(c.id); wU32(c.v.length);
    for (let i = 0; i < c.v.length; i++) dv.setUint8(o++, c.v[i]);
    if (c.pad) dv.setUint8(o++, 0);
  }
  wStr('data'); wU32(dataSize);
  const chans = [];
  for (let c = 0; c < numCh; c++) chans.push(buf.getChannelData(c));
  const maxVal = bitDepth === 24 ? 0x7FFFFF : 0x7FFF;
  const minVal = bitDepth === 24 ? -0x800000 : -0x8000;
  // Deterministic PRNG for 16-bit TPDF Dither (r1 - r2)
  let rngState = stream?.rng ?? 0x13579BDF;
  const nextRand = () => {
    rngState = (Math.imul(rngState, 1664525) + 1013904223) >>> 0;
    return rngState / 4294967296;
  };

  for (let i = 0; i < len; i++) {
    for (let c = 0; c < numCh; c++) {
      let s = clamp(chans[c][i], -LIMITER_CEILING_LIN, LIMITER_CEILING_LIN);
      if (bitDepth === 16) {
        // Triangular Probability Density Function (TPDF) Dither of 1 LSB peak-to-peak
        const tpdf = (nextRand() - nextRand()) / 32768.0;
        s = clamp(s + tpdf, -LIMITER_CEILING_LIN, LIMITER_CEILING_LIN);
      }
      let v = Math.round(s < 0 ? s * -minVal : s * maxVal);
      v = clamp(v, minVal, maxVal);
      if (bitDepth === 24) {
        dv.setUint8(o++, v & 0xff); dv.setUint8(o++, (v >> 8) & 0xff); dv.setUint8(o++, (v >> 16) & 0xff);
      } else {
        dv.setInt16(o, v, true); o += 2;
      }
    }
  }
  if (stream) {
    stream.rng = rngState;
    const start = total - dataSize;
    if (stream.offset) return new Uint8Array(ab, start);
    const bytes = stream.frames * blockAlign;
    if (bytes + start > 0xffffffff) throw Error('WAV exceeds RIFF size limit');
    dv.setUint32(4, start + bytes + (bytes % 2) - 8, true);
    dv.setUint32(start - 4, bytes, true);
  }
  return new Blob([ab], { type: 'audio/wav' });
}

/* Inlined Pure-JS Lossless FLAC Encoder (flac.js fallback per P0.6)
   Writes valid RFC 9639 / native FLAC bitstream with CRC-8 & CRC-16 frame checksums */
const FlacJsEncoder = {
  crc8Table: (() => {
    const t = new Uint8Array(256);
    for (let i = 0; i < 256; i++) {
      let c = i;
      for (let k = 0; k < 8; k++) c = (c & 0x80) ? ((c << 1) ^ 0x07) & 0xff : (c << 1) & 0xff;
      t[i] = c;
    }
    return t;
  })(),
  crc16Table: (() => {
    const t = new Uint16Array(256);
    for (let i = 0; i < 256; i++) {
      let c = i << 8;
      for (let k = 0; k < 8; k++) c = (c & 0x8000) ? ((c << 1) ^ 0x8005) & 0xffff : (c << 1) & 0xffff;
      t[i] = c;
    }
    return t;
  })(),
  crc8(bytes, len) {
    let crc = 0;
    for (let i = 0; i < len; i++) crc = this.crc8Table[crc ^ bytes[i]];
    return crc;
  },
  crc16(bytes, len) {
    let crc = 0;
    for (let i = 0; i < len; i++) crc = ((crc << 8) & 0xffff) ^ this.crc16Table[(crc >> 8) ^ bytes[i]];
    return crc;
  },
  writeUtf8Uint(val) {
    if (val < 0x80) return [val];
    if (val < 0x800) return [0xC0 | (val >> 6), 0x80 | (val & 0x3F)];
    if (val < 0x10000) return [0xE0 | (val >> 12), 0x80 | ((val >> 6) & 0x3F), 0x80 | (val & 0x3F)];
    return [0xF0 | (val >> 18), 0x80 | ((val >> 12) & 0x3F), 0x80 | ((val >> 6) & 0x3F), 0x80 | (val & 0x3F)];
  },
  encodeFLAC(audioBuffer, stream = null) {
    const sr = audioBuffer.sampleRate;
    const numCh = Math.min(2, audioBuffer.numberOfChannels);
    const totalSamples = audioBuffer.length;
    const blockSize = 4096;
    const chL = audioBuffer.getChannelData(0);
    const chR = numCh > 1 ? audioBuffer.getChannelData(1) : chL;

    const chunks = [];
    // 1. Magic "fLaC" + STREAMINFO Metadata Block (last=1, type=0, length=34)
    const header = new Uint8Array(42);
    header[0] = 0x66; header[1] = 0x4C; header[2] = 0x61; header[3] = 0x43; // "fLaC"
    header[4] = 0x80; // Last metadata block + type 0 (STREAMINFO)
    header[5] = 0x00; header[6] = 0x00; header[7] = 34;
    // Min/Max block size = 4096
    header[8] = (blockSize >> 8) & 0xff; header[9] = blockSize & 0xff;
    header[10] = (blockSize >> 8) & 0xff; header[11] = blockSize & 0xff;
    // Sample rate (20 bits), channels-1 (3 bits), bps-1=15 (5 bits), totalSamples (36 bits)
    header[18] = (sr >> 12) & 0xff;
    header[19] = (sr >> 4) & 0xff;
    header[20] = ((sr & 0x0f) << 4) | (((numCh - 1) & 0x07) << 1) | ((15 >> 4) & 0x01);
    header[21] = ((15 & 0x0f) << 4) | (Math.floor(totalSamples / 4294967296) & 0x0f);
    header[22] = (totalSamples >>> 24) & 0xff;
    header[23] = (totalSamples >>> 16) & 0xff;
    header[24] = (totalSamples >>> 8) & 0xff;
    header[25] = totalSamples & 0xff;
    if (stream) new DataView(header.buffer).setUint32(22, stream.frames);
    if (!stream?.offset) chunks.push(header);

    // Encode each block as a Verbatim Subframe with CRC-8 & CRC-16
    let frameIndex = stream ? stream.offset / blockSize : 0;
    for (let offset = 0; offset < totalSamples; offset += blockSize) {
      const n = Math.min(blockSize, totalSamples - offset);
      const utf8Frame = this.writeUtf8Uint(frameIndex++);
      // Frame header: sync (0xFFF8), blockSize code 0x07 (16-bit at end of header), sr code 0x0C (16-bit at end)
      const fh = [
        0xFF, 0xF8,
        0x70, // bsCode=7 (16-bit bs-1), srCode=12 (16-bit Hz)
        ((numCh - 1) << 4) | 0x08, // ch assignment, sample size = 16-bit (code 4 -> 0b1000)
        ...utf8Frame,
        ((n - 1) >> 8) & 0xff, (n - 1) & 0xff
      ];
      const fhArr = new Uint8Array(fh.length + 1);
      fhArr.set(fh);
      fhArr[fh.length] = this.crc8(fhArr, fh.length);

      // Subframes: 1 byte header (0x02 = Verbatim subframe, 0 wasted bits) + n * 2 bytes big-endian 16-bit PCM per channel
      const frameBodyLen = fhArr.length + numCh * (1 + n * 2) + 2;
      const frameBuf = new Uint8Array(frameBodyLen);
      frameBuf.set(fhArr, 0);
      let pos = fhArr.length;

      for (let c = 0; c < numCh; c++) {
        frameBuf[pos++] = 0x02; // SUBFRAME_VERBATIM
        const srcCh = c === 0 ? chL : chR;
        for (let i = 0; i < n; i++) {
          const s = clamp(srcCh[offset + i], -LIMITER_CEILING_LIN, LIMITER_CEILING_LIN);
          const pcm = clamp(Math.round(s < 0 ? s * 32768 : s * 32767), -32768, 32767);
          frameBuf[pos++] = (pcm >> 8) & 0xff;
          frameBuf[pos++] = pcm & 0xff;
        }
      }
      const crc16Val = this.crc16(frameBuf, pos);
      frameBuf[pos++] = (crc16Val >> 8) & 0xff;
      frameBuf[pos++] = crc16Val & 0xff;
      chunks.push(frameBuf);
    }
    return new Blob(chunks, { type: 'audio/flac' });
  }
};

if (typeof window !== 'undefined') {
  window.pcmWav = pcmWav;
  window.FlacJsEncoder = FlacJsEncoder;
}

