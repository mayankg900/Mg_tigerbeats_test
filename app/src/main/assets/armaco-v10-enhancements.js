(() => {
  'use strict';

  // Apply adaptive low-RAM guard class automatically on constrained audio devices
  try {
    if (window.AndroidBridge && window.AndroidBridge.isLowRamAudioDevice && window.AndroidBridge.isLowRamAudioDevice()) {
      document.documentElement.classList.add('low-ram-guard');
    }
    if (window.AndroidBridge && window.AndroidBridge.isSoftwareRenderMode && window.AndroidBridge.isSoftwareRenderMode()) {
      document.documentElement.classList.add('gpu-blur-safe');
    }
  } catch (_) {}

  // Restore Hyper Liquid FX ("Crazy Mode") preference (enabled by default unless low-RAM guard is active)
  try {
    const savedHyper = localStorage.getItem('armaco_hyper_liquid_fx');
    const shouldEnableHyper = savedHyper === null
      ? !document.documentElement.classList.contains('low-ram-guard')
      : savedHyper === '1';
    document.documentElement.classList.toggle('hyper-liquid-fx', shouldEnableHyper);
  } catch (_) {}

  // 1. Resilient ad-free YouTube stream resolver backed by MainActivity's multi-node Piped/Invidious/InnerTube pool
  window.ArmacoYouTubeV10 = {
    resolveBestAudioStream(videoId) {
      if (!window.AndroidBridge || !window.AndroidBridge.resolveYouTubeAudioStreamJson) return null;
      try {
        const raw = window.AndroidBridge.resolveYouTubeAudioStreamJson(String(videoId || ''));
        const data = JSON.parse(raw || '{}');
        const streams = (data.audioStreams || []).slice().sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0));
        if (!streams.length || !streams[0].url) return null;
        return {
          title: data.title || 'YouTube Track',
          uploader: data.uploader || 'YouTube',
          thumbnail: data.thumbnailUrl || '',
          bitrate: streams[0].bitrate || 0,
          mimeType: streams[0].mimeType || 'audio/mp4',
          gateway: data.gateway || 'Piped Pool',
          directUrl: streams[0].url,
          proxiedUrl: 'https://appassets.androidplatform.net/__cors_proxy__?url=' + encodeURIComponent(streams[0].url)
        };
      } catch (_) {
        return null;
      }
    }
  };

  // 2. Sakuro-inspired toggleable Stats HUD & Adaptive Low-RAM Status Pill
  function initSakuroStatsHud() {
    if (document.getElementById('armacoStatsHud')) return;
    const hud = document.createElement('div');
    hud.id = 'armacoStatsHud';
    hud.setAttribute('aria-live', 'polite');
    hud.style.cssText = [
      'position:fixed', 'top:58px', 'right:12px', 'z-index:60', 'display:none',
      'background:rgba(7,9,14,0.86)', 'border:1px solid rgba(var(--liquid-rim),0.42)',
      'border-radius:10px', 'padding:8px 10px', 'font:11px/1.45 "JetBrains Mono",monospace',
      'color:#d4fffa', 'pointer-events:none', 'max-width:255px'
    ].join(';');
    document.body.appendChild(hud);

    let hudTimer = null;
    window.toggleArmacoStatsHud = (force) => {
      const show = typeof force === 'boolean' ? force : hud.style.display === 'none';
      hud.style.display = show ? 'block' : 'none';
      if (hudTimer) {
        clearInterval(hudTimer);
        hudTimer = null;
      }
      if (show) {
        updateHud();
        hudTimer = setInterval(updateHud, 1500);
      }
      return show;
    };

    function formatCacheMb(bytes) {
      if (!Number.isFinite(bytes) || bytes <= 0) return '0.0 MB';
      return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
    }

    function updateHud() {
      if (hud.style.display === 'none' || document.hidden) return;
      const lowRam = document.documentElement.classList.contains('low-ram-guard') ||
        (window.AndroidBridge && window.AndroidBridge.isLowRamAudioDevice && window.AndroidBridge.isLowRamAudioDevice());
      const hp = (window.AndroidBridge && window.AndroidBridge.getConnectedHeadphoneType)
        ? window.AndroidBridge.getConnectedHeadphoneType() : 'web';
      const fps = document.getElementById('fpsLabel')?.textContent || '60 FPS';
      const cacheBytes = (window.AndroidBridge && window.AndroidBridge.getCacheBytes)
        ? Number(window.AndroidBridge.getCacheBytes()) : 0;
      const theme = (window.AndroidBridge && window.AndroidBridge.getSavedStudioTheme)
        ? window.AndroidBridge.getSavedStudioTheme() : 'dark';
      const hyper = document.documentElement.classList.contains('hyper-liquid-fx');
      hud.textContent =
        `ENGINE : ARMaco V10.5\n` +
        `OUTPUT : ${String(hp).toUpperCase()}\n` +
        `RENDER : ${fps}\n` +
        `THEME  : ${String(theme).toUpperCase()}\n` +
        `CACHE  : ${formatCacheMb(cacheBytes)}\n` +
        `VISUAL : ${lowRam ? 'L1 Low-RAM Guard' : (hyper ? 'Hyper Liquid 3D' : 'Liquid 3D')}`;
    }
  }

  // 3. Live AlgerMusicPlayer-style 2px progress rail synced to seek slider
  function wireMiniPlayerProgressRail() {
    const syncRail = () => {
      if (document.hidden) return;
      const mini = document.getElementById('v7MiniPlayer');
      const slider = document.getElementById('v7SeekSlider');
      if (!mini || !slider || mini.classList.contains('hidden')) return;
      const max = Number(slider.max) || 1000;
      const val = Number(slider.value) || 0;
      const pct = Math.max(0, Math.min(100, (val / max) * 100));
      mini.style.setProperty('--v10-progress', pct.toFixed(2) + '%');
    };
    const slider = document.getElementById('v7SeekSlider');
    if (slider) {
      slider.addEventListener('input', syncRail);
      slider.addEventListener('change', syncRail);
    }
    setInterval(syncRail, 650);
  }

  // 4. Just Player-style long-press (650ms) on Settings gear opens Stats HUD cleanly without firing click
  function wireShortcuts() {
    const gear = document.getElementById('btnSettingsPrimary');
    if (!gear || gear.dataset.v10HudWired === '1') return;
    gear.dataset.v10HudWired = '1';
    let pressTimer = null;
    let suppressNextClick = false;

    gear.addEventListener('pointerdown', () => {
      suppressNextClick = false;
      pressTimer = setTimeout(() => {
        pressTimer = null;
        suppressNextClick = true;
        if (window.toggleArmacoStatsHud) window.toggleArmacoStatsHud();
      }, 650);
    });

    const cancel = () => {
      if (pressTimer) {
        clearTimeout(pressTimer);
        pressTimer = null;
      }
    };
    gear.addEventListener('pointerup', cancel);
    gear.addEventListener('pointerleave', cancel);
    gear.addEventListener('pointercancel', cancel);
    gear.addEventListener('click', (e) => {
      if (suppressNextClick) {
        suppressNextClick = false;
        e.preventDefault();
        e.stopImmediatePropagation();
      }
    }, true);
  }

  function makeStudioBtn(label, onClick) {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = label;
    b.className = 'v10-studio-btn';
    b.addEventListener('click', onClick);
    return b;
  }

  function styleStudioToggle(btn, active) {
    btn.classList.toggle('is-active', Boolean(active));
  }

  // 5. Silent Background Sync for On-Device yt-dlp + FFmpeg Engine Status (Controls moved to Settings)
  function mountSealAndReVancedCard() {
    const bridge = window.AndroidBridge;
    const oldCard = document.getElementById('v10SealProCard');
    if (oldCard && oldCard.parentNode) oldCard.parentNode.removeChild(oldCard);
    if (!bridge) return;

    const refreshStatus = (force) => {
      if (!force && document.hidden) return;
      try {
        const seal = JSON.parse((bridge.getSealEngineStatus && bridge.getSealEngineStatus()) || '{}');
        if (typeof window.onSealEngineStatusUpdated === 'function') {
          window.onSealEngineStatusUpdated(seal);
        }
      } catch (_) {}
    };

    window.onPoTokenUpdated = () => refreshStatus(true);
    refreshStatus(true);
  }

  // 6. Gemini DAW Co-Producer: Make It Hit · Song Upgrade · Compose at DAW (Mounted exclusively in Studio DAW #app)
  const pendingGeminiCallbacks = new Map();
  function decodeGeminiBase64Payload(b64) {
    const bin = atob(String(b64 || ''));
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    const jsonText = new TextDecoder('utf-8').decode(bytes);
    return JSON.parse(jsonText);
  }
  window.__onGeminiMusicDone = (cbId, b64) => {
    const resolve = pendingGeminiCallbacks.get(cbId);
    if (!resolve) return;
    pendingGeminiCallbacks.delete(cbId);
    try {
      resolve(decodeGeminiBase64Payload(b64));
    } catch (_) {
      resolve({ ok: false, error: 'Failed to decode Gemini composition payload.' });
    }
  };
  window.__onGeminiSongUpgradeDone = (cbId, b64) => {
    const resolve = pendingGeminiCallbacks.get(cbId);
    if (!resolve) return;
    pendingGeminiCallbacks.delete(cbId);
    try {
      resolve(decodeGeminiBase64Payload(b64));
    } catch (_) {
      resolve({ ok: false, error: 'Failed to decode Gemini song upgrade blueprint.' });
    }
  };

  function midiToHz(midi) {
    return 440 * Math.pow(2, (midi - 69) / 12);
  }

  function createStudioReverbImpulse(ctx, seconds, decay) {
    const rate = ctx.sampleRate;
    const len = Math.max(1, Math.floor(rate * seconds));
    const buf = ctx.createBuffer(2, len, rate);
    for (let ch = 0; ch < 2; ch++) {
      const data = buf.getChannelData(ch);
      for (let i = 0; i < len; i++) {
        const env = Math.pow(1 - i / len, decay);
        data[i] = (Math.random() * 2 - 1) * env;
      }
    }
    return buf;
  }

  function scheduleSynthStep(ctx, master, reverbSend, comp, stepIdx, time, stepDur, slowedFactor) {
    const rate = slowedFactor;
    const chords = Array.isArray(comp.chordProgression) && comp.chordProgression.length
      ? comp.chordProgression : [[53, 56, 60, 63]];
    const melody = Array.isArray(comp.melodyMidi) ? comp.melodyMidi : [];
    const bass = Array.isArray(comp.bassMidi) ? comp.bassMidi : [];
    const kicks = Array.isArray(comp.kickSteps) ? comp.kickSteps : [];
    const snares = Array.isArray(comp.snareSteps) ? comp.snareSteps : [];
    const hats = Array.isArray(comp.hihatSteps) ? comp.hihatSteps : [];
    const bassPunch = Math.min(1, Math.max(0.35, Number(comp.bassPunch) || 0.8));

    // Chord lush pad every 4 steps
    if (stepIdx % 4 === 0) {
      const chord = chords[Math.floor(stepIdx / 4) % chords.length] || chords[0];
      const padDur = stepDur * 3.85;
      chord.forEach((mNote) => {
        if (!mNote || mNote < 24) return;
        const osc = ctx.createOscillator();
        const filt = ctx.createBiquadFilter();
        const g = ctx.createGain();
        osc.type = 'sawtooth';
        osc.frequency.setValueAtTime(midiToHz(mNote) * rate, time);
        filt.type = 'lowpass';
        filt.frequency.setValueAtTime(1450 * rate, time);
        g.gain.setValueAtTime(0.0001, time);
        g.gain.linearRampToValueAtTime(0.055, time + 0.05);
        g.gain.exponentialRampToValueAtTime(0.0008, time + padDur);
        osc.connect(filt);
        filt.connect(g);
        g.connect(master);
        g.connect(reverbSend);
        osc.start(time);
        osc.stop(time + padDur + 0.04);
      });
    }

    // Lead melody pluck/bell
    const melNote = Number(melody[stepIdx % 16]) || 0;
    if (melNote >= 36) {
      const osc = ctx.createOscillator();
      const osc2 = ctx.createOscillator();
      const filt = ctx.createBiquadFilter();
      const g = ctx.createGain();
      const hz = midiToHz(melNote) * rate;
      osc.type = 'triangle';
      osc2.type = 'sine';
      osc.frequency.setValueAtTime(hz, time);
      osc2.frequency.setValueAtTime(hz * 2, time);
      filt.type = 'lowpass';
      filt.frequency.setValueAtTime(2800, time);
      filt.frequency.exponentialRampToValueAtTime(650, time + stepDur * 1.9);
      g.gain.setValueAtTime(0.0001, time);
      g.gain.linearRampToValueAtTime(0.14, time + 0.014);
      g.gain.exponentialRampToValueAtTime(0.0008, time + stepDur * 2.1);
      osc.connect(filt);
      osc2.connect(filt);
      filt.connect(g);
      g.connect(master);
      g.connect(reverbSend);
      osc.start(time);
      osc2.start(time);
      osc.stop(time + stepDur * 2.2);
      osc2.stop(time + stepDur * 2.2);
    }

    // Deep boAt-grade 808 Sub Bass
    const bassNote = Number(bass[stepIdx % 16]) || 0;
    if (bassNote >= 24) {
      const osc = ctx.createOscillator();
      const g = ctx.createGain();
      const hz = midiToHz(bassNote) * rate;
      osc.type = 'sine';
      osc.frequency.setValueAtTime(hz * 1.12, time);
      osc.frequency.exponentialRampToValueAtTime(Math.max(28, hz), time + 0.04);
      g.gain.setValueAtTime(0.0001, time);
      g.gain.linearRampToValueAtTime(0.32 * bassPunch, time + 0.012);
      g.gain.exponentialRampToValueAtTime(0.001, time + stepDur * 2.4);
      osc.connect(g);
      g.connect(master);
      osc.start(time);
      osc.stop(time + stepDur * 2.5);
    }

    // Punchy Kick
    if (Number(kicks[stepIdx % 16]) > 0) {
      const osc = ctx.createOscillator();
      const g = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(145 * rate, time);
      osc.frequency.exponentialRampToValueAtTime(38, time + 0.11);
      g.gain.setValueAtTime(0.45, time);
      g.gain.exponentialRampToValueAtTime(0.001, time + 0.18);
      osc.connect(g);
      g.connect(master);
      osc.start(time);
      osc.stop(time + 0.2);
    }

    // Crisp Snare / Clap
    if (Number(snares[stepIdx % 16]) > 0) {
      const nLen = Math.floor(ctx.sampleRate * 0.16);
      const nBuf = ctx.createBuffer(1, nLen, ctx.sampleRate);
      const d = nBuf.getChannelData(0);
      for (let i = 0; i < nLen; i++) d[i] = (Math.random() * 2 - 1) * Math.pow(1 - i / nLen, 2.2);
      const src = ctx.createBufferSource();
      src.buffer = nBuf;
      const bp = ctx.createBiquadFilter();
      bp.type = 'bandpass';
      bp.frequency.setValueAtTime(1700 * rate, time);
      const g = ctx.createGain();
      g.gain.setValueAtTime(0.22, time);
      g.gain.exponentialRampToValueAtTime(0.001, time + 0.16);
      src.connect(bp);
      bp.connect(g);
      g.connect(master);
      g.connect(reverbSend);
      src.start(time);
    }

    // Hi-Hat (1=closed, 2=open)
    const hat = Number(hats[stepIdx % 16]) || 0;
    if (hat > 0) {
      const dur = hat === 2 ? 0.14 : 0.045;
      const nLen = Math.floor(ctx.sampleRate * dur);
      const nBuf = ctx.createBuffer(1, nLen, ctx.sampleRate);
      const d = nBuf.getChannelData(0);
      for (let i = 0; i < nLen; i++) d[i] = (Math.random() * 2 - 1) * Math.pow(1 - i / nLen, 3.0);
      const src = ctx.createBufferSource();
      src.buffer = nBuf;
      const hp = ctx.createBiquadFilter();
      hp.type = 'highpass';
      hp.frequency.setValueAtTime(7000 * rate, time);
      const g = ctx.createGain();
      g.gain.setValueAtTime(hat === 2 ? 0.11 : 0.08, time);
      g.gain.exponentialRampToValueAtTime(0.001, time + dur);
      src.connect(hp);
      hp.connect(g);
      g.connect(master);
      src.start(time);
    }
  }

  function mountGeminiDawCoProducerCard() {
    const oldPlayerCard = document.getElementById('v10GeminiStudioCard');
    if (oldPlayerCard && oldPlayerCard.parentNode) oldPlayerCard.parentNode.removeChild(oldPlayerCard);

    const bridge = window.AndroidBridge;
    const dawHost = document.getElementById('app');
    if (!dawHost || document.getElementById('v10GeminiDawCard')) return;

    const card = document.createElement('section');
    card.id = 'v10GeminiDawCard';
    card.className = 'studio-panel tb-gem-chat-card mx-2 mt-1.5 rounded-xl';
    card.setAttribute('aria-label', 'Studio AI Chat');

    // Compact Top Row: Title + 3 Quick Action Pills
    const topRow = document.createElement('div');
    topRow.className = 'tb-gem-chat-top';

    const titleEl = document.createElement('span');
    titleEl.className = 'tb-gem-chat-title';
    titleEl.textContent = '✦ Studio AI';

    const pillsRow = document.createElement('div');
    pillsRow.className = 'tb-gem-chat-pills';

    let activeAction = 'upgrade';
    const pillMakeHit = makeStudioBtn('Make It Hit', () => {
      const hitBtn = document.getElementById('btnHit');
      if (hitBtn) {
        hitBtn.click();
        appendChatMsg('ai', 'Running 6-Take Make It Hit on your active DAW track.');
      } else {
        appendChatMsg('ai', 'Load a track in DAW first, then tap Make It Hit.');
      }
    });
    const pillUpgrade = makeStudioBtn('Upgrade Mix', () => {
      activeAction = 'upgrade';
      styleStudioToggle(pillUpgrade, true);
      styleStudioToggle(pillCompose, false);
      chatInput.placeholder = 'Ask to upgrade mix, vocals, bass, or vibe…';
      chatInput.focus();
    });
    const pillCompose = makeStudioBtn('Compose Beat', () => {
      activeAction = 'compose';
      styleStudioToggle(pillUpgrade, false);
      styleStudioToggle(pillCompose, true);
      chatInput.placeholder = 'Describe beat, chords, phonk, or lo-fi layer…';
      chatInput.focus();
    });
    styleStudioToggle(pillUpgrade, true);

    pillsRow.append(pillMakeHit, pillUpgrade, pillCompose);
    topRow.append(titleEl, pillsRow);
    card.appendChild(topRow);

    // Compact Chat Feed (Hidden until first interaction to keep DAW ultra-clean)
    const feed = document.createElement('div');
    feed.id = 'v10GeminiChatFeed';
    feed.className = 'tb-gem-chat-feed hidden';
    card.appendChild(feed);

    // Inline Chat Input Row
    const form = document.createElement('form');
    form.className = 'tb-gem-chat-form';
    const chatInput = document.createElement('input');
    chatInput.type = 'text';
    chatInput.id = 'v10GeminiUpgradeGoal';
    chatInput.className = 'tb-gem-chat-input';
    chatInput.placeholder = 'Ask to upgrade mix, vocals, bass, or compose a beat…';
    chatInput.autocomplete = 'off';

    const sendBtn = document.createElement('button');
    sendBtn.type = 'submit';
    sendBtn.className = 'tb-gem-chat-send';
    sendBtn.textContent = 'Send';

    form.append(chatInput, sendBtn);
    card.appendChild(form);

    function readDawTrackTelemetry() {
      const txt = (id) => (document.getElementById(id)?.textContent || '').trim();
      const title = (window.S && (window.S.trackName || window.S.fileName)) || txt('v7TrackTitle') || 'Loaded Studio Track';
      const bpmRaw = txt('iBpm') || String((window.S && window.S.bpm) || '');
      const keyRaw = txt('iKey') || String((window.S && window.S.key) || '');
      const lufsRaw = txt('iLufs') || '';
      const peakRaw = txt('iPeak') || '';
      const variantRaw = txt('iVariant') || 'LIVE DSP';
      const durSec = (window.S && window.S.buffer && Number.isFinite(window.S.buffer.duration))
        ? Math.round(window.S.buffer.duration) : 0;
      return {
        title,
        bpm: bpmRaw && bpmRaw !== '—' ? bpmRaw : '120',
        musicalKey: keyRaw && keyRaw !== '—' ? keyRaw : 'C minor',
        lufs: lufsRaw && lufsRaw !== '—' ? lufsRaw : 'Unmeasured',
        truePeak: peakRaw && peakRaw !== '—' ? peakRaw : 'Unmeasured',
        activeTake: variantRaw,
        durationSeconds: durSec
      };
    }

    function appendChatMsg(role, text, actions) {
      feed.classList.remove('hidden');
      const bubble = document.createElement('div');
      bubble.className = role === 'user' ? 'tb-gem-msg is-user' : 'tb-gem-msg is-ai';
      const body = document.createElement('div');
      body.textContent = String(text || '');
      bubble.appendChild(body);
      if (Array.isArray(actions) && actions.length) {
        const actBar = document.createElement('div');
        actBar.className = 'tb-gem-msg-actions';
        actions.forEach((a) => actBar.appendChild(a));
        bubble.appendChild(actBar);
      }
      feed.appendChild(bubble);
      while (feed.children.length > 8) feed.removeChild(feed.firstChild);
      feed.scrollTop = feed.scrollHeight;
      return bubble;
    }

    const presetToDawMap = {
      tiger: 'radio_master',
      clean: 'acoustic_air',
      festival: 'edm_bass',
      lofi: 'vocal_clarity',
      bollywood: 'radio_master',
      drill: 'edm_bass',
      cinematic: 'acoustic_air',
      podcast: 'podcast_polish'
    };

    let currentComp = null;
    let synthCtx = null;
    let synthTimer = null;
    let synthStep = 0;
    let synthSlowedMode = false;

    const stopSynth = () => {
      if (synthTimer) {
        clearInterval(synthTimer);
        synthTimer = null;
      }
      window.__armacoGeminiSynthPlaying = false;
    };

    const startSynth = (toggleBtn) => {
      if (!currentComp) return;
      stopSynth();
      const AudioCtx = window.AudioContext || window.webkitAudioContext;
      if (!AudioCtx) return;
      if (!synthCtx) synthCtx = new AudioCtx();
      if (synthCtx.state === 'suspended') synthCtx.resume();

      const master = synthCtx.createGain();
      master.gain.value = 0.85;
      const compNode = synthCtx.createDynamicsCompressor();
      compNode.threshold.value = -10;
      compNode.ratio.value = 4;
      master.connect(compNode);
      compNode.connect(synthCtx.destination);

      const convolver = synthCtx.createConvolver();
      convolver.buffer = createStudioReverbImpulse(synthCtx, synthSlowedMode ? 2.6 : 1.5, synthSlowedMode ? 2.2 : 3.0);
      const revGain = synthCtx.createGain();
      const baseRev = Number(currentComp.reverbAmount) || 0.35;
      revGain.gain.value = synthSlowedMode ? Math.min(0.85, baseRev + 0.25) : baseRev;
      convolver.connect(revGain);
      revGain.connect(compNode);

      const effectiveRate = synthSlowedMode ? Math.min(0.85, Number(currentComp.slowedRate) || 0.84) : 1.0;
      const bpm = Math.max(65, Math.min(160, Number(currentComp.bpm) || 112)) * effectiveRate;
      const stepDur = (60 / bpm) / 4;

      synthStep = 0;
      window.__armacoGeminiSynthPlaying = true;
      if (toggleBtn) toggleBtn.textContent = '⏸ Stop';

      const tick = () => {
        if (!currentComp || !synthCtx) return;
        scheduleSynthStep(synthCtx, master, convolver, currentComp, synthStep % 16, synthCtx.currentTime + 0.02, stepDur, effectiveRate);
        synthStep++;
      };
      tick();
      synthTimer = setInterval(tick, Math.max(70, Math.round(stepDur * 1000)));
    };

    async function renderCompToDaw(btn) {
      if (!currentComp) return;
      stopSynth();
      if (btn) { btn.disabled = true; btn.textContent = 'Rendering…'; }
      try {
        const OfflineCtx = window.OfflineAudioContext || window.webkitOfflineAudioContext;
        const rate = synthSlowedMode ? Math.min(0.85, Number(currentComp.slowedRate) || 0.84) : 1.0;
        const bpm = Math.max(65, Math.min(160, Number(currentComp.bpm) || 112)) * rate;
        const stepDur = (60 / bpm) / 4;
        const totalSteps = 64;
        const totalSec = totalSteps * stepDur + 2.2;
        const sampleRate = 44100;
        const off = new OfflineCtx(2, Math.ceil(totalSec * sampleRate), sampleRate);

        const master = off.createGain();
        master.gain.value = 0.86;
        const compNode = off.createDynamicsCompressor();
        compNode.threshold.value = -9;
        compNode.ratio.value = 4;
        master.connect(compNode);
        compNode.connect(off.destination);

        const conv = off.createConvolver();
        conv.buffer = createStudioReverbImpulse(off, synthSlowedMode ? 2.6 : 1.5, synthSlowedMode ? 2.2 : 3.0);
        const revGain = off.createGain();
        revGain.gain.value = synthSlowedMode ? 0.58 : (Number(currentComp.reverbAmount) || 0.32);
        conv.connect(revGain);
        revGain.connect(compNode);

        for (let s = 0; s < totalSteps; s++) {
          scheduleSynthStep(off, master, conv, currentComp, s % 16, 0.05 + s * stepDur, stepDur, rate);
        }
        const renderedBuf = await off.startRendering();
        const trackTitle = (currentComp.title || 'Studio Beat') + (synthSlowedMode ? ' (Slowed)' : '');
        if (typeof window.onAudioReady === 'function') {
          window.onAudioReady(renderedBuf, trackTitle);
          if (typeof window.toast === 'function') window.toast('🎛️ Loaded "' + trackTitle + '" into DAW');
          appendChatMsg('ai', 'Loaded "' + trackTitle + '" onto the DAW timeline.');
        }
      } catch (err) {
        appendChatMsg('ai', 'Could not render beat: ' + (err && err.message ? err.message : 'audio error'));
      } finally {
        if (btn) { btn.disabled = false; btn.textContent = '🎛️ Load to DAW'; }
      }
    }

    async function handleSendPrompt(rawText) {
      const prompt = String(rawText || '').trim();
      if (!prompt) return;
      const isCompose = activeAction === 'compose' || /\b(compose|beat|melody|chords|phonk|lofi|lo-fi|synthwave|808|create a track)\b/i.test(prompt);
      appendChatMsg('user', prompt);
      chatInput.value = '';
      sendBtn.disabled = true;
      sendBtn.textContent = '…';

      const thinkingBubble = appendChatMsg('ai', isCompose ? 'Composing beat…' : 'Analyzing track…');

      try {
        if (isCompose) {
          if (!bridge || !bridge.generateGeminiMusicTrialAsync) {
            thinkingBubble.firstChild.textContent = 'Studio AI requires the installed Android app.';
            return;
          }
          stopSynth();
          const t = readDawTrackTelemetry();
          const cbId = 'gem_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
          const result = await new Promise((resolve) => {
            const timer = setTimeout(() => {
              pendingGeminiCallbacks.delete(cbId);
              resolve({ ok: false, error: 'Request timed out. Please try again.' });
            }, 62000);
            pendingGeminiCallbacks.set(cbId, (payload) => { clearTimeout(timer); resolve(payload); });
            bridge.generateGeminiMusicTrialAsync(`${prompt} [Match ${t.bpm} BPM, ${t.musicalKey}]`, 'Studio Beat', cbId);
          });
          if (result && result.ok && result.composition) {
            currentComp = result.composition;
            thinkingBubble.remove();
            const btnPlay = makeStudioBtn('▶ Play', () => {
              if (synthTimer) { stopSynth(); btnPlay.textContent = '▶ Play'; } else { startSynth(btnPlay); }
            });
            const btnLoad = makeStudioBtn('🎛️ Load to DAW', () => renderCompToDaw(btnLoad));
            const summary = `${currentComp.title || 'Studio Beat'} · ${currentComp.bpm || 112} BPM · ${currentComp.musicalKey || 'F minor'}`;
            appendChatMsg('ai', summary, [btnPlay, btnLoad]);
            startSynth(btnPlay);
          } else {
            thinkingBubble.firstChild.textContent = (result && result.error) || 'Could not compose right now.';
          }
        } else {
          if (!bridge || !bridge.requestGeminiSongUpgradeAsync) {
            thinkingBubble.firstChild.textContent = 'Studio AI requires the installed Android app.';
            return;
          }
          const telemetry = readDawTrackTelemetry();
          const cbId = 'upg_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
          const result = await new Promise((resolve) => {
            const timer = setTimeout(() => {
              pendingGeminiCallbacks.delete(cbId);
              resolve({ ok: false, error: 'Request timed out. Please try again.' });
            }, 62000);
            pendingGeminiCallbacks.set(cbId, (payload) => { clearTimeout(timer); resolve(payload); });
            bridge.requestGeminiSongUpgradeAsync(JSON.stringify(telemetry), prompt, cbId);
          });
          if (result && result.ok && result.advice) {
            const adv = result.advice;
            thinkingBubble.remove();
            const stepsTxt = (Array.isArray(adv.upgradeSteps) ? adv.upgradeSteps.slice(0, 2).join(' · ') : '');
            const summary = `${adv.headline || 'Mix Upgrade'} (Score ${adv.hitScore || 86}/100)${stepsTxt ? ' — ' + stepsTxt : ''}`;
            const btnApply = makeStudioBtn('🎛️ Apply to DAW', () => {
              const dawPreset = presetToDawMap[adv.recommendedPreset] || 'radio_master';
              const presetBtn = document.querySelector(`.preset-pill[data-preset="${dawPreset}"]`);
              if (presetBtn) presetBtn.click();
              const vibeBtn = document.querySelector(`.vibe-version-btn[data-vibe-mode="${adv.recommendedVibe || 'original'}"]`);
              if (vibeBtn) vibeBtn.click();
              const revSlider = document.getElementById('playerReverbSlider');
              if (revSlider && Number.isFinite(Number(adv.reverbWet))) {
                revSlider.value = String(Math.round(Number(adv.reverbWet) * 100));
                revSlider.dispatchEvent(new Event('input', { bubbles: true }));
              }
              if (typeof window.toast === 'function') window.toast('🎛️ Applied Studio AI mix settings');
            });
            appendChatMsg('ai', summary, [btnApply]);
          } else {
            thinkingBubble.firstChild.textContent = (result && result.error) || 'Could not analyze right now.';
          }
        }
      } finally {
        sendBtn.disabled = false;
        sendBtn.textContent = 'Send';
      }
    }

    form.addEventListener('submit', (e) => {
      e.preventDefault();
      handleSendPrompt(chatInput.value);
    });

    const anchor = document.getElementById('instantPlayerBar');
    if (anchor && anchor.parentNode === dawHost) {
      anchor.insertAdjacentElement('afterend', card);
    } else {
      dawHost.prepend(card);
    }
  }

  // ---------------------------------------------------------------------------
  // 7. PLAYER LISTENING ENHANCEMENTS (-10s/+10s, Skip Silence, Boost, Live Synced Lyrics)
  // ---------------------------------------------------------------------------
  function parseTimeToSec(str) {
    const parts = String(str || '').trim().split(':').map(Number);
    if (parts.some((n) => !Number.isFinite(n))) return 0;
    if (parts.length === 2) return parts[0] * 60 + parts[1];
    if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
    return 0;
  }

  function parseLrcText(lrc) {
    const lines = [];
    const rx = /\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\]\s*(.*)/;
    String(lrc || '').split(/\r?\n/).forEach((raw) => {
      const m = raw.match(rx);
      if (!m) return;
      const min = Number(m[1]) || 0;
      const sec = Number(m[2]) || 0;
      const frac = m[3] ? Number(m[3].padEnd(3, '0')) / 1000 : 0;
      const text = (m[4] || '').trim();
      if (text) lines.push({ time: min * 60 + sec + frac, text });
    });
    return lines.sort((a, b) => a.time - b.time);
  }

  function mountPlayerListeningEnhancements() {
    if (document.getElementById('v12ListeningStrip')) return;
    const utilDock = document.getElementById('v11UtilityDock');
    if (!utilDock || !utilDock.parentNode) return;

    let skipSilenceOn = false;
    let loudnessDb = 0;
    let lyricsOpen = false;
    let loadedLyricsTrack = '';
    let syncedLines = [];
    let activeLineIndex = -1;
    let lyricsTicker = null;

    // Sync initial native values if AndroidBridge is present
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.getReVancedSettingsJson === 'function') {
        const rv = JSON.parse(window.AndroidBridge.getReVancedSettingsJson() || '{}');
        skipSilenceOn = !!rv.skipSilenceEnabled;
        loudnessDb = Number(rv.loudnessBoostDb) || 0;
      }
    } catch (_) {}

    const strip = document.createElement('div');
    strip.id = 'v12ListeningStrip';
    strip.className = 'v12-listening-strip relative z-10 w-full max-w-xl flex flex-wrap items-center justify-center gap-1.5';

    const makePill = (id, html, title) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.id = id;
      b.className = 'daw-btn v11-util-pill v12-listen-pill py-1.5 px-2.5 text-[10.5px] rounded-full font-semibold';
      b.innerHTML = html;
      b.title = title;
      return b;
    };

    const btnRew10 = makePill('btnV12Rew10', '⏪ -10s', 'Rewind 10 seconds');
    const btnFwd10 = makePill('btnV12Fwd10', '+10s ⏩', 'Forward 10 seconds');
    const btnSkipSil = makePill('btnV12SkipSilence', '⚡ Silence: ' + (skipSilenceOn ? 'ON' : 'Off'), 'Skip silent gaps automatically');
    const btnBoost = makePill('btnV12LoudnessBoost', '🔊 Boost: ' + (loudnessDb > 0 ? `+${loudnessDb}dB` : '0dB'), 'Hardware Loudness Enhancer (+0/+3/+6/+9 dB)');
    const btnLyrics = makePill('btnV12LyricsToggle', '🎙 Lyrics', 'Show Live Synced Lyrics');

    btnSkipSil.classList.toggle('is-active-pill', skipSilenceOn);
    btnBoost.classList.toggle('is-active-pill', loudnessDb > 0);

    function seekRelativeSec(deltaSec) {
      const s = window.S;
      if (s && s.nativeDevicePlayback && window.AndroidBridge && typeof window.AndroidBridge.seekDeviceSongBy === 'function') {
        window.AndroidBridge.seekDeviceSongBy(Math.round(deltaSec * 1000));
        if (typeof window.toast === 'function') window.toast(deltaSec < 0 ? '⏪ Rewound 10s' : '⏩ Forwarded 10s');
        return;
      }
      if (typeof window.seek === 'function') {
        const curEl = document.getElementById('v7TimeCur');
        const durEl = document.getElementById('v7TimeDur');
        const cur = parseTimeToSec(curEl ? curEl.textContent : '0:00');
        const dur = parseTimeToSec(durEl ? durEl.textContent : '0:00');
        const target = Math.max(0, Math.min(dur > 0 ? dur : cur + Math.abs(deltaSec), cur + deltaSec));
        window.seek(target);
        if (typeof window.toast === 'function') window.toast(deltaSec < 0 ? '⏪ Rewound 10s' : '⏩ Forwarded 10s');
      }
    }

    btnRew10.addEventListener('click', () => seekRelativeSec(-10));
    btnFwd10.addEventListener('click', () => seekRelativeSec(10));

    btnSkipSil.addEventListener('click', () => {
      skipSilenceOn = !skipSilenceOn;
      btnSkipSil.textContent = '⚡ Silence: ' + (skipSilenceOn ? 'ON' : 'Off');
      btnSkipSil.classList.toggle('is-active-pill', skipSilenceOn);
      if (window.AndroidBridge && typeof window.AndroidBridge.setSkipSilence === 'function') {
        try { window.AndroidBridge.setSkipSilence(skipSilenceOn); } catch (_) {}
      }
      if (typeof window.toast === 'function') window.toast(skipSilenceOn ? '⚡ Skip Silence ON' : 'Skip Silence OFF');
    });

    btnBoost.addEventListener('click', () => {
      const steps = [0, 3, 6, 9];
      loudnessDb = steps[(steps.indexOf(loudnessDb) + 1) % steps.length];
      btnBoost.textContent = '🔊 Boost: ' + (loudnessDb > 0 ? `+${loudnessDb}dB` : '0dB');
      btnBoost.classList.toggle('is-active-pill', loudnessDb > 0);
      if (window.AndroidBridge && typeof window.AndroidBridge.setLoudnessBoostDb === 'function') {
        try { window.AndroidBridge.setLoudnessBoostDb(loudnessDb); } catch (_) {}
      }
      if (typeof window.toast === 'function') {
        window.toast(loudnessDb > 0 ? `🔊 Hardware Loudness Boost +${loudnessDb} dB` : '🔊 Loudness Boost: Flat (0 dB)');
      }
    });

    strip.append(btnRew10, btnFwd10, btnSkipSil, btnBoost, btnLyrics);
    utilDock.parentNode.insertBefore(strip, utilDock.nextSibling);

    // Unified Modern Player Stage Controller: Deck | Lyrics | Up Next
    const CUSTOM_LRC_KEY = 'tb_custom_lrc_v1';
    const deckEl = document.getElementById('v7Deck');
    const lyricsStage = document.getElementById('tbLyricsStage');
    const lyricsBody = document.getElementById('tbLyricsStageBody');
    const lyricsMeta = document.getElementById('tbLyricsStageMeta');
    const editorPane = document.getElementById('tbLyricsEditorPane');
    const editorArea = document.getElementById('tbLyricsTextarea');
    const upNextStage = document.getElementById('tbUpNextStage');
    const upNextList = document.getElementById('tbUpNextList');
    const upNextCount = document.getElementById('tbUpNextCount');
    const stageTabs = Array.from(document.querySelectorAll('#tbPlayerStageTabs [data-stage-tab]'));
    let activeStage = 'deck';

    function readCustomLrcMap() {
      try {
        const parsed = JSON.parse(localStorage.getItem(CUSTOM_LRC_KEY) || '{}');
        return parsed && typeof parsed === 'object' ? parsed : {};
      } catch (_) {
        return {};
      }
    }

    function writeCustomLrc(trackKey, rawText) {
      if (!trackKey) return;
      const map = readCustomLrcMap();
      if (rawText && rawText.trim()) map[trackKey] = rawText.trim();
      else delete map[trackKey];
      try { localStorage.setItem(CUSTOM_LRC_KEY, JSON.stringify(map)); } catch (_) {}
    }

    function cleanTrackQuery(rawTitle) {
      return String(rawTitle || '')
        .replace(/\(official.*?\)|\[official.*?\]|\(lyrics.*?\)|\[lyrics.*?\]|\(audio.*?\)|\(music video.*?\)|\|.*$/gi, '')
        .replace(/Armaco MG Audio\s*[—-]\s*No Track Loaded/i, '')
        .replace(/\s+/g, ' ')
        .trim();
    }

    function renderLyricsText(rawText, subtitleLabel) {
      if (!lyricsBody || !lyricsMeta) return;
      lyricsBody.innerHTML = '';
      syncedLines = [];
      activeLineIndex = -1;
      lyricsMeta.textContent = subtitleLabel || 'Lyrics';

      const parsed = parseLrcText(rawText);
      if (parsed.length > 0) {
        syncedLines = parsed;
        syncedLines.forEach((line, idx) => {
          const btn = document.createElement('button');
          btn.type = 'button';
          btn.className = 'tb-lyric-line';
          btn.dataset.lyricIdx = String(idx);
          btn.textContent = line.text;
          btn.addEventListener('click', () => {
            if (typeof window.seek === 'function') window.seek(line.time);
            else if (window.AndroidBridge && typeof window.AndroidBridge.seekDeviceSong === 'function') {
              window.AndroidBridge.seekDeviceSong(Math.round(line.time * 1000));
            }
          });
          lyricsBody.appendChild(btn);
        });
        syncActiveLyricLine();
        return;
      }

      const plainLines = String(rawText || '').split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
      if (plainLines.length > 0) {
        plainLines.forEach((txt) => {
          const p = document.createElement('p');
          p.className = 'tb-lyric-plain';
          p.textContent = txt;
          lyricsBody.appendChild(p);
        });
      } else {
        lyricsBody.innerHTML = '<p class="tb-lyric-empty">No lyrics yet. Tap ✎ or 📂 to add.</p>';
      }
    }

    async function fetchLiveLyrics(forceReload) {
      if (!lyricsBody || !lyricsMeta) return;
      const titleEl = document.getElementById('v7PlayerTitle');
      const rawTitle = (titleEl ? titleEl.textContent : '').trim();
      const cleaned = cleanTrackQuery(rawTitle);
      if (!cleaned) {
        lyricsMeta.textContent = 'Lyrics';
        lyricsBody.innerHTML = '<p class="tb-lyric-empty">Select a song to view lyrics.</p>';
        return;
      }
      if (!forceReload && cleaned === loadedLyricsTrack && lyricsBody.children.length > 0) return;
      loadedLyricsTrack = cleaned;
      syncedLines = [];
      activeLineIndex = -1;

      // Prefer user-saved custom LRC / lyrics first unless force-reloading from LRCLIB
      const customMap = readCustomLrcMap();
      if (!forceReload && customMap[cleaned]) {
        renderLyricsText(customMap[cleaned], cleaned);
        return;
      }

      lyricsMeta.textContent = cleaned;
      lyricsBody.innerHTML = '<p class="tb-lyric-empty mono">Loading…</p>';

      const apiUrl = 'https://lrclib.net/api/search?q=' + encodeURIComponent(cleaned);
      const isAndroid = !!(window.AndroidBridge && typeof window.AndroidBridge.isAndroidApp === 'function');
      const fetchUrl = isAndroid ? ('/__cors_proxy__?url=' + encodeURIComponent(apiUrl)) : apiUrl;

      try {
        const res = await fetch(fetchUrl, { signal: AbortSignal.timeout(7000) });
        if (!res.ok) throw new Error('HTTP ' + res.status);
        const list = await res.json();
        if (!Array.isArray(list) || list.length === 0) {
          lyricsBody.innerHTML = '<p class="tb-lyric-empty">No synced lyrics found. Tap ✎ or 📂 to add.</p>';
          return;
        }
        const best = list.find((x) => x && x.syncedLyrics) || list.find((x) => x && x.plainLyrics) || list[0];
        const metaTxt = `${best.trackName || cleaned}${best.artistName ? ' · ' + best.artistName : ''}`;
        if (best.syncedLyrics) renderLyricsText(best.syncedLyrics, metaTxt);
        else if (best.plainLyrics) renderLyricsText(best.plainLyrics, metaTxt);
        else lyricsBody.innerHTML = '<p class="tb-lyric-empty">Instrumental</p>';
      } catch (_) {
        lyricsBody.innerHTML = '<p class="tb-lyric-empty">Tap ↻ to retry or ✎ to paste LRC.</p>';
      }
    }

    function syncActiveLyricLine() {
      if (!lyricsOpen || !syncedLines.length || !lyricsBody) return;
      const curEl = document.getElementById('v7TimeCur');
      const curSec = parseTimeToSec(curEl ? curEl.textContent : '0:00');
      let found = -1;
      for (let i = 0; i < syncedLines.length; i++) {
        if (curSec + 0.25 >= syncedLines[i].time) found = i;
        else break;
      }
      if (found === activeLineIndex) return;
      activeLineIndex = found;
      const nodes = lyricsBody.querySelectorAll('.tb-lyric-line');
      nodes.forEach((el, idx) => {
        const isCur = idx === found;
        const isPast = found >= 0 && idx < found;
        el.classList.toggle('is-current-lyric', isCur);
        el.classList.toggle('is-past-lyric', isPast);
        if (isCur) {
          try { el.scrollIntoView({ behavior: 'smooth', block: 'center' }); } catch (_) {}
        }
      });
    }

    function renderUpNextStage() {
      if (!upNextList) return;
      upNextList.replaceChildren();
      const allItems = typeof window.getV7LibraryItems === 'function' ? window.getV7LibraryItems() : [];
      const byId = new Map(allItems.map((it) => [it.id, it]));
      let queueIds = [];
      try { queueIds = JSON.parse(localStorage.getItem('mg_tigerbeats_playback_queue_v1') || '[]'); } catch (_) {}
      if (!Array.isArray(queueIds) || !queueIds.length) {
        queueIds = allItems.slice(0, 30).map((it) => it.id);
      }
      const items = queueIds.map((id) => byId.get(id)).filter(Boolean);
      if (upNextCount) upNextCount.textContent = `Up Next · ${items.length}`;
      if (!items.length) {
        upNextList.innerHTML = '<p class="tb-lyric-empty">Queue is empty.</p>';
        return;
      }
      const curId = window.S && window.S.currentCrateId;
      const isPlaying = Boolean(window.S && window.S.playing);
      items.slice(0, 60).forEach((track) => {
        const isCur = track.id === curId;
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'tb-upnext-item' + (isCur ? ' is-current' : '');
        const badge = document.createElement('span');
        badge.className = 'tb-upnext-badge';
        if (isCur && isPlaying) {
          badge.innerHTML = '<span class="tb-eq-mini" aria-hidden="true"><i></i><i></i><i></i></span>';
        } else {
          badge.textContent = isCur ? '▶' : '♪';
        }
        const metaWrap = document.createElement('span');
        metaWrap.className = 'min-w-0 flex-1 text-left';
        const tEl = document.createElement('span');
        tEl.className = 'block text-xs font-bold truncate';
        tEl.textContent = track.title;
        const aEl = document.createElement('span');
        aEl.className = 'block text-[10px] mono opacity-70 truncate';
        aEl.textContent = track.artist || 'Local Audio';
        metaWrap.append(tEl, aEl);
        btn.append(badge, metaWrap);
        btn.addEventListener('click', async () => {
          if (typeof window.selectSongFromCrate === 'function') {
            await window.selectSongFromCrate(track.id);
            if (window.S && !window.S.nativeDevicePlayback && !window.S.playing && typeof window.play === 'function') {
              window.play();
            }
            renderUpNextStage();
          }
        });
        upNextList.appendChild(btn);
      });
    }
    window.__tbRefreshUpNext = renderUpNextStage;

    function setPlayerStage(stage) {
      const next = (stage === 'lyrics' || stage === 'queue') ? stage : 'deck';
      activeStage = next;
      lyricsOpen = next === 'lyrics';
      stageTabs.forEach((tab) => {
        const on = tab.dataset.stageTab === next;
        tab.classList.toggle('is-active', on);
        tab.setAttribute('aria-selected', String(on));
      });
      if (deckEl) deckEl.classList.toggle('hidden', next !== 'deck');
      if (lyricsStage) lyricsStage.classList.toggle('hidden', next !== 'lyrics');
      if (upNextStage) upNextStage.classList.toggle('hidden', next !== 'queue');
      btnLyrics.classList.toggle('is-active-pill', lyricsOpen);

      if (next === 'lyrics') {
        fetchLiveLyrics(false);
        if (!lyricsTicker) {
          lyricsTicker = setInterval(() => {
            const t = cleanTrackQuery(document.getElementById('v7PlayerTitle')?.textContent || '');
            if (t && t !== loadedLyricsTrack) fetchLiveLyrics(false);
            syncActiveLyricLine();
          }, 300);
        }
      } else {
        if (lyricsTicker) {
          clearInterval(lyricsTicker);
          lyricsTicker = null;
        }
        if (editorPane) editorPane.classList.add('hidden');
      }
      if (next === 'queue') renderUpNextStage();
    }
    window.__tbSetPlayerStage = setPlayerStage;

    stageTabs.forEach((tab) => {
      tab.addEventListener('click', () => setPlayerStage(tab.dataset.stageTab));
    });
    btnLyrics.addEventListener('click', () => setPlayerStage(activeStage === 'lyrics' ? 'deck' : 'lyrics'));

    document.getElementById('btnTbLyricsRefresh')?.addEventListener('click', () => fetchLiveLyrics(true));
    document.getElementById('btnTbLyricsEdit')?.addEventListener('click', () => {
      if (!editorPane || !editorArea) return;
      const cleaned = cleanTrackQuery(document.getElementById('v7PlayerTitle')?.textContent || '');
      const customMap = readCustomLrcMap();
      editorArea.value = customMap[cleaned] || syncedLines.map((l) => {
        const mm = String(Math.floor(l.time / 60)).padStart(2, '0');
        const ss = (l.time % 60).toFixed(2).padStart(5, '0');
        return `[${mm}:${ss}] ${l.text}`;
      }).join('\n');
      editorPane.classList.toggle('hidden');
    });
    document.getElementById('btnTbLyricsCancel')?.addEventListener('click', () => {
      if (editorPane) editorPane.classList.add('hidden');
    });
    document.getElementById('btnTbLyricsClear')?.addEventListener('click', () => {
      const cleaned = cleanTrackQuery(document.getElementById('v7PlayerTitle')?.textContent || '');
      writeCustomLrc(cleaned, '');
      if (editorArea) editorArea.value = '';
      if (editorPane) editorPane.classList.add('hidden');
      fetchLiveLyrics(true);
    });
    document.getElementById('btnTbLyricsSave')?.addEventListener('click', () => {
      const cleaned = cleanTrackQuery(document.getElementById('v7PlayerTitle')?.textContent || '');
      const text = (editorArea ? editorArea.value : '').trim();
      writeCustomLrc(cleaned, text);
      if (editorPane) editorPane.classList.add('hidden');
      renderLyricsText(text, cleaned || 'Lyrics');
    });
    const lrcFileInput = document.getElementById('tbLyricsFileInput');
    document.getElementById('btnTbLyricsImport')?.addEventListener('click', () => {
      if (lrcFileInput) lrcFileInput.click();
    });
    if (lrcFileInput) {
      lrcFileInput.addEventListener('change', async () => {
        const file = lrcFileInput.files && lrcFileInput.files[0];
        if (!file) return;
        try {
          const content = await file.text();
          const cleaned = cleanTrackQuery(document.getElementById('v7PlayerTitle')?.textContent || '');
          writeCustomLrc(cleaned, content);
          renderLyricsText(content, cleaned || file.name);
        } catch (_) {}
        lrcFileInput.value = '';
      });
    }
    document.getElementById('btnTbUpNextLibrary')?.addEventListener('click', () => {
      if (typeof window.switchV7Screen === 'function') window.switchV7Screen('library');
    });

    // Wire Transparent Studio Volume Leveler Segmented Control
    const lvlButtons = Array.from(document.querySelectorAll('#tbVolLevelerBar [data-leveler-mode]'));
    function syncLevelerButtons(mode) {
      lvlButtons.forEach((btn) => {
        const active = btn.dataset.levelerMode === mode;
        btn.classList.toggle('is-active', active);
        btn.setAttribute('aria-checked', String(active));
      });
    }
    if (window.ArmacoVolumeLeveler) {
      syncLevelerButtons(window.ArmacoVolumeLeveler.getMode());
      window.ArmacoVolumeLeveler.updateMeterUi(true);
    }
    lvlButtons.forEach((btn) => {
      btn.addEventListener('click', () => {
        const nextMode = btn.dataset.levelerMode || 'off';
        if (window.ArmacoVolumeLeveler) {
          window.ArmacoVolumeLeveler.setMode(nextMode);
        }
        syncLevelerButtons(nextMode);
      });
    });
  }

  // ---------------------------------------------------------------------------
  // 8. YOUTUBE HUB ENHANCEMENTS (Clean Discovery Chips + Recent Searches + Settings Ad Shield)
  // ---------------------------------------------------------------------------
  function wireSettingsYouTubeShield() {
    const bridge = window.AndroidBridge;
    const badge = document.getElementById('settingsUbolBadge');
    const stats = document.getElementById('settingsUbolStats');
    const modeBtns = document.querySelectorAll('[data-settings-ubol]');
    const btnSponsor = document.getElementById('btnSettingsSponsorBlock');
    const btnSilence = document.getElementById('btnSettingsSkipSilence');

    const readRv = () => {
      try {
        return JSON.parse((bridge && bridge.getReVancedSettingsJson && bridge.getReVancedSettingsJson()) || '{}');
      } catch (_) {
        return {};
      }
    };

    function refreshSettingsShield(statusObj) {
      let st = statusObj;
      if (!st && bridge && typeof bridge.getUBlockLiteStatusJson === 'function') {
        try { st = JSON.parse(bridge.getUBlockLiteStatusJson() || '{}'); } catch (_) {}
      }
      if (st && typeof st === 'object') {
        const mode = String(st.mode || 'optimal').toLowerCase();
        const enabled = st.enabled !== false;
        if (badge) badge.textContent = enabled ? String(st.modeLabel || mode).toUpperCase() : 'PAUSED';
        if (stats) {
          const sess = Number(st.sessionBlocked) || 0;
          const life = Number(st.lifetimeBlocked) || 0;
          stats.textContent = `${sess} blocked now · ${life} total filtered`;
        }
        modeBtns.forEach((b) => {
          b.classList.toggle('is-active', enabled && b.dataset.settingsUbol === mode);
        });
      }
      const rv = readRv();
      if (btnSponsor) {
        const on = rv.sponsorBlockEnabled !== false;
        btnSponsor.textContent = on ? '⏭ SponsorBlock: ON' : '⏭ SponsorBlock: OFF';
        btnSponsor.classList.toggle('is-active', on);
      }
      if (btnSilence) {
        const on = !!rv.skipSilenceEnabled;
        btnSilence.textContent = on ? '🔇 Skip Silence: ON' : '🔇 Skip Silence: OFF';
        btnSilence.classList.toggle('is-active', on);
      }
    }

    modeBtns.forEach((b) => {
      b.addEventListener('click', () => {
        const mode = b.dataset.settingsUbol;
        if (bridge && typeof bridge.setUBlockLiteOption === 'function') {
          try {
            const next = JSON.parse(bridge.setUBlockLiteOption('mode', mode) || '{}');
            refreshSettingsShield(next);
            if (typeof window.toast === 'function') window.toast(`🛡 Ad Shield: ${next.modeLabel || mode}`);
            return;
          } catch (_) {}
        }
        refreshSettingsShield({ enabled: true, mode, modeLabel: mode });
      });
    });

    if (btnSponsor) {
      btnSponsor.addEventListener('click', () => {
        const rv = readRv();
        const next = !(rv.sponsorBlockEnabled !== false);
        if (bridge && typeof bridge.setReVancedOption === 'function') {
          bridge.setReVancedOption('sponsorBlockEnabled', String(next));
        }
        refreshSettingsShield();
      });
    }

    if (btnSilence) {
      btnSilence.addEventListener('click', () => {
        const rv = readRv();
        const next = !rv.skipSilenceEnabled;
        if (bridge && typeof bridge.setReVancedOption === 'function') {
          bridge.setReVancedOption('skipSilenceEnabled', String(next));
        }
        refreshSettingsShield();
      });
    }

    window.__tbRefreshSettingsYouTubeShield = refreshSettingsShield;
    refreshSettingsShield();
  }

  function mountYouTubeHubEnhancements() {
    wireSettingsYouTubeShield();

    const oldUbol = document.getElementById('v12UbolBar');
    if (oldUbol && oldUbol.parentNode) oldUbol.parentNode.removeChild(oldUbol);

    if (document.getElementById('v12YtHubExtras')) return;
    const statusBanner = document.getElementById('v7YtStatusBanner');
    if (!statusBanner || !statusBanner.parentNode) return;

    const RECENT_KEY = 'armaco_v12_yt_recent_searches';
    const MOOD_CHIPS = [
      { label: '🔥 Trending', query: 'Trending Music Hits 2025' },
      { label: '🌙 Slowed + Reverb', query: 'Slowed and Reverb Best Songs' },
      { label: '🎧 Lo-Fi Beats', query: 'Lofi Hip Hop Chill Beats' },
      { label: '🔊 Phonk Bass', query: 'Brazilian Phonk Bass Boosted' },
      { label: '🎵 Hindi Hits', query: 'Latest Bollywood Romantic Hits' },
      { label: '🌌 Synthwave', query: 'Night Drive Synthwave Retrowave' },
      { label: '🎸 Acoustic', query: 'Acoustic Chill Unplugged Songs' },
      { label: '⚡ Gaming EDM', query: 'NCS Electronic Bass Gaming Music' }
    ];

    const wrap = document.createElement('div');
    wrap.id = 'v12YtHubExtras';
    wrap.className = 'v12-yt-hub-extras flex flex-col gap-2';

    const moodRow = document.createElement('div');
    moodRow.id = 'v12YtMoodRow';
    moodRow.className = 'v12-yt-chip-scroll flex items-center gap-1.5 overflow-x-auto pb-1';
    MOOD_CHIPS.forEach((chip) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'v12-mood-chip shrink-0 px-3 py-1.5 rounded-full text-[11px] font-semibold transition-all';
      btn.textContent = chip.label;
      btn.dataset.moodQuery = chip.query;
      btn.addEventListener('click', () => {
        moodRow.querySelectorAll('.v12-mood-chip').forEach((c) => c.classList.remove('is-active-chip'));
        btn.classList.add('is-active-chip');
        triggerHubSearch(chip.query);
      });
      moodRow.appendChild(btn);
    });

    const recentRow = document.createElement('div');
    recentRow.id = 'v12YtRecentRow';
    recentRow.className = 'hidden flex items-center gap-1.5 flex-wrap';

    wrap.append(moodRow, recentRow);
    statusBanner.parentNode.insertBefore(wrap, statusBanner);

    function loadRecentSearches() {
      try {
        const raw = JSON.parse(localStorage.getItem(RECENT_KEY) || '[]');
        return Array.isArray(raw) ? raw.filter((x) => typeof x === 'string' && x.trim()).slice(0, 6) : [];
      } catch (_) {
        return [];
      }
    }

    function renderRecentSearches() {
      const items = loadRecentSearches();
      recentRow.innerHTML = '';
      if (!items.length) {
        recentRow.classList.add('hidden');
        return;
      }
      recentRow.classList.remove('hidden');
      const lbl = document.createElement('span');
      lbl.className = 'text-[10px] mono opacity-65 mr-0.5';
      lbl.textContent = 'Recent:';
      recentRow.appendChild(lbl);
      items.forEach((q) => {
        const pill = document.createElement('button');
        pill.type = 'button';
        pill.className = 'v12-recent-chip px-2.5 py-0.5 rounded-full text-[10px] mono';
        pill.textContent = '◷ ' + q;
        pill.addEventListener('click', () => triggerHubSearch(q));
        recentRow.appendChild(pill);
      });
      const clr = document.createElement('button');
      clr.type = 'button';
      clr.className = 'v12-recent-chip px-2 py-0.5 rounded-full text-[10px] opacity-70';
      clr.textContent = '✕ Clear';
      clr.addEventListener('click', () => {
        try { localStorage.removeItem(RECENT_KEY); } catch (_) {}
        renderRecentSearches();
      });
      recentRow.appendChild(clr);
    }

    function triggerHubSearch(query) {
      const input = document.getElementById('v7YtInput');
      if (input) input.value = query;
      if (typeof window.runV7YoutubeSearchOrExtract === 'function') {
        window.runV7YoutubeSearchOrExtract();
      }
    }

    window.__v12RecordYtSearch = (query) => {
      const clean = String(query || '').trim();
      if (!clean || clean.length < 2) return;
      const list = loadRecentSearches().filter((x) => x.toLowerCase() !== clean.toLowerCase());
      list.unshift(clean);
      try { localStorage.setItem(RECENT_KEY, JSON.stringify(list.slice(0, 6))); } catch (_) {}
      renderRecentSearches();
    };

    window.__v12ShowYtSkeletons = () => {
      const grid = document.getElementById('v7YtResultsGrid');
      if (!grid) return;
      grid.innerHTML = '';
      for (let i = 0; i < 4; i++) {
        const sk = document.createElement('div');
        sk.className = 'v12-yt-skeleton rounded-xl p-3 flex items-center gap-3';
        sk.innerHTML = '<div class="v12-skel-thumb w-28 h-16 rounded-xl shrink-0"></div><div class="flex-1 space-y-2"><div class="v12-skel-line h-3 w-4/5 rounded"></div><div class="v12-skel-line h-2.5 w-3/5 rounded"></div></div>';
        grid.appendChild(sk);
      }
    };

    let autoHydrated = false;
    const ytTabBtn = document.querySelector('[data-v7-tab="youtube"]');
    if (ytTabBtn) {
      ytTabBtn.addEventListener('click', () => {
        if (autoHydrated) return;
        autoHydrated = true;
        const input = document.getElementById('v7YtInput');
        if (input && !input.value.trim()) {
          const recents = loadRecentSearches();
          const initialQ = recents[0] || 'Trending Music Hits 2025';
          const firstChip = moodRow.querySelector('.v12-mood-chip');
          if (!recents[0] && firstChip) firstChip.classList.add('is-active-chip');
          setTimeout(() => triggerHubSearch(initialQ), 180);
        }
      });
    }

    renderRecentSearches();
  }

  function initUpperBarCollapseArrow() {
    const wrap = document.getElementById('v7UpperHeaderWrap');
    const btn = document.getElementById('btnV7ToggleUpperBar');
    const txt = document.getElementById('v7UpperBarToggleText');
    if (!wrap || !btn || btn.dataset.wiredUpperBar === '1') return;
    btn.dataset.wiredUpperBar = '1';

    const STORAGE_KEY = 'tb_upper_bar_collapsed';
    const applyState = (collapsed) => {
      wrap.classList.toggle('is-upper-collapsed', collapsed);
      btn.setAttribute('aria-expanded', collapsed ? 'false' : 'true');
      btn.setAttribute('aria-label', collapsed ? 'Show upper player bar' : 'Hide upper player bar');
      if (txt) txt.textContent = collapsed ? 'Show Bar' : 'Hide Bar';
    };

    let initialCollapsed = false;
    try {
      initialCollapsed = localStorage.getItem(STORAGE_KEY) === '1';
    } catch (_) {}
    applyState(initialCollapsed);

    btn.addEventListener('click', () => {
      const next = !wrap.classList.contains('is-upper-collapsed');
      applyState(next);
      try {
        localStorage.setItem(STORAGE_KEY, next ? '1' : '0');
      } catch (_) {}
      try {
        if (navigator.vibrate) navigator.vibrate(10);
      } catch (_) {}
    });
  }

  // 9. Lambo Aurora Subtle Realistic Rain & Water-Ripple Layer (lets the photorealistic 9:16 solid water waves & rose petals shine cleanly)
  //    Automatically pauses in background, on non-Lambo themes, or under Low-RAM Audio Survival Mode.
  function initLamboAuroraAtmosphere() {
    if (document.getElementById('tbLamboAuroraCanvas')) return;
    const canvas = document.createElement('canvas');
    canvas.id = 'tbLamboAuroraCanvas';
    canvas.setAttribute('aria-hidden', 'true');
    document.body.prepend(canvas);

    const ctx = canvas.getContext('2d', { alpha: true });
    if (!ctx) return;

    let W = 360;
    let H = 640;
    let rafId = null;
    let lastFrameMs = 0;

    const raindrops = [];
    const ripples = [];

    function resize() {
      W = Math.max(240, Math.min(720, Math.round(window.innerWidth || 360)));
      H = Math.max(420, Math.min(1280, Math.round(window.innerHeight || 640)));
      canvas.width = W;
      canvas.height = H;
    }

    function seedParticles() {
      raindrops.length = 0;
      for (let i = 0; i < 22; i++) {
        raindrops.push({
          x: Math.random() * W,
          y: Math.random() * H,
          len: 12 + Math.random() * 14,
          vy: 5.8 + Math.random() * 3.8,
          vx: -0.95 - Math.random() * 0.45,
          alpha: 0.10 + Math.random() * 0.14,
          blueShift: i % 3 === 0
        });
      }
      ripples.length = 0;
    }

    function isAtmosphereAllowed() {
      const root = document.documentElement;
      return root.classList.contains('obsidian-fury-armaco') &&
        !root.classList.contains('low-ram-guard') &&
        !document.hidden;
    }

    function drawRainAndRipples() {
      ctx.save();
      ctx.lineCap = 'round';
      for (let i = 0; i < raindrops.length; i++) {
        const d = raindrops[i];
        d.x += d.vx;
        d.y += d.vy;
        if (d.y > H * 0.48 && Math.random() < 0.024 && ripples.length < 10) {
          ripples.push({
            x: d.x,
            y: d.y,
            r: 2.2,
            maxR: 15 + Math.random() * 14,
            alpha: 0.28,
            crimson: d.x < W * 0.45 && Math.random() < 0.45
          });
        }
        if (d.y > H + 18 || d.x < -18) {
          d.x = Math.random() * (W + 36);
          d.y = -18 - Math.random() * 80;
        }
        ctx.strokeStyle = d.blueShift
          ? `rgba(147, 197, 253, ${d.alpha.toFixed(2)})`
          : `rgba(226, 239, 255, ${d.alpha.toFixed(2)})`;
        ctx.lineWidth = 0.9;
        ctx.beginPath();
        ctx.moveTo(d.x, d.y);
        ctx.lineTo(d.x + d.vx * 1.9, d.y + d.len);
        ctx.stroke();
      }

      for (let i = ripples.length - 1; i >= 0; i--) {
        const rp = ripples[i];
        rp.r += 0.48;
        rp.alpha *= 0.945;
        if (rp.alpha < 0.015 || rp.r > rp.maxR) {
          ripples.splice(i, 1);
          continue;
        }
        ctx.strokeStyle = rp.crimson
          ? `rgba(253, 164, 175, ${rp.alpha.toFixed(3)})`
          : `rgba(224, 242, 254, ${rp.alpha.toFixed(3)})`;
        ctx.lineWidth = 0.95;
        ctx.beginPath();
        ctx.ellipse(rp.x, rp.y, rp.r, rp.r * 0.24, 0, 0, Math.PI * 2);
        ctx.stroke();
      }
      ctx.restore();
    }

    function tick(now) {
      if (!isAtmosphereAllowed()) {
        rafId = null;
        return;
      }
      rafId = requestAnimationFrame(tick);
      if (now - lastFrameMs < 42) return;
      lastFrameMs = now;
      ctx.clearRect(0, 0, W, H);
      drawRainAndRipples();
    }

    function syncLoop() {
      if (isAtmosphereAllowed()) {
        if (!rafId) {
          resize();
          if (!raindrops.length) seedParticles();
          lastFrameMs = 0;
          rafId = requestAnimationFrame(tick);
        }
      } else if (rafId) {
        cancelAnimationFrame(rafId);
        rafId = null;
        ctx.clearRect(0, 0, W, H);
      }
    }

    resize();
    seedParticles();
    window.addEventListener('resize', resize, { passive: true });
    document.addEventListener('visibilitychange', syncLoop);
    try {
      const mo = new MutationObserver(syncLoop);
      mo.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
    } catch (_) {}
    window.__tbSyncLamboAurora = syncLoop;
    syncLoop();
  }

  function initMgArmacoSystemAudioButton() {
    const btn = document.getElementById('btnV7MgArmacoSystem');
    const stateEl = document.getElementById('v7MgArmacoState');
    if (!btn) return;

    function refreshStatus() {
      try {
        if (window.AndroidBridge && typeof window.AndroidBridge.getSystemDolbyStatusJson === 'function') {
          const parsed = JSON.parse(window.AndroidBridge.getSystemDolbyStatusJson() || '{}');
          const active = !!parsed.enabled;
          if (stateEl) stateEl.textContent = parsed.pausedForCall ? 'CALL' : (active ? 'ON' : 'OFF');
          btn.classList.toggle('dolby-pill-active', active);
        }
      } catch (_) {}
    }

    btn.addEventListener('click', () => {
      try {
        if (window.AndroidBridge && typeof window.AndroidBridge.openSystemDolbyPanel === 'function') {
          window.AndroidBridge.openSystemDolbyPanel();
        }
      } catch (_) {}
    });

    window.addEventListener('focus', refreshStatus, { passive: true });
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden) refreshStatus();
    });
    refreshStatus();
  }

  const boot = () => {
    initUpperBarCollapseArrow();
    initMgArmacoSystemAudioButton();
    initLamboAuroraAtmosphere();
    initSakuroStatsHud();
    wireMiniPlayerProgressRail();
    wireShortcuts();
    mountSealAndReVancedCard();
    mountGeminiDawCoProducerCard();
    mountPlayerListeningEnhancements();
    mountYouTubeHubEnhancements();
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
