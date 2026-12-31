(() => {
  'use strict';

  const escapeHtml = (typeof window.escapeHtml === 'function')
    ? window.escapeHtml
    : function escapeHtml(str) {
        return String(str == null ? '' : str)
          .replace(/&/g, '&amp;')
          .replace(/</g, '&lt;')
          .replace(/>/g, '&gt;')
          .replace(/"/g, '&quot;')
          .replace(/'/g, '&#39;');
      };
  if (typeof window.escapeHtml !== 'function') window.escapeHtml = escapeHtml;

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
  window.ArmacoYouTube = {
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
        `ENGINE : MGarmac-o v0.1\n` +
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
      const mini = document.getElementById('v01MiniPlayer');
      const slider = document.getElementById('v01SeekSlider');
      if (!mini || !slider || mini.classList.contains('hidden')) return;
      const max = Number(slider.max) || 1000;
      const val = Number(slider.value) || 0;
      const pct = Math.max(0, Math.min(100, (val / max) * 100));
      mini.style.setProperty('--armaco-progress', pct.toFixed(2) + '%');
    };
    const slider = document.getElementById('v01SeekSlider');
    if (slider) {
      slider.addEventListener('input', syncRail);
      slider.addEventListener('change', syncRail);
    }
    setInterval(syncRail, 650);
  }

  // 4. Just Player-style long-press (650ms) on Settings gear opens Stats HUD cleanly without firing click
  function wireShortcuts() {
    const gear = document.getElementById('btnSettingsPrimary');
    if (!gear || gear.dataset.armacoHudWired === '1') return;
    gear.dataset.armacoHudWired = '1';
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
    b.className = 'armaco-studio-btn';
    b.addEventListener('click', onClick);
    return b;
  }

  function styleStudioToggle(btn, active) {
    btn.classList.toggle('is-active', Boolean(active));
  }

  // 5. Silent Background Sync for On-Device yt-dlp + FFmpeg Engine Status (Controls moved to Settings)
  function mountSealAndReVancedCard() {
    const bridge = window.AndroidBridge;
    const oldCard = document.getElementById('armacoSealProCard');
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

    // Deep TIGERBEATS-grade 808 Sub Bass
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
    const oldPlayerCard = document.getElementById('armacoGeminiStudioCard');
    if (oldPlayerCard && oldPlayerCard.parentNode) oldPlayerCard.parentNode.removeChild(oldPlayerCard);

    const bridge = window.AndroidBridge;
    const dawHost = document.getElementById('app');
    if (!dawHost || document.getElementById('armacoGeminiDawCard')) return;

    const card = document.createElement('section');
    card.id = 'armacoGeminiDawCard';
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
        appendChatMsg('ai', 'Running Make It Hit 3 (+ Original) on your active DAW track.');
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
    feed.id = 'armacoGeminiChatFeed';
    feed.className = 'tb-gem-chat-feed hidden';
    card.appendChild(feed);

    // Inline Chat Input Row
    const form = document.createElement('form');
    form.className = 'tb-gem-chat-form';
    const chatInput = document.createElement('input');
    chatInput.type = 'text';
    chatInput.id = 'armacoGeminiUpgradeGoal';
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
      const s = window.S;
      const title = (s && (s.trackTitle || s.nativeTitle || s.trackName || s.fileName)) || txt('v01PlayerTitle') || txt('trackTitleLabel') || 'Loaded Studio Track';
      const bpmRaw = txt('iBpm') || String((s && s.analysis && s.analysis.bpm) || (s && s.bpm) || '');
      const keyRaw = txt('iKey') || String((s && s.analysis && s.analysis.key && s.analysis.key.name) || (s && s.key) || '');
      const lufsRaw = txt('iLufs') || '';
      const peakRaw = txt('iPeak') || '';
      const variantRaw = txt('iVariant') || 'LIVE DSP';
      const activeBuf = s && (s.workingBuf || s.playBuf || s.original || s.buffer);
      const durSec = (activeBuf && Number.isFinite(activeBuf.duration))
        ? Math.round(activeBuf.duration)
        : (s && Number.isFinite(s.nativeDuration) && s.nativeDuration > 0 ? Math.round(s.nativeDuration) : 0);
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
      master.gain.setValueAtTime(0.0, synthCtx.currentTime);
      master.gain.setTargetAtTime(0.85, synthCtx.currentTime, 0.015);
      const compNode = synthCtx.createDynamicsCompressor();
      compNode.threshold.value = -10;
      compNode.ratio.value = 4;
      master.connect(compNode);
      compNode.connect(synthCtx.destination);

      const convolver = synthCtx.createConvolver();
      convolver.buffer = createStudioReverbImpulse(synthCtx, synthSlowedMode ? 2.6 : 1.5, synthSlowedMode ? 2.2 : 3.0);
      const revGain = synthCtx.createGain();
      const baseRev = Number(currentComp.reverbAmount) || 0.35;
      const targetRev = synthSlowedMode ? Math.min(0.85, baseRev + 0.25) : baseRev;
      revGain.gain.setValueAtTime(0.0, synthCtx.currentTime);
      revGain.gain.setTargetAtTime(targetRev, synthCtx.currentTime, 0.015);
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
        master.gain.setValueAtTime(0.86, 0);
        const compNode = off.createDynamicsCompressor();
        compNode.threshold.value = -9;
        compNode.ratio.value = 4;
        master.connect(compNode);
        compNode.connect(off.destination);

        const conv = off.createConvolver();
        conv.buffer = createStudioReverbImpulse(off, synthSlowedMode ? 2.6 : 1.5, synthSlowedMode ? 2.2 : 3.0);
        const revGain = off.createGain();
        revGain.gain.setValueAtTime(synthSlowedMode ? 0.58 : (Number(currentComp.reverbAmount) || 0.32), 0);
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
              const applySettings = () => {
                const dawPreset = presetToDawMap[adv.recommendedPreset] || 'radio_master';
                const presetBtn = document.querySelector(`.preset-pill[data-preset="${dawPreset}"]`);
                if (presetBtn) presetBtn.click();
                const vibeBtn = document.querySelector(`.vibe-version-btn[data-vibe-mode="${adv.recommendedVibe || 'original'}"]`);
                if (vibeBtn) vibeBtn.click();
                if (Number.isFinite(Number(adv.reverbWet))) {
                  const pct = Math.max(0, Math.min(100, Math.round(Number(adv.reverbWet) * 100)));
                  if (typeof window.setReverbMixSmooth === 'function') {
                    window.setReverbMixSmooth(pct);
                  } else {
                    ['v01ReverbSlider', 'playerReverbSlider'].forEach((id) => {
                      const sl = document.getElementById(id);
                      if (sl) {
                        sl.value = String(pct);
                        sl.dispatchEvent(new Event('input', { bubbles: true }));
                      }
                    });
                  }
                }
                if (typeof window.toast === 'function') window.toast('🎛️ Applied Studio AI mix settings');
              };
              if (window.S && window.S.nativeDevicePlayback && typeof window.ensureStudioTrackReadyForMix === 'function') {
                window.ensureStudioTrackReadyForMix('Studio AI Mix', applySettings);
              } else {
                applySettings();
              }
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
    if (document.getElementById('v01ListeningStrip')) return;
    const utilDock = document.getElementById('v01UtilityDock');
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
    strip.id = 'v01ListeningStrip';
    strip.className = 'v01-listening-strip relative z-10 w-full max-w-xl flex flex-wrap items-center justify-center gap-1.5';

    const makePill = (id, text, title) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.id = id;
      b.className = 'daw-btn v01-util-pill v01-listen-pill py-1.5 px-2.5 text-[10.5px] rounded-full font-semibold';
      b.textContent = text;
      b.title = title;
      return b;
    };

    const btnRew10 = makePill('btnV01Rew10', '⏪ -10s', 'Rewind 10 seconds');
    const btnFwd10 = makePill('btnV01Fwd10', '+10s ⏩', 'Forward 10 seconds');
    const btnSkipSil = makePill('btnV01SkipSilence', '⚡ Silence: ' + (skipSilenceOn ? 'ON' : 'Off'), 'Skip silent gaps automatically');
    const btnBoost = makePill('btnV01LoudnessBoost', '🔊 Boost: ' + (loudnessDb > 0 ? `+${loudnessDb}dB` : '0dB'), 'Hardware Loudness Enhancer (+0/+3/+6/+9 dB)');
    const btnLyrics = makePill('btnV01LyricsToggle', '🎙 Lyrics', 'Show Live Synced Lyrics');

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
        const curEl = document.getElementById('v01TimeCur');
        const durEl = document.getElementById('v01TimeDur');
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
    const deckEl = document.getElementById('v01Deck');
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
        .replace(/\.(mp3|m4a|wav|flac|ogg|opus|aac|webm|mp4)$/i, '')
        .replace(/\(official.*?\)|\[official.*?\]|\(lyrics.*?\)|\[lyrics.*?\]|\(audio.*?\)|\(music video.*?\)|\(slowed.*?\)|\[slowed.*?\]|\(sped up.*?\)|\[4k.*?\]|\|.*$/gi, ' ')
        .replace(/\b(super\s+slowed|ultra\s+slowed|extra\s+slowed|slowed\s*\+?\s*reverb|slowed\s+and\s+reverb|slowed\s+reverb|sped\s+up|speed\s+up|nightcore|daycore|bass\s+boosted|bass\s+boost|8d\s+audio|16d\s+audio|3d\s+audio|8d|16d|slowed|reverb|lofi\s+remix|lo-fi\s+mix|dj\s+remix|lyrics\s+video|lyric\s+video|lyrical\s+video|official\s+music\s+video|official\s+video|official\s+audio|full\s+video\s+song|full\s+song|full\s+audio|video\s+song|audio\s+song|lyrics|lyrical|visualizer|extended\s+mix|4k|1080p|hq|hd)\b/gi, ' ')
        .replace(/(?:Armaco MG|MGarmac-o) Audio\s*[—-]\s*No Track Loaded/i, '')
        .replace(/_/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
    }

    function buildBeatSyncLrc(durationSec) {
      const safe = Math.min(360, Math.max(48, Math.round(Number(durationSec) || 120)));
      const cues = ['♪ Tune...', 'Tunee...', 'Beat...', 'Bass...', 'Tune... Tunee...', 'Drop...', 'Flow... ♪', 'Beat... Beat...', 'Vibe...', 'Tunee... ~', 'Sub... Bass...', '♪ Tune...'];
      const step = safe <= 90 ? 4 : 5;
      const lines = [];
      for (let t = 0, i = 0; t < safe; t += step, i++) {
        const mm = String(Math.floor(t / 60)).padStart(2, '0');
        const ss = String(t % 60).padStart(2, '0');
        lines.push(`[${mm}:${ss}.00] ${cues[i % cues.length]}`);
      }
      return lines.join('\n');
    }

    function collectActiveTrackLyricsContext() {
      const titleEl = document.getElementById('v01PlayerTitle');
      const artistEl = document.getElementById('v01PlayerArtist') || document.getElementById('v01MiniArtist');
      const durEl = document.getElementById('v01TimeDur');
      const rawTitle = (titleEl ? titleEl.textContent : '').trim();
      let rawArtist = (artistEl ? artistEl.textContent : '').trim();
      if (/^(TigerBeats Studio|Local Audio|Unknown|ARMaco|ARMAC-O|No Track|Ready|Round YouTube)/i.test(rawArtist)) {
        rawArtist = '';
      }
      let durationSec = Math.round(parseTimeToSec(durEl ? durEl.textContent : '0:00')) || 0;
      let videoId = '';
      let trackUri = '';
      try {
        const ytSt = window.__armacoRoundYt && typeof window.__armacoRoundYt.getState === 'function'
          ? window.__armacoRoundYt.getState()
          : null;
        if (ytSt && ytSt.active && ytSt.videoId) {
          videoId = String(ytSt.videoId);
          if (!rawArtist && ytSt.author) rawArtist = String(ytSt.author);
          if (!durationSec && ytSt.duration > 0) durationSec = Math.round(ytSt.duration);
        }
        const s = window.S;
        if (s) {
          if (!videoId && s.currentYtId) videoId = String(s.currentYtId);
          if (!rawArtist && s.nativeArtist) rawArtist = String(s.nativeArtist);
          if (!trackUri && (s.currentTrackUri || s.nativeTrackUri)) trackUri = String(s.currentTrackUri || s.nativeTrackUri);
          if (!durationSec && s.nativeDuration > 0) durationSec = Math.round(s.nativeDuration);
          if (typeof window.getV01LibraryItems === 'function' && s.currentCrateId) {
            const curItem = window.getV01LibraryItems().find((it) => it && it.id === s.currentCrateId);
            if (curItem) {
              if (!rawArtist && curItem.artist) rawArtist = String(curItem.artist);
              if (!videoId && curItem.ytId) videoId = String(curItem.ytId);
              if (!trackUri && (curItem.androidUri || curItem.uri)) trackUri = String(curItem.androidUri || curItem.uri);
            }
          }
        }
      } catch (_) {}
      const cleaned = cleanTrackQuery(rawTitle);
      return { rawTitle, rawArtist, cleaned, durationSec, videoId, trackUri };
    }

    function openLyricsBrowserForCurrentTrack(hintOverride) {
      const ctx = collectActiveTrackLyricsContext();
      const query = String(hintOverride || ctx.cleaned || ctx.rawTitle || '').trim();
      if (window.AndroidBridge && typeof window.AndroidBridge.openInbuiltLyricsBrowserWithUri === 'function') {
        try {
          window.AndroidBridge.openInbuiltLyricsBrowserWithUri(query, ctx.rawTitle || query, ctx.rawArtist || '', ctx.trackUri || '');
          return;
        } catch (_) {}
      }
      if (window.AndroidBridge && typeof window.AndroidBridge.openInbuiltLyricsBrowser === 'function') {
        try {
          window.AndroidBridge.openInbuiltLyricsBrowser(query, ctx.rawTitle || query, ctx.rawArtist || '');
          return;
        } catch (_) {}
      }
      if (typeof window.toast === 'function') {
        window.toast('Tap ✎ to paste lyrics or ↻ to retry.');
      }
    }

    function renderLyricsNotFoundFallback(cleaned, searchHint, statusMessage) {
      if (!lyricsBody) return;
      lyricsBody.innerHTML = '';
      const wrap = document.createElement('div');
      wrap.className = 'flex flex-col items-center justify-center gap-2.5 py-4 px-3 text-center';

      const msg = document.createElement('p');
      msg.className = 'tb-lyric-empty';
      msg.textContent = statusMessage || 'No matched vocal lyrics. Try Gemini AI or open Lyrics Browser.';
      wrap.appendChild(msg);

      const btnRow = document.createElement('div');
      btnRow.className = 'flex flex-wrap items-center justify-center gap-2';

      const btnAi = document.createElement('button');
      btnAi.type = 'button';
      btnAi.className = 'daw-btn v01-util-pill py-2 px-3.5 text-xs font-extrabold rounded-full inline-flex items-center gap-1.5';
      btnAi.innerHTML = '<span aria-hidden="true">✨</span><span>AI Lyrics</span>';
      btnAi.addEventListener('click', () => runGeminiLyricsTranscription(collectActiveTrackLyricsContext(), false));

      const btnBrowse = document.createElement('button');
      btnBrowse.type = 'button';
      btnBrowse.className = 'daw-btn v01-util-pill py-2 px-3.5 text-xs font-extrabold rounded-full inline-flex items-center gap-1.5';
      btnBrowse.innerHTML = '<svg class="tb-sublogo tb-sublogo-xxs" viewBox="0 0 32 32" aria-hidden="true"><use href="#tb-logo-globe"/></svg><span>Lyrics Browser</span>';
      btnBrowse.addEventListener('click', () => openLyricsBrowserForCurrentTrack(searchHint || cleaned));

      const btnRetry = document.createElement('button');
      btnRetry.type = 'button';
      btnRetry.className = 'daw-btn v01-util-pill py-2 px-3 text-xs font-semibold rounded-full inline-flex items-center gap-1.5';
      btnRetry.innerHTML = '<svg class="tb-sublogo tb-sublogo-xxs" viewBox="0 0 32 32" aria-hidden="true"><use href="#tb-logo-repeat"/></svg><span>Retry</span>';
      btnRetry.addEventListener('click', () => fetchLiveLyrics(true));

      btnRow.append(btnAi, btnBrowse, btnRetry);
      wrap.appendChild(btnRow);
      lyricsBody.appendChild(wrap);
    }

    const pendingLyricsCallbacks = new Map();
    const pendingGeminiLyricsCallbacks = new Map();
    let activeLyricsRequestSeq = 0;

    function decodeBase64JsonSafe(b64) {
      const bin = atob(String(b64 || ''));
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      return JSON.parse(new TextDecoder('utf-8').decode(bytes));
    }

    window.__onArmacoLyricsResult = (cbId, b64) => {
      const resolve = pendingLyricsCallbacks.get(cbId);
      if (!resolve) return;
      pendingLyricsCallbacks.delete(cbId);
      try {
        resolve(decodeBase64JsonSafe(b64));
      } catch (_) {
        resolve({ ok: false });
      }
    };

    window.__onGeminiLyricsResult = (cbId, b64) => {
      const resolve = pendingGeminiLyricsCallbacks.get(cbId);
      if (!resolve) return;
      pendingGeminiLyricsCallbacks.delete(cbId);
      try {
        resolve(decodeBase64JsonSafe(b64));
      } catch (_) {
        resolve({ ok: false, error: 'Failed to decode Gemini lyrics response.' });
      }
    };

    async function runGeminiLyricsTranscription(ctx, silentFallback) {
      const targetCtx = ctx || collectActiveTrackLyricsContext();
      const cleaned = targetCtx.cleaned || cleanTrackQuery(targetCtx.rawTitle || '');
      if (!cleaned) {
        if (!silentFallback && typeof window.toast === 'function') {
          window.toast('Select a song first to transcribe lyrics.');
        }
        return false;
      }
      if (!window.AndroidBridge || typeof window.AndroidBridge.transcribeLyricsWithGeminiAsync !== 'function') {
        if (!silentFallback) {
          renderLyricsNotFoundFallback(cleaned, cleaned, 'Gemini AI transcription requires the Android app bridge.');
        }
        return false;
      }

      const mySeq = ++activeLyricsRequestSeq;
      if (lyricsMeta) lyricsMeta.textContent = `${cleaned} · Gemini AI transcribing…`;
      if (lyricsBody) {
        lyricsBody.innerHTML = '<p class="tb-lyric-empty mono">✨ Transcribing lyrics with Gemini AI…</p>';
      }

      try {
        const res = await new Promise((resolve) => {
          const cbId = 'gemlyr_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
          const timer = setTimeout(() => {
            pendingGeminiLyricsCallbacks.delete(cbId);
            resolve({ ok: false, error: 'Gemini lyrics transcription timed out.' });
          }, 62000);
          pendingGeminiLyricsCallbacks.set(cbId, (payload) => {
            clearTimeout(timer);
            resolve(payload || { ok: false, error: 'Empty response from Gemini AI.' });
          });
          window.AndroidBridge.transcribeLyricsWithGeminiAsync(
            targetCtx.rawTitle || cleaned,
            targetCtx.rawArtist || '',
            targetCtx.trackUri || '',
            '',
            cbId
          );
        });

        if (mySeq !== activeLyricsRequestSeq) return false;

        if (res && res.ok && res.lyrics && String(res.lyrics).trim()) {
          const copyrightLine = res.copyright ? String(res.copyright).trim() : '';
          let fullText = String(res.lyrics).trim();
          if (copyrightLine && !fullText.includes('©')) {
            fullText = `${fullText}\n\n${copyrightLine}`;
          }
          writeCustomLrc(cleaned, fullText);
          loadedLyricsTrack = cleaned;
          const confLabel = res.confidence ? String(res.confidence).charAt(0).toUpperCase() + String(res.confidence).slice(1) : 'Medium';
          const badge = `${res.title || cleaned} · Gemini AI${res.usedAudioBytes ? ' · Audio' : ''} · ${confLabel}`;
          renderLyricsText(fullText, badge);
          if (typeof window.toast === 'function') {
            window.toast(`✨ Lyrics transcribed via Gemini AI (${confLabel})`);
          }
          return true;
        }

        const errText = (res && res.error) ? String(res.error) : 'Gemini could not transcribe lyrics for this track.';
        if (lyricsMeta) lyricsMeta.textContent = `${cleaned} · Gemini AI`;
        renderLyricsNotFoundFallback(cleaned, cleaned, errText);
        if (!silentFallback && typeof window.toast === 'function') {
          window.toast(errText);
        }
        return false;
      } catch (e) {
        if (mySeq !== activeLyricsRequestSeq) return false;
        const errText = (e && e.message) ? String(e.message) : 'Gemini lyrics transcription failed.';
        if (lyricsMeta) lyricsMeta.textContent = `${cleaned} · Gemini AI`;
        renderLyricsNotFoundFallback(cleaned, cleaned, errText);
        if (!silentFallback && typeof window.toast === 'function') {
          window.toast(errText);
        }
        return false;
      }
    }

    window.__onArmacoBrowserLyricsCaptured = (b64) => {
      try {
        const res = decodeBase64JsonSafe(b64);
        const text = (res && (res.syncedLyrics || res.plainLyrics)) || '';
        if (!text.trim()) return;
        const ctx = collectActiveTrackLyricsContext();
        const key = ctx.cleaned || res.title || loadedLyricsTrack;
        if (key) {
          writeCustomLrc(key, text);
          loadedLyricsTrack = key;
        }
        const label = `${res.title || key || 'Lyrics'}${res.source ? ' · ' + res.source : ''}`;
        renderLyricsText(text, label);
        if (typeof window.toast === 'function') window.toast('🎙 Lyrics loaded from Inbuilt Browser!');
      } catch (_) {}
    };

    const LYRIC_FONT_KEY = 'tb_lyric_font_style_v2';
    const DEVANAGARI_RE = /[\u0900-\u097F]/;

    function applyLyricFontStyle(style) {
      const valid = ['running', 'calligraphy', 'script', 'editorial', 'clean'].includes(style) ? style : 'running';
      if (lyricsStage) lyricsStage.setAttribute('data-lyric-font', valid);
      try { localStorage.setItem(LYRIC_FONT_KEY, valid); } catch (_) {}
      document.querySelectorAll('#tbLyricFontStrip [data-lyric-font]').forEach((chip) => {
        const active = chip.dataset.lyricFont === valid;
        chip.classList.toggle('is-active', active);
        chip.setAttribute('aria-pressed', String(active));
      });
    }
    try {
      applyLyricFontStyle(localStorage.getItem(LYRIC_FONT_KEY) || 'running');
    } catch (_) {
      applyLyricFontStyle('running');
    }
    document.querySelectorAll('#tbLyricFontStrip [data-lyric-font]').forEach((chip) => {
      chip.addEventListener('click', () => applyLyricFontStyle(chip.dataset.lyricFont));
    });

    function renderLyricsText(rawText, subtitleLabel) {
      if (!lyricsBody || !lyricsMeta) return;
      lyricsBody.innerHTML = '';
      syncedLines = [];
      activeLineIndex = -1;
      lyricsMeta.textContent = subtitleLabel || 'Lyrics';

      const parsed = parseLrcText(rawText);
      if (parsed.length > 0) {
        syncedLines = parsed;
        const frag = document.createDocumentFragment();
        syncedLines.forEach((line, idx) => {
          const btn = document.createElement('button');
          btn.type = 'button';
          btn.className = 'tb-lyric-line' + (DEVANAGARI_RE.test(line.text) ? ' is-devanagari' : '');
          btn.dataset.lyricIdx = String(idx);
          btn.textContent = line.text;
          btn.addEventListener('click', () => {
            if (typeof window.seek === 'function') window.seek(line.time);
            else if (window.AndroidBridge && typeof window.AndroidBridge.seekDeviceSong === 'function') {
              window.AndroidBridge.seekDeviceSong(Math.round(line.time * 1000));
            }
          });
          frag.appendChild(btn);
        });
        lyricsBody.appendChild(frag);
        syncActiveLyricLine();
        return;
      }

      const plainLines = String(rawText || '').split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
      if (plainLines.length > 0) {
        const frag = document.createDocumentFragment();
        plainLines.forEach((txt) => {
          const p = document.createElement('p');
          p.className = 'tb-lyric-plain' + (DEVANAGARI_RE.test(txt) ? ' is-devanagari' : '');
          p.textContent = txt;
          frag.appendChild(p);
        });
        lyricsBody.appendChild(frag);
      } else {
        renderLyricsNotFoundFallback(loadedLyricsTrack, loadedLyricsTrack);
      }
    }
    window.__tbRenderExternalLyrics = (text, label, key) => {
      if (key) {
        writeCustomLrc(key, text);
        loadedLyricsTrack = key;
      }
      setPlayerStage('lyrics');
      renderLyricsText(text, label || 'YouTube Subtitles');
    };

    async function fetchLiveLyrics(forceReload) {
      if (!lyricsBody || !lyricsMeta) return;
      const ctx = collectActiveTrackLyricsContext();
      const cleaned = ctx.cleaned;
      if (!cleaned) {
        lyricsMeta.textContent = 'Lyrics';
        lyricsBody.innerHTML = '<p class="tb-lyric-empty">Select a song to view lyrics.</p>';
        return;
      }
      if (!forceReload && cleaned === loadedLyricsTrack && lyricsBody.children.length > 0) return;
      loadedLyricsTrack = cleaned;
      syncedLines = [];
      activeLineIndex = -1;
      const mySeq = ++activeLyricsRequestSeq;

      // 1) User-saved custom LRC / browser-captured lyrics first unless force-reloading
      const customMap = readCustomLrcMap();
      if (!forceReload && customMap[cleaned]) {
        renderLyricsText(customMap[cleaned], `${cleaned} · Saved`);
        return;
      }

      // 2) Instant offline Studio Session synced LRC lyrics (e.g., Guzaarish Nights Studio Session)
      const builtinLyrics = window.__TB_BUILTIN_LYRICS;
      if (builtinLyrics && typeof builtinLyrics === 'object') {
        const lowerTitle = cleaned.toLowerCase();
        const curCrate = String((window.S && window.S.currentCrateId) || '').toLowerCase();
        const matchedEntry = builtinLyrics[curCrate] || Object.values(builtinLyrics).find(
          (entry) => entry && entry.match && entry.match.test(lowerTitle)
        );
        if (matchedEntry && matchedEntry.lrc) {
          renderLyricsText(matchedEntry.lrc, matchedEntry.meta || (cleaned + ' · Studio Session Lyrics'));
          return;
        }
      }

      lyricsMeta.textContent = `${cleaned} · Scanning sources…`;
      lyricsBody.innerHTML = '<p class="tb-lyric-empty mono">Scanning local tags, LRCLIB, NetEase, JioSaavn, Captions &amp; Genius…</p>';

      // 3) Native Harsh-Condition Multi-Tier Engine (Offline Cache + Embedded ID3/MP4 + 5 Parallel Providers)
      if (window.AndroidBridge && typeof window.AndroidBridge.fetchHarshLyricsAsync === 'function') {
        try {
          const nativeRes = await new Promise((resolve) => {
            const cbId = 'lyr_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
            const timer = setTimeout(() => {
              pendingLyricsCallbacks.delete(cbId);
              resolve({ ok: false });
            }, 11500);
            pendingLyricsCallbacks.set(cbId, (payload) => {
              clearTimeout(timer);
              resolve(payload || { ok: false });
            });
            window.AndroidBridge.fetchHarshLyricsAsync(
              ctx.rawTitle || cleaned,
              ctx.rawArtist || '',
              ctx.durationSec || 0,
              ctx.videoId || '',
              ctx.trackUri || '',
              !!forceReload,
              cbId
            );
          });

          if (mySeq !== activeLyricsRequestSeq) return;
          if (nativeRes && nativeRes.ok && (nativeRes.syncedLyrics || nativeRes.plainLyrics)) {
            const metaTitle = nativeRes.title || cleaned;
            const metaArtist = nativeRes.artist ? ` · ${nativeRes.artist}` : '';
            const metaSrc = nativeRes.source ? ` (${nativeRes.source}${nativeRes.fromCache ? ' · Offline' : ''})` : '';
            renderLyricsText(nativeRes.syncedLyrics || nativeRes.plainLyrics, `${metaTitle}${metaArtist}${metaSrc}`);
            return;
          }
          const isLocalAudio = !!(ctx.trackUri && (/^(content:|file:|\/)/i.test(ctx.trackUri)));
          if (isLocalAudio && window.AndroidBridge && typeof window.AndroidBridge.transcribeLyricsWithGeminiAsync === 'function') {
            await runGeminiLyricsTranscription(ctx, true);
            return;
          }
          renderLyricsNotFoundFallback(cleaned, (nativeRes && nativeRes.searchHint) || cleaned);
          return;
        } catch (_) {}
      }

      // 4) Web/Desktop Fallback (LRCLIB direct search)
      const apiUrl = 'https://lrclib.net/api/search?q=' + encodeURIComponent(cleaned);
      const isAndroid = !!(window.AndroidBridge && typeof window.AndroidBridge.isAndroidApp === 'function');
      const fetchUrl = isAndroid ? ('/__cors_proxy__?url=' + encodeURIComponent(apiUrl)) : apiUrl;

      try {
        const res = await fetch(fetchUrl, { signal: AbortSignal.timeout(7000) });
        if (!res.ok) throw new Error('HTTP ' + res.status);
        const list = await res.json();
        if (mySeq !== activeLyricsRequestSeq) return;
        if (!Array.isArray(list) || list.length === 0) {
          renderLyricsText(buildBeatSyncLrc(ctx.durationSec), `${cleaned} · Beat Sync`);
          return;
        }
        const best = list.find((x) => x && x.syncedLyrics) || list.find((x) => x && x.plainLyrics) || list[0];
        const metaTxt = `${best.trackName || cleaned}${best.artistName ? ' · ' + best.artistName : ''}`;
        if (best.syncedLyrics) renderLyricsText(best.syncedLyrics, metaTxt);
        else if (best.plainLyrics) renderLyricsText(best.plainLyrics, metaTxt);
        else renderLyricsText(buildBeatSyncLrc(ctx.durationSec), `${cleaned} · Beat Sync`);
      } catch (_) {
        if (mySeq !== activeLyricsRequestSeq) return;
        renderLyricsText(buildBeatSyncLrc(ctx.durationSec), `${cleaned} · Beat Sync`);
      }
    }

    function syncActiveLyricLine() {
      if (!lyricsOpen || !syncedLines.length || !lyricsBody) return;
      const curEl = document.getElementById('v01TimeCur');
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
          const targetTop = Math.max(0, el.offsetTop - (lyricsBody.clientHeight - el.offsetHeight) * 0.44);
          try {
            lyricsBody.scrollTo({ top: targetTop, behavior: 'smooth' });
          } catch (_) {
            lyricsBody.scrollTop = targetTop;
          }
        }
      });
    }

    function renderUpNextStage() {
      if (!upNextList) return;
      upNextList.replaceChildren();
      const allItems = typeof window.getV01LibraryItems === 'function' ? window.getV01LibraryItems() : [];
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
            const t = cleanTrackQuery(document.getElementById('v01PlayerTitle')?.textContent || '');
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
      if (window.__armacoRoundYt && typeof window.__armacoRoundYt.syncBounds === 'function') {
        requestAnimationFrame(() => window.__armacoRoundYt.syncBounds());
      }
    }
    window.__tbSetPlayerStage = setPlayerStage;

    stageTabs.forEach((tab) => {
      tab.addEventListener('click', () => setPlayerStage(tab.dataset.stageTab));
    });
    btnLyrics.addEventListener('click', () => setPlayerStage(activeStage === 'lyrics' ? 'deck' : 'lyrics'));

    document.getElementById('btnTbLyricsAi')?.addEventListener('click', () => runGeminiLyricsTranscription(collectActiveTrackLyricsContext(), false));
    document.getElementById('btnTbLyricsBrowser')?.addEventListener('click', () => openLyricsBrowserForCurrentTrack());
    document.getElementById('btnTbLyricsRefresh')?.addEventListener('click', () => fetchLiveLyrics(true));
    document.getElementById('btnTbLyricsEdit')?.addEventListener('click', () => {
      if (!editorPane || !editorArea) return;
      const cleaned = cleanTrackQuery(document.getElementById('v01PlayerTitle')?.textContent || '');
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
      const cleaned = cleanTrackQuery(document.getElementById('v01PlayerTitle')?.textContent || '');
      writeCustomLrc(cleaned, '');
      if (editorArea) editorArea.value = '';
      if (editorPane) editorPane.classList.add('hidden');
      fetchLiveLyrics(true);
    });
    document.getElementById('btnTbLyricsSave')?.addEventListener('click', () => {
      const ctx = collectActiveTrackLyricsContext();
      const cleaned = ctx.cleaned;
      const text = (editorArea ? editorArea.value : '').trim();
      writeCustomLrc(cleaned, text);
      if (text && window.AndroidBridge && typeof window.AndroidBridge.saveCustomLyricsToNativeCache === 'function') {
        try { window.AndroidBridge.saveCustomLyricsToNativeCache(ctx.rawTitle || cleaned, ctx.rawArtist || '', text, 'Custom'); } catch (_) {}
      }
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
          const ctx = collectActiveTrackLyricsContext();
          const cleaned = ctx.cleaned;
          writeCustomLrc(cleaned, content);
          if (content && window.AndroidBridge && typeof window.AndroidBridge.saveCustomLyricsToNativeCache === 'function') {
            try { window.AndroidBridge.saveCustomLyricsToNativeCache(ctx.rawTitle || cleaned, ctx.rawArtist || '', content, 'Imported .lrc'); } catch (_) {}
          }
          renderLyricsText(content, cleaned || file.name);
        } catch (_) {}
        lrcFileInput.value = '';
      });
    }
    document.getElementById('btnTbUpNextLibrary')?.addEventListener('click', () => {
      if (typeof window.switchV01Screen === 'function') window.switchV01Screen('library');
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

    const btnLauncherIcons = document.getElementById('btnSettingsLauncherIcons');
    if (btnLauncherIcons && !btnLauncherIcons.dataset.bound) {
      btnLauncherIcons.dataset.bound = '1';
      btnLauncherIcons.addEventListener('click', () => {
        if (bridge && typeof bridge.openLauncherSettings === 'function') {
          bridge.openLauncherSettings();
        } else if (typeof window.toast === 'function') {
          window.toast('App Icons settings are available in the Android app.');
        }
      });
    }

    const btnPrivateBrowser = document.getElementById('btnSettingsPrivateBrowser');
    if (btnPrivateBrowser && !btnPrivateBrowser.dataset.bound) {
      btnPrivateBrowser.dataset.bound = '1';
      btnPrivateBrowser.addEventListener('click', () => {
        if (bridge && typeof bridge.openPrivateBrowser === 'function') {
          bridge.openPrivateBrowser('');
        } else if (typeof window.toast === 'function') {
          window.toast('Private Browser is available in the Android app.');
        }
      });
    }

    const btnStudioHub = document.getElementById('btnSettingsStudioHub');
    if (btnStudioHub && !btnStudioHub.dataset.bound) {
      btnStudioHub.dataset.bound = '1';
      btnStudioHub.addEventListener('click', () => {
        if (bridge && typeof bridge.openStudioHub === 'function') {
          bridge.openStudioHub('queue');
        } else if (typeof window.toast === 'function') {
          window.toast('Studio Hub is available in the Android app.');
        }
      });
    }

    const btnFaq = document.getElementById('btnSettingsFaq');
    if (btnFaq && !btnFaq.dataset.bound) {
      btnFaq.dataset.bound = '1';
      btnFaq.addEventListener('click', () => {
        if (bridge && typeof bridge.openStudioHub === 'function') {
          bridge.openStudioHub('faq');
        } else if (typeof window.toast === 'function') {
          window.toast('Support & FAQ is available in the Android app.');
        }
      });
    }

    function refreshSettingsShield(statusObj) {
      let st = statusObj;
      if (!st && bridge && typeof bridge.getUBlockLiteStatusJson === 'function') {
        try { st = JSON.parse(bridge.getUBlockLiteStatusJson() || '{}'); } catch (_) {}
      }
      if (st && typeof st === 'object') {
        const mode = String(st.mode || 'optimal').toLowerCase();
        const enabled = st.enabled !== false;
        if (badge) badge.textContent = enabled ? String(st.modeLabel || mode).toUpperCase() : 'OFF';
        if (stats) {
          const sess = Number(st.sessionBlocked) || 0;
          const life = Number(st.lifetimeBlocked) || 0;
          stats.textContent = enabled
            ? `${sess} blocked now · ${life} total filtered`
            : `Ad Shield disabled · ${life} total filtered`;
        }
        modeBtns.forEach((b) => {
          const target = b.dataset.settingsUbol;
          b.classList.toggle('is-active', target === 'off' ? !enabled : (enabled && target === mode));
        });
      }
      const rv = readRv();
      if (btnSponsor) {
        const on = rv.sponsorBlockEnabled !== false;
        btnSponsor.textContent = on ? '⏭ Smart Skip: ON' : '⏭ Smart Skip: OFF';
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
        if (mode === 'off') {
          if (bridge && typeof bridge.setUBlockLiteOption === 'function') {
            try {
              const next = JSON.parse(bridge.setUBlockLiteOption('enabled', 'false') || '{}');
              refreshSettingsShield(next);
              if (typeof window.toast === 'function') window.toast('🛡 Ad Shield: OFF');
              return;
            } catch (_) {}
          }
          if (bridge && typeof bridge.setAdBlockEnabled === 'function') {
            try { bridge.setAdBlockEnabled(false); } catch (_) {}
          }
          refreshSettingsShield({ enabled: false, mode: 'optimal', modeLabel: 'OFF' });
          return;
        }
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

    const oldUbol = document.getElementById('v01UbolBar');
    if (oldUbol && oldUbol.parentNode) oldUbol.parentNode.removeChild(oldUbol);

    if (document.getElementById('v01YtHubExtras')) return;
    const statusBanner = document.getElementById('v01YtStatusBanner');
    if (!statusBanner || !statusBanner.parentNode) return;

    const RECENT_KEY = 'armaco_v01_yt_recent_searches';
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
    wrap.id = 'v01YtHubExtras';
    wrap.className = 'v01-yt-hub-extras flex flex-col gap-2';

    const moodRow = document.createElement('div');
    moodRow.id = 'v01YtMoodRow';
    moodRow.className = 'v01-yt-chip-scroll flex items-center gap-1.5 overflow-x-auto pb-1';
    MOOD_CHIPS.forEach((chip) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'v01-mood-chip shrink-0 px-3 py-1.5 rounded-full text-[11px] font-semibold transition-all';
      btn.textContent = chip.label;
      btn.dataset.moodQuery = chip.query;
      btn.addEventListener('click', () => {
        moodRow.querySelectorAll('.v01-mood-chip').forEach((c) => c.classList.remove('is-active-chip'));
        btn.classList.add('is-active-chip');
        triggerHubSearch(chip.query);
      });
      moodRow.appendChild(btn);
    });

    const recentRow = document.createElement('div');
    recentRow.id = 'v01YtRecentRow';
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
        pill.className = 'v01-recent-chip px-2.5 py-0.5 rounded-full text-[10px] mono';
        pill.textContent = '◷ ' + q;
        pill.addEventListener('click', () => triggerHubSearch(q));
        recentRow.appendChild(pill);
      });
      const clr = document.createElement('button');
      clr.type = 'button';
      clr.className = 'v01-recent-chip px-2 py-0.5 rounded-full text-[10px] opacity-70';
      clr.textContent = '✕ Clear';
      clr.addEventListener('click', () => {
        try { localStorage.removeItem(RECENT_KEY); } catch (_) {}
        renderRecentSearches();
      });
      recentRow.appendChild(clr);
    }

    function triggerHubSearch(query) {
      const input = document.getElementById('v01YtInput');
      if (input) input.value = query;
      if (typeof window.runV01YoutubeSearchOrExtract === 'function') {
        window.runV01YoutubeSearchOrExtract();
      }
    }

    window.__v01RecordYtSearch = (query) => {
      const clean = String(query || '').trim();
      if (!clean || clean.length < 2) return;
      const list = loadRecentSearches().filter((x) => x.toLowerCase() !== clean.toLowerCase());
      list.unshift(clean);
      try { localStorage.setItem(RECENT_KEY, JSON.stringify(list.slice(0, 6))); } catch (_) {}
      renderRecentSearches();
    };

    window.__v01ShowYtSkeletons = () => {
      const grid = document.getElementById('v01YtResultsGrid');
      if (!grid) return;
      grid.innerHTML = '';
      for (let i = 0; i < 4; i++) {
        const sk = document.createElement('div');
        sk.className = 'v01-yt-skeleton rounded-xl p-3 flex items-center gap-3';
        sk.innerHTML = '<div class="v01-skel-thumb w-28 h-16 rounded-xl shrink-0"></div><div class="flex-1 space-y-2"><div class="v01-skel-line h-3 w-4/5 rounded"></div><div class="v01-skel-line h-2.5 w-3/5 rounded"></div></div>';
        grid.appendChild(sk);
      }
    };

    let autoHydrated = false;
    const ytTabBtn = document.querySelector('[data-v01-tab="youtube"]');
    if (ytTabBtn) {
      ytTabBtn.addEventListener('click', () => {
        if (autoHydrated) return;
        autoHydrated = true;
        const input = document.getElementById('v01YtInput');
        if (input && !input.value.trim()) {
          const recents = loadRecentSearches();
          const initialQ = recents[0] || 'Trending Music Hits 2025';
          const firstChip = moodRow.querySelector('.v01-mood-chip');
          if (!recents[0] && firstChip) firstChip.classList.add('is-active-chip');
          setTimeout(() => triggerHubSearch(initialQ), 180);
        }
      });
    }

    renderRecentSearches();
  }

  function initUpperBarCollapseArrow() {
    const wrap = document.getElementById('v01UpperHeaderWrap');
    const btn = document.getElementById('btnV01ToggleUpperBar');
    const txt = document.getElementById('v01UpperBarToggleText');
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

    const OVERLAY_IDS = [
      'settingsModal', 'googleAuthModal', 'exportModal', 'v01QueueModal',
      'v01QuickActionSheet', 'slSystemModal', 'tbProfileHubModal', 'tbNotifModal',
      'v01LibraryPlaylistModal', 'whatsNewModal', 'tourModal', 'shortcutsModal',
      'variantPanel', 'v01ObsidianFuryModal', 'progress'
    ];
    function hasOpenOverlay() {
      for (let i = 0; i < OVERLAY_IDS.length; i++) {
        const el = document.getElementById(OVERLAY_IDS[i]);
        if (!el) continue;
        if (OVERLAY_IDS[i] === 'v01ObsidianFuryModal') {
          if (el.classList.contains('open')) return true;
        } else if (!el.classList.contains('hidden')) {
          return true;
        }
      }
      return false;
    }

    function isAtmosphereAllowed() {
      const root = document.documentElement;
      return root.classList.contains('obsidian-fury-armaco') &&
        !root.classList.contains('low-ram-guard') &&
        !document.hidden &&
        !hasOpenOverlay();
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
      OVERLAY_IDS.forEach((id) => {
        const el = document.getElementById(id);
        if (el) mo.observe(el, { attributes: true, attributeFilter: ['class'] });
      });
    } catch (_) {}
    window.__tbSyncLamboAurora = syncLoop;
    syncLoop();
  }

  // 10. Aurora Sakura Realistic Beat-Reactive Firefly ("Jugnu") Group Engine
  //     5 organic firefly clusters hovering across the moonlit waterfall, foliage & rose-petal lake.
  //     Live song beats, bass/mid/treble frequency energy & playback speed dynamically control
  //     their flight velocity, swarm swirl, bioluminescent flash frequency, and subtle water glints.
  function initAuroraSakuraJugnuGroups() {
    if (document.getElementById('tbAuroraJugnuCanvas')) return;
    const canvas = document.createElement('canvas');
    canvas.id = 'tbAuroraJugnuCanvas';
    canvas.setAttribute('aria-hidden', 'true');
    document.body.prepend(canvas);

    const ctx = canvas.getContext('2d', { alpha: true });
    if (!ctx) return;

    let W = 360;
    let H = 640;
    let rafId = null;
    let lastFrameMs = 0;

    // Reusable FFT scratch buffer (zero per-frame allocations)
    let fftBins = new Uint8Array(64);
    let smoothBass = 0;
    let smoothMid = 0;
    let smoothHigh = 0;
    let bassAverage = 0.08;
    let beatPulse = 0;
    let beatEnergyHold = 0;
    let syntheticBeatClock = 0;

    // 5 natural landscape anchor zones aligned with the Aurora Sakura waterfall & rose-petal lake scene
    const GROUP_ANCHORS = [
      { rx: 0.36, ry: 0.38, spreadX: 0.13, spreadY: 0.10, count: 8, hueBias: 0 }, // Waterfall mist & glow
      { rx: 0.14, ry: 0.44, spreadX: 0.11, spreadY: 0.14, count: 7, hueBias: 0 }, // Left moonlit shoreline trees
      { rx: 0.84, ry: 0.42, spreadX: 0.11, spreadY: 0.13, count: 7, hueBias: 1 }, // Right foliage & coupe ledge
      { rx: 0.50, ry: 0.78, spreadX: 0.28, spreadY: 0.12, count: 9, hueBias: 0 }, // Floating crimson rose-petal lake
      { rx: 0.64, ry: 0.22, spreadX: 0.18, spreadY: 0.09, count: 6, hueBias: 2 }  // High aurora canopy drift
    ];

    const groups = [];
    const fireflies = [];

    // Pre-rendered soft bioluminescent glow sprites for razor-smooth 60fps performance
    function createGlowSprite(coreHex, innerRgba, midRgba, outerRgba) {
      const sp = document.createElement('canvas');
      sp.width = 48;
      sp.height = 48;
      const gctx = sp.getContext('2d');
      const g = gctx.createRadialGradient(24, 24, 0.5, 24, 24, 24);
      g.addColorStop(0.0, coreHex);
      g.addColorStop(0.16, innerRgba);
      g.addColorStop(0.45, midRgba);
      g.addColorStop(1.0, outerRgba);
      gctx.fillStyle = g;
      gctx.fillRect(0, 0, 48, 48);
      return sp;
    }

    const SPRITE_JUGNU_GOLD = createGlowSprite(
      'rgba(255, 255, 232, 1.0)',
      'rgba(232, 255, 118, 0.92)',
      'rgba(217, 249, 75, 0.30)',
      'rgba(190, 242, 100, 0.0)'
    );
    const SPRITE_JUGNU_AMBER = createGlowSprite(
      'rgba(255, 251, 224, 1.0)',
      'rgba(253, 224, 71, 0.90)',
      'rgba(245, 158, 11, 0.28)',
      'rgba(245, 158, 11, 0.0)'
    );
    const SPRITE_JUGNU_SAKURA = createGlowSprite(
      'rgba(255, 248, 252, 1.0)',
      'rgba(255, 196, 228, 0.88)',
      'rgba(244, 114, 182, 0.24)',
      'rgba(192, 132, 252, 0.0)'
    );

    function resize() {
      W = Math.max(240, Math.min(720, Math.round(window.innerWidth || 360)));
      H = Math.max(420, Math.min(1280, Math.round(window.innerHeight || 640)));
      canvas.width = W;
      canvas.height = H;
    }

    function seedFireflyGroups() {
      groups.length = 0;
      fireflies.length = 0;
      for (let gIdx = 0; gIdx < GROUP_ANCHORS.length; gIdx++) {
        const cfg = GROUP_ANCHORS[gIdx];
        const grp = {
          baseX: cfg.rx * W,
          baseY: cfg.ry * H,
          x: cfg.rx * W,
          y: cfg.ry * H,
          spreadX: cfg.spreadX * W,
          spreadY: cfg.spreadY * H,
          driftPhaseX: Math.random() * Math.PI * 2,
          driftPhaseY: Math.random() * Math.PI * 2,
          driftSpeed: 0.28 + Math.random() * 0.24,
          swirlDir: gIdx % 2 === 0 ? 1 : -1
        };
        groups.push(grp);

        for (let i = 0; i < cfg.count; i++) {
          const depth = 0.48 + Math.random() * 0.72; // 0.48 (far) .. 1.20 (near)
          const angle = Math.random() * Math.PI * 2;
          const dist = Math.sqrt(Math.random());
          const startX = grp.baseX + Math.cos(angle) * grp.spreadX * dist;
          const startY = grp.baseY + Math.sin(angle) * grp.spreadY * dist;

          // Realistic natural firefly spectrum: mostly chartreuse-gold & warm amber, tiny sakura aurora sparkle on high cluster
          let sprite = SPRITE_JUGNU_GOLD;
          const rTone = Math.random();
          if (cfg.hueBias === 2 && rTone < 0.34) sprite = SPRITE_JUGNU_SAKURA;
          else if (rTone < 0.38) sprite = SPRITE_JUGNU_AMBER;

          fireflies.push({
            groupIdx: gIdx,
            x: startX,
            y: startY,
            prevX: startX,
            prevY: startY,
            vx: (Math.random() - 0.5) * 0.45,
            vy: (Math.random() - 0.5) * 0.45,
            depth,
            baseSize: (5.5 + Math.random() * 6.5) * depth,
            wingPhase: Math.random() * Math.PI * 2,
            wanderPhase: Math.random() * Math.PI * 2,
            wanderFreq: 0.7 + Math.random() * 0.9,
            // Photinus pyralis realistic asymmetric flash cycle (sharp warm-up, smooth exponential tail)
            blinkPhase: Math.random() * Math.PI * 2,
            blinkRate: 0.75 + Math.random() * 0.85,
            beatSensitivity: 0.65 + Math.random() * 0.55,
            flashBoost: 0,
            sprite
          });
        }
      }
    }

    const JUGNU_OVERLAY_IDS = [
      'settingsModal', 'googleAuthModal', 'exportModal', 'v01QueueModal',
      'v01QuickActionSheet', 'slSystemModal', 'tbProfileHubModal', 'tbNotifModal',
      'v01LibraryPlaylistModal', 'whatsNewModal', 'tourModal', 'shortcutsModal',
      'variantPanel', 'v01ObsidianFuryModal', 'progress'
    ];
    function hasOpenOverlay() {
      for (let i = 0; i < JUGNU_OVERLAY_IDS.length; i++) {
        const el = document.getElementById(JUGNU_OVERLAY_IDS[i]);
        if (!el) continue;
        if (JUGNU_OVERLAY_IDS[i] === 'v01ObsidianFuryModal') {
          if (el.classList.contains('open')) return true;
        } else if (!el.classList.contains('hidden')) {
          return true;
        }
      }
      return false;
    }

    function isJugnuAllowed() {
      const root = document.documentElement;
      return root.classList.contains('armaco-violet-theme') &&
        !root.classList.contains('low-ram-guard') &&
        !document.hidden &&
        !hasOpenOverlay();
    }

    function sampleSongBeatAndFrequency(dtSec) {
      let bass = 0;
      let mid = 0;
      let high = 0;
      let playing = false;
      let rateMul = 1.0;

      try {
        const S = window.S;
        playing = !!(
          (S && (S.playing || S.isPlaying)) ||
          window.__armacoGeminiSynthPlaying ||
          document.querySelector('#v01Deck.is-playing-deck')
        );
        const rawRate = Number((S && (S.rate || S.playbackRate)) || 1.0);
        if (Number.isFinite(rawRate) && rawRate >= 0.5 && rawRate <= 2.2) {
          rateMul = rawRate;
        }

        const analyser = S && (S.analyserOut || S.analyser);
        let gotLiveFft = false;
        if (playing && analyser && typeof analyser.getByteFrequencyData === 'function') {
          const binCount = analyser.frequencyBinCount || 64;
          if (fftBins.length !== binCount) fftBins = new Uint8Array(binCount);
          analyser.getByteFrequencyData(fftBins);

          // Split spectrum: Sub/Kick Bass (bins 1..10), Vocal/Mid (bins 11..44), Shimmer/High (bins 45..110)
          const bEnd = Math.min(binCount, 12);
          const mEnd = Math.min(binCount, 48);
          const hEnd = Math.min(binCount, 120);
          let bSum = 0, mSum = 0, hSum = 0;
          for (let i = 1; i < bEnd; i++) bSum += fftBins[i];
          for (let i = bEnd; i < mEnd; i++) mSum += fftBins[i];
          for (let i = mEnd; i < hEnd; i++) hSum += fftBins[i];

          bass = bEnd > 1 ? bSum / ((bEnd - 1) * 255) : 0;
          mid = mEnd > bEnd ? mSum / ((mEnd - bEnd) * 255) : 0;
          high = hEnd > mEnd ? hSum / ((hEnd - mEnd) * 255) : 0;
          if (bass + mid + high > 0.03) gotLiveFft = true;
        }

        // Native ExoPlayer / hardware playback fallback (syncs smoothly to S.curBass + musical tempo pulse)
        if (playing && !gotLiveFft) {
          syntheticBeatClock += dtSec * rateMul;
          const nativeBass = Number(S && S.curBass);
          const beatCycle = (syntheticBeatClock * 2.02) % 1.0; // ~121 BPM organic groove pulse
          const kickEnv = Math.exp(-beatCycle * 6.5);
          const snareEnv = Math.exp(-(((syntheticBeatClock * 2.02 + 0.5) % 1.0)) * 8.0);
          const grooveSwirl = 0.5 + 0.5 * Math.sin(syntheticBeatClock * 1.35);

          if (Number.isFinite(nativeBass) && nativeBass > 0.02) {
            bass = Math.min(1.0, nativeBass * 0.85 + kickEnv * 0.25);
          } else {
            bass = 0.16 + kickEnv * 0.56;
          }
          mid = 0.18 + snareEnv * 0.36 + grooveSwirl * 0.18;
          high = 0.12 + 0.28 * Math.abs(Math.sin(syntheticBeatClock * 4.3)) + kickEnv * 0.22;
        }
      } catch (_) {}

      // Smooth envelopes + Beat Onset Detector (flux over rolling bass floor)
      smoothBass += (bass - smoothBass) * Math.min(1, dtSec * 14);
      smoothMid += (mid - smoothMid) * Math.min(1, dtSec * 11);
      smoothHigh += (high - smoothHigh) * Math.min(1, dtSec * 13);

      bassAverage += (smoothBass - bassAverage) * Math.min(1, dtSec * 2.4);
      const flux = smoothBass - bassAverage * 1.16;
      if (playing && flux > 0.055 && smoothBass > 0.18) {
        const hitStrength = Math.min(1.0, flux * 3.8);
        beatPulse = Math.max(beatPulse, hitStrength);
        beatEnergyHold = Math.min(1.0, beatEnergyHold + hitStrength * 0.45);
      } else {
        beatPulse = Math.max(0, beatPulse - dtSec * 3.4);
        beatEnergyHold = Math.max(0, beatEnergyHold - dtSec * 0.85);
      }

      return {
        playing,
        rateMul,
        bass: smoothBass,
        mid: smoothMid,
        high: smoothHigh,
        beat: beatPulse,
        energy: playing ? Math.min(1.0, smoothBass * 0.50 + smoothMid * 0.32 + smoothHigh * 0.18) : 0
      };
    }

    function tick(now) {
      if (!isJugnuAllowed()) {
        rafId = null;
        return;
      }
      rafId = requestAnimationFrame(tick);
      if (lastFrameMs && now - lastFrameMs < 24) return; // Smooth ~40fps battery-friendly silk
      const dtSec = lastFrameMs ? Math.min(0.06, Math.max(0.012, (now - lastFrameMs) / 1000)) : 0.025;
      lastFrameMs = now;

      const audio = sampleSongBeatAndFrequency(dtSec);

      // Dynamic speed & flash frequency driven directly by song beat, frequency energy & playback speed
      const speedMul = audio.playing
        ? (0.95 + audio.energy * 1.55 + audio.beat * 1.35) * audio.rateMul
        : 0.62;
      const blinkFreqMul = audio.playing
        ? (1.15 + audio.mid * 1.25 + audio.high * 1.10 + audio.beat * 0.95) * audio.rateMul
        : 0.72;

      // Update each firefly group's organic wandering cluster center
      for (let gIdx = 0; gIdx < groups.length; gIdx++) {
        const grp = groups[gIdx];
        const cfg = GROUP_ANCHORS[gIdx];
        grp.baseX = cfg.rx * W;
        grp.baseY = cfg.ry * H;
        grp.spreadX = cfg.spreadX * W;
        grp.spreadY = cfg.spreadY * H;

        grp.driftPhaseX += dtSec * grp.driftSpeed * (0.75 + speedMul * 0.42);
        grp.driftPhaseY += dtSec * (grp.driftSpeed * 1.27) * (0.75 + speedMul * 0.42);

        const roamX = Math.sin(grp.driftPhaseX) * (W * 0.055) + Math.cos(grp.driftPhaseX * 0.53) * (W * 0.025);
        const roamY = Math.cos(grp.driftPhaseY) * (H * 0.032) - audio.beat * 10 * grp.swirlDir;
        grp.x = grp.baseX + roamX;
        grp.y = grp.baseY + roamY;
      }

      ctx.clearRect(0, 0, W, H);
      ctx.save();
      ctx.globalCompositeOperation = 'lighter';

      for (let i = 0; i < fireflies.length; i++) {
        const f = fireflies[i];
        const grp = groups[f.groupIdx];
        f.prevX = f.x;
        f.prevY = f.y;

        // Organic wing-curl wandering + gentle cluster spring cohesion + subtle orbital swirl on beats
        f.wanderPhase += dtSec * f.wanderFreq * speedMul;
        const dxToGroup = grp.x - f.x;
        const dyToGroup = grp.y - f.y;
        const normDist = Math.hypot(dxToGroup / Math.max(1, grp.spreadX), dyToGroup / Math.max(1, grp.spreadY));

        // Pull back gently if drifting outside group envelope
        const pull = normDist > 0.75 ? (0.45 + normDist * 0.75) : 0.18;
        const swirlAngle = Math.atan2(dyToGroup, dxToGroup) + Math.PI * 0.5 * grp.swirlDir;
        const swirlForce = (14 + audio.energy * 26 + audio.beat * 34) * f.depth;

        const curlX = Math.cos(f.wanderPhase * 1.7 + f.wingPhase) * 24 + Math.cos(swirlAngle) * swirlForce * 0.35;
        const curlY = Math.sin(f.wanderPhase * 1.35 + f.wingPhase) * 20 + Math.sin(swirlAngle) * swirlForce * 0.25 - audio.beat * 14;

        f.vx += (dxToGroup * pull * 0.55 + curlX) * dtSec * 0.55;
        f.vy += (dyToGroup * pull * 0.55 + curlY) * dtSec * 0.55;

        // Beat transient wing-flutter impulse
        if (audio.beat > 0.32 && Math.random() < 0.22 * f.beatSensitivity) {
          const kickAng = Math.random() * Math.PI * 2;
          const kickMag = (18 + audio.beat * 44) * f.depth;
          f.vx += Math.cos(kickAng) * kickMag * dtSec * 4.2;
          f.vy += (Math.sin(kickAng) * kickMag - 12) * dtSec * 4.2;
          f.flashBoost = Math.min(1.0, f.flashBoost + audio.beat * 0.75);
        }

        // Air damping + velocity clamp scaled by live song speed
        const damp = Math.pow(0.92, dtSec * 60);
        f.vx *= damp;
        f.vy *= damp;
        const maxV = (26 + speedMul * 32) * f.depth;
        const vMag = Math.hypot(f.vx, f.vy);
        if (vMag > maxV) {
          const s = maxV / vMag;
          f.vx *= s;
          f.vy *= s;
        }

        f.x += f.vx * dtSec * (0.95 + speedMul * 0.45);
        f.y += f.vy * dtSec * (0.95 + speedMul * 0.45);

        // Soft screen boundary cushion
        if (f.x < 8) { f.x = 8; f.vx = Math.abs(f.vx) * 0.6; }
        else if (f.x > W - 8) { f.x = W - 8; f.vx = -Math.abs(f.vx) * 0.6; }
        if (f.y < 14) { f.y = 14; f.vy = Math.abs(f.vy) * 0.6; }
        else if (f.y > H - 14) { f.y = H - 14; f.vy = -Math.abs(f.vy) * 0.6; }

        // Authentic firefly flash envelope: quick warm peak + dark rest pause, accelerated by song frequency
        f.blinkPhase = (f.blinkPhase + dtSec * f.blinkRate * blinkFreqMul * 1.45) % (Math.PI * 2);
        f.flashBoost = Math.max(0, f.flashBoost - dtSec * 2.1);

        const rawWave = Math.sin(f.blinkPhase);
        // Asymmetric biological pulse: bright lantern glow during positive crest, dim ember during trough
        const bioPulse = rawWave > 0 ? Math.pow(rawWave, 1.45) : 0.08 + 0.08 * (1 + rawWave);
        const glowIntensity = Math.min(
          1.0,
          0.14 + bioPulse * 0.68 + f.flashBoost * 0.48 + audio.beat * 0.24 * f.beatSensitivity + audio.high * 0.16
        );

        const radius = f.baseSize * (0.72 + glowIntensity * 0.56 + audio.bass * 0.22);

        // Subtle luminous flight micro-trail during fast beat swoops
        if (vMag > 24 && glowIntensity > 0.42) {
          ctx.strokeStyle = `rgba(232, 255, 130, ${(glowIntensity * 0.22).toFixed(3)})`;
          ctx.lineWidth = Math.max(0.8, 1.4 * f.depth);
          ctx.beginPath();
          ctx.moveTo(f.prevX, f.prevY);
          ctx.lineTo(f.x, f.y);
          ctx.stroke();
        }

        // Draw realistic layered bioluminescent aura + crisp pinpoint insect lantern core
        ctx.globalAlpha = Math.min(0.96, glowIntensity * (0.65 + f.depth * 0.35));
        ctx.drawImage(f.sprite, f.x - radius, f.y - radius, radius * 2, radius * 2);

        if (glowIntensity > 0.35) {
          ctx.globalAlpha = Math.min(1.0, glowIntensity);
          ctx.fillStyle = '#FFFFF0';
          ctx.beginPath();
          ctx.arc(f.x, f.y, Math.max(0.85, 1.45 * f.depth * (0.8 + glowIntensity * 0.35)), 0, Math.PI * 2);
          ctx.fill();
        }

        // Whisper-soft mirrored reflection glint on the lower rose-petal lake surface
        if (f.y > H * 0.62 && glowIntensity > 0.38) {
          const reflY = f.y + (10 + (1.2 - f.depth) * 10);
          if (reflY < H - 4) {
            ctx.globalAlpha = glowIntensity * 0.16;
            ctx.drawImage(f.sprite, f.x - radius * 1.15, reflY - radius * 0.28, radius * 2.3, radius * 0.56);
          }
        }
      }

      ctx.restore();
    }

    function syncLoop() {
      if (isJugnuAllowed()) {
        if (!rafId) {
          resize();
          if (!fireflies.length) seedFireflyGroups();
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
    seedFireflyGroups();
    window.addEventListener('resize', () => {
      resize();
      if (!fireflies.length) seedFireflyGroups();
    }, { passive: true });
    document.addEventListener('visibilitychange', syncLoop);
    try {
      const mo = new MutationObserver(syncLoop);
      mo.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
      JUGNU_OVERLAY_IDS.forEach((id) => {
        const el = document.getElementById(id);
        if (el) mo.observe(el, { attributes: true, attributeFilter: ['class'] });
      });
    } catch (_) {}
    window.__tbSyncAuroraJugnu = syncLoop;
    syncLoop();
  }

  function initMgArmacoSystemAudioButton() {
    const btn = document.getElementById('btnV01MgArmacoSystem');
    const stateEl = document.getElementById('v01MgArmacoState');
    if (!btn) return;

    function refreshStatus() {
      try {
        if (window.AndroidBridge && typeof window.AndroidBridge.getSystemArmacoStatusJson === 'function') {
          const parsed = JSON.parse(window.AndroidBridge.getSystemArmacoStatusJson() || '{}');
          const active = !!parsed.enabled;
          const isSongLover = !!parsed.songLover;
          if (stateEl) {
            stateEl.textContent = parsed.pausedForCall
              ? 'CALL'
              : (active ? (isSongLover ? 'HI-FI' : 'ON') : 'OFF');
          }
          btn.classList.toggle('armaco-pill-active', active);
          const presetLabel = parsed.preset || 'Song Lover';
          const boostLabel = typeof parsed.cleanBoostDb === 'number' && parsed.cleanBoostDb > 0
            ? ` · Clean +${parsed.cleanBoostDb.toFixed(1)} dB`
            : '';
          btn.title = active
            ? `MGarmac-o System Audio: ${presetLabel}${boostLabel}`
            : 'Open MGarmac-o System Audio (Surround Visualizer, Volume Leveler, Dialogue Enhancer & Song Lover Mode)';
        }
      } catch (_) {}
    }

    btn.addEventListener('click', () => {
      try {
        if (window.AndroidBridge && typeof window.AndroidBridge.openSystemArmacoPanel === 'function') {
          window.AndroidBridge.openSystemArmacoPanel();
        }
      } catch (_) {}
    });

    window.addEventListener('focus', refreshStatus, { passive: true });
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden) refreshStatus();
    });
    refreshStatus();
  }

  function mountRoundDiscYouTubeFlipPortal() {
    const deck = document.getElementById('v01Deck');
    const slot = document.getElementById('v01RoundYtSlot');
    const controls = document.getElementById('v01DiscYtControls');
    const btnFlip = document.getElementById('btnV01DiscFlip');
    const btnPower = document.getElementById('btnV01DiscYtPower');
    const canvas = document.getElementById('v01DiscCanvas');
    const mgSpin = document.getElementById('v01CenterMgSpin');
    const playBadge = document.getElementById('v01DiscPlayBadge');
    const tonearm = document.getElementById('v01Tonearm');
    const tonearmRest = document.getElementById('v01TonearmRest');
    if (!deck || !slot || !controls) return;

    if (!document.getElementById('tb-round-yt-flip-css')) {
      const style = document.createElement('style');
      style.id = 'tb-round-yt-flip-css';
      style.textContent =
        '#v01Deck{transition:transform 360ms cubic-bezier(.22,1,.36,1);transform-style:preserve-3d;}' +
        '#v01Deck.tb-yt-flip-anim{transform:perspective(800px) rotateY(90deg) scale(0.95);}' +
        '#v01Deck.is-yt-backside #v01DiscCanvas,#v01Deck.is-yt-backside #v01CenterMgSpin,#v01Deck.is-yt-backside #v01DiscPlayBadge,#v01Deck.is-yt-backside #v01Tonearm,#v01Deck.is-yt-backside #v01TonearmRest{opacity:0!important;pointer-events:none!important;}' +
        '#v01Deck.is-yt-backside #v01RoundYtSlot{display:flex!important;}' +
        '#btnV01DiscFlip,#btnV01DiscYtPower{min-height:32px;backdrop-filter:blur(10px);}';
      document.head.appendChild(style);
    }

    const state = {
      active: false,
      playing: false,
      showingBack: false,
      videoId: '',
      title: '',
      author: '',
      currentTime: 0,
      duration: 0
    };

    function formatClock(sec) {
      const s = Math.max(0, Math.floor(Number(sec) || 0));
      const m = Math.floor(s / 60);
      const r = s % 60;
      return `${m}:${String(r).padStart(2, '0')}`;
    }

    function isDeckScreenVisible() {
      const playerScreen = document.getElementById('v01ScreenPlayer');
      if (!playerScreen || playerScreen.classList.contains('hidden') || playerScreen.style.display === 'none') {
        return false;
      }
      if (deck.classList.contains('hidden')) return false;
      const r = deck.getBoundingClientRect();
      return r.width > 40 && r.height > 40 && r.bottom > 0 && r.top < window.innerHeight;
    }

    function measureCircularSlot() {
      const target = (!slot.classList.contains('hidden') && slot.getBoundingClientRect().width > 40) ? slot : deck;
      const r = target.getBoundingClientRect();
      const inset = target === deck ? 14 : 2;
      const size = Math.max(64, Math.min(r.width, r.height) - inset * 2);
      const left = r.left + (r.width - size) / 2;
      const top = r.top + (r.height - size) / 2;
      return { left, top, size };
    }

    function refreshControlsUi() {
      const hasSession = state.active || Boolean(state.videoId);
      controls.classList.toggle('hidden', !hasSession);
      deck.classList.toggle('is-yt-backside', state.active && state.showingBack);
      slot.classList.toggle('hidden', !(state.active && state.showingBack));

      if (btnFlip) {
        btnFlip.textContent = (state.active && state.showingBack) ? '↻ MG' : '↻ YT';
      }
      if (btnPower) {
        btnPower.textContent = state.active ? '⏻ ON' : '⏻ OFF';
        btnPower.classList.toggle('text-emerald-300', state.active);
        btnPower.classList.toggle('border-emerald-400/60', state.active);
        btnPower.classList.toggle('text-rose-300', !state.active);
        btnPower.classList.toggle('border-rose-400/60', !state.active);
      }

      if (state.active) {
        const icon = state.playing ? '⏸' : '▶';
        const playBtn = document.getElementById('btnV01PlayPause');
        const miniPlay = document.getElementById('btnV01MiniPlay');
        if (playBtn) playBtn.textContent = icon;
        if (miniPlay) miniPlay.textContent = icon;
        if (playBadge) playBadge.textContent = icon;
        const liveTxt = document.getElementById('armacoDeckLiveText');
        if (liveTxt) liveTxt.textContent = state.playing ? 'YT DISC LIVE' : 'YT PAUSED';
        deck.classList.toggle('is-playing-deck', state.playing);
        const curEl = document.getElementById('v01TimeCur');
        const durEl = document.getElementById('v01TimeDur');
        if (curEl && state.currentTime >= 0) curEl.textContent = formatClock(state.currentTime);
        if (durEl && state.duration > 0) durEl.textContent = formatClock(state.duration);
        if (typeof window.__setTonearmState === 'function' && !state.showingBack) {
          window.__setTonearmState(state.playing ? 'playing' : 'parked');
        }
      }
    }

    function syncBounds() {
      if (!state.active) return;
      if (!window.AndroidBridge || typeof window.AndroidBridge.updateRoundDiscYouTubeBounds !== 'function') return;
      const shouldShow = state.showingBack && isDeckScreenVisible();
      const box = measureCircularSlot();
      try {
        window.AndroidBridge.updateRoundDiscYouTubeBounds(box.left, box.top, box.size, shouldShow);
      } catch (_) {}
    }

    function animateFlipTo(showBack) {
      deck.classList.add('tb-yt-flip-anim');
      setTimeout(() => {
        state.showingBack = showBack;
        refreshControlsUi();
        deck.classList.remove('tb-yt-flip-anim');
        requestAnimationFrame(() => syncBounds());
        setTimeout(() => syncBounds(), 260);
      }, 170);
    }

    function openOnBackSide(videoId, title, author) {
      const cleanId = String(videoId || '').trim();
      if (!cleanId) return;
      state.videoId = cleanId;
      state.title = title || 'YouTube Mini Disc';
      state.author = author || 'YouTube · MGarmac-o Shield';
      state.active = true;
      state.showingBack = true;
      refreshControlsUi();

      if (window.AndroidBridge && typeof window.AndroidBridge.openRoundDiscYouTube === 'function') {
        const showNow = isDeckScreenVisible();
        const box = measureCircularSlot();
        try {
          window.AndroidBridge.openRoundDiscYouTube(
            cleanId,
            state.title,
            state.author,
            box.left,
            box.top,
            box.size,
            showNow
          );
        } catch (_) {}
        setTimeout(() => syncBounds(), 220);
        setTimeout(() => syncBounds(), 650);
      }
    }

    function close(keepLastVideoMeta = false) {
      const wasActive = state.active;
      state.active = false;
      state.playing = false;
      state.showingBack = false;
      state.currentTime = 0;
      state.duration = 0;
      if (!keepLastVideoMeta) {
        state.videoId = '';
      }
      if (wasActive && window.AndroidBridge && typeof window.AndroidBridge.closeRoundDiscYouTube === 'function') {
        try { window.AndroidBridge.closeRoundDiscYouTube(); } catch (_) {}
      }
      refreshControlsUi();
    }

    btnFlip?.addEventListener('click', (e) => {
      e.stopPropagation();
      if (!state.active && state.videoId) {
        openOnBackSide(state.videoId, state.title, state.author);
        return;
      }
      if (state.active) {
        animateFlipTo(!state.showingBack);
      }
    });

    btnPower?.addEventListener('click', (e) => {
      e.stopPropagation();
      if (state.active) {
        close(true);
        if (typeof window.toast === 'function') window.toast('⏻ Round YouTube Mini-Browser turned OFF (MG Logo restored)');
      } else if (state.videoId) {
        openOnBackSide(state.videoId, state.title, state.author);
        if (typeof window.toast === 'function') window.toast('⏻ Round YouTube Mini-Browser turned ON');
      }
    });

    window.__onRoundDiscYtState = (incoming) => {
      if (!incoming || typeof incoming !== 'object') return;
      state.active = Boolean(incoming.active);
      state.playing = Boolean(incoming.playing);
      if (incoming.videoId) state.videoId = String(incoming.videoId);
      if (incoming.title) state.title = String(incoming.title);
      if (incoming.author) state.author = String(incoming.author);
      if (typeof incoming.currentTime === 'number' && Number.isFinite(incoming.currentTime)) {
        state.currentTime = incoming.currentTime;
      }
      if (typeof incoming.duration === 'number' && Number.isFinite(incoming.duration)) {
        state.duration = incoming.duration;
      }
      if (!state.active) {
        state.showingBack = false;
      }
      refreshControlsUi();
    };

    window.__armacoRoundYt = {
      openOnBackSide,
      close: () => close(false),
      isActive: () => state.active,
      getState: () => ({ ...state }),
      syncBounds,
      togglePlayPause: () => {
        if (!state.active) return;
        try { window.AndroidBridge?.toggleRoundDiscYouTubePlayPause?.(); } catch (_) {}
      },
      setPlaying: (wantPlay) => {
        if (!state.active) return;
        try { window.AndroidBridge?.setRoundDiscYouTubePlaying?.(Boolean(wantPlay)); } catch (_) {}
      },
      seekTo: (sec) => {
        if (!state.active) return;
        try { window.AndroidBridge?.seekRoundDiscYouTube?.(Number(sec) || 0); } catch (_) {}
      }
    };

    const throttledSync = () => requestAnimationFrame(syncBounds);
    window.addEventListener('scroll', throttledSync, { passive: true, capture: true });
    window.addEventListener('resize', throttledSync, { passive: true });
    window.addEventListener('orientationchange', () => setTimeout(syncBounds, 240), { passive: true });
    if (typeof ResizeObserver === 'function') {
      try {
        new ResizeObserver(throttledSync).observe(deck);
      } catch (_) {}
    }
  }

  function initTHubModeSwitcher() {
    // Re-sync circular YouTube mini-browser whenever the player upper bar collapses or expands
    const upperToggleBtn = document.getElementById('btnV01ToggleUpperBar');
    if (upperToggleBtn && upperToggleBtn.dataset.tbSyncWired !== '1') {
      upperToggleBtn.dataset.tbSyncWired = '1';
      upperToggleBtn.addEventListener('click', () => {
        try {
          requestAnimationFrame(() => window.__armacoRoundYt?.syncBounds?.());
          setTimeout(() => window.__armacoRoundYt?.syncBounds?.(), 110);
        } catch (_) {}
      });
    }

    // T-Hub 2-Mode Switcher (Search & Stream vs Format Converter) + Auto-Sync
    const modeSearchBtn = document.getElementById('btnTbYtModeSearch');
    const modeConvertBtn = document.getElementById('btnTbYtModeConvert');
    const searchPane = document.getElementById('tbYtSearchPane');
    const convertPane = document.getElementById('v01NativeConverter');
    const ytInput = document.getElementById('v01YtInput');
    const convUrlInput = document.getElementById('v01YtUrl');
    const ytBitrateSel = document.getElementById('v01YtBitrateSel');
    const ytBackHubBtn = document.getElementById('btnTbYtBackToLanding');
    const ytChooseToolsBtn = document.getElementById('ytChooseTools');
    const v01JobPanel = document.getElementById('v01JobPanel');

    function setYtHubMode(mode, { scrollIntoView = false, focusInput = false } = {}) {
      const isConvert = mode === 'convert';
      if (modeSearchBtn) {
        modeSearchBtn.classList.toggle('is-active', !isConvert);
        modeSearchBtn.setAttribute('aria-selected', isConvert ? 'false' : 'true');
      }
      if (modeConvertBtn) {
        modeConvertBtn.classList.toggle('is-active', isConvert);
        modeConvertBtn.setAttribute('aria-selected', isConvert ? 'true' : 'false');
      }
      if (searchPane) searchPane.classList.toggle('hidden', isConvert);
      if (convertPane) convertPane.classList.toggle('hidden', !isConvert);

      const suggestList = document.getElementById('v01YtSuggestList');
      if (isConvert && suggestList) suggestList.classList.add('hidden');

      // Sync YouTube URL cleanly between Search & Converter
      if (isConvert && ytInput && convUrlInput) {
        const raw = ytInput.value.trim();
        if (/^https?:\/\//i.test(raw) || /youtu\.be|youtube\.com/i.test(raw)) {
          if (convUrlInput.value.trim() !== raw) {
            convUrlInput.value = raw;
            convUrlInput.dispatchEvent(new Event('input', { bubbles: true }));
          }
        }
      }

      if (scrollIntoView) {
        const anchor = document.getElementById('tbYtHubModeTabs') || convertPane || searchPane;
        if (anchor) {
          try { anchor.scrollIntoView({ behavior: 'smooth', block: 'start' }); } catch (_) {}
        }
      }
      if (focusInput) {
        const targetInput = isConvert ? convUrlInput : ytInput;
        if (targetInput) {
          setTimeout(() => {
            try { targetInput.focus({ preventScroll: true }); } catch (_) {}
          }, 80);
        }
      }
    }

    if (modeSearchBtn && modeSearchBtn.dataset.tbWired !== '1') {
      modeSearchBtn.dataset.tbWired = '1';
      modeSearchBtn.addEventListener('click', () => setYtHubMode('search'));
    }
    if (modeConvertBtn && modeConvertBtn.dataset.tbWired !== '1') {
      modeConvertBtn.dataset.tbWired = '1';
      modeConvertBtn.addEventListener('click', () => setYtHubMode('convert'));
    }

    // Keep top bitrate dropdown in sync with converter bitrate pills
    if (ytBitrateSel && ytBitrateSel.dataset.tbWired !== '1') {
      ytBitrateSel.dataset.tbWired = '1';
      ytBitrateSel.addEventListener('change', () => {
        const val = ytBitrateSel.value;
        const pill = document.querySelector(`#v01BitratePills button[data-bitrate="${val}"]`);
        if (pill) pill.click();
      });
    }

    if (ytBackHubBtn && ytBackHubBtn.dataset.tbWired !== '1') {
      ytBackHubBtn.dataset.tbWired = '1';
      ytBackHubBtn.addEventListener('click', () => {
        const landing = document.getElementById('ytDestinations');
        if (landing) {
          try { landing.scrollIntoView({ behavior: 'smooth', block: 'start' }); } catch (_) {}
        }
      });
    }

    if (ytChooseToolsBtn && ytChooseToolsBtn.dataset.tbWired !== '1') {
      ytChooseToolsBtn.dataset.tbWired = '1';
      ytChooseToolsBtn.addEventListener('click', () => {
        setTimeout(() => setYtHubMode('convert', { scrollIntoView: true, focusInput: true }), 40);
      });
    }

    // Auto-switch to Converter mode if a background conversion job panel activates
    if (v01JobPanel && typeof MutationObserver === 'function') {
      try {
        const jobObs = new MutationObserver(() => {
          if (!v01JobPanel.classList.contains('hidden') && convertPane && convertPane.classList.contains('hidden')) {
            setYtHubMode('convert');
          }
        });
        jobObs.observe(v01JobPanel, { attributes: true, attributeFilter: ['class'] });
      } catch (_) {}
    }

    window.__tbSetYtHubMode = setYtHubMode;
  }

  // 11. Frost Aurora 2027 — 3-Layer Parallax Snow & Beat-Reactive Champagne-Gold New Year Sparks (#tbWinterSnowCanvas)
  //     Auto-pauses off-theme, under Low-RAM Audio Survival Mode, when document.hidden, or while modals/overlays are open.
  function initWinterSnowAtmosphere() {
    if (document.getElementById('tbWinterSnowCanvas')) return;
    const canvas = document.createElement('canvas');
    canvas.id = 'tbWinterSnowCanvas';
    canvas.setAttribute('aria-hidden', 'true');
    document.body.prepend(canvas);

    const ctx = canvas.getContext('2d', { alpha: true });
    if (!ctx) return;

    let W = 360;
    let H = 640;
    let rafId = null;
    let lastFrameMs = 0;
    let clockSec = 0;
    let beatEnergy = 0;
    let fftBins = new Uint8Array(64);
    const reducedMotionMq = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;

    const OVERLAY_IDS = [
      'settingsModal', 'googleAuthModal', 'exportModal', 'v01QueueModal',
      'v01QuickActionSheet', 'slSystemModal', 'tbProfileHubModal', 'tbNotifModal',
      'v01LibraryPlaylistModal', 'whatsNewModal', 'tourModal', 'shortcutsModal',
      'variantPanel', 'v01ObsidianFuryModal', 'progress'
    ];

    const farFlakes = [];
    const midCrystals = [];
    const nearFlakes = [];
    const sparks = [];

    function hasOpenOverlay() {
      for (let i = 0; i < OVERLAY_IDS.length; i++) {
        const el = document.getElementById(OVERLAY_IDS[i]);
        if (!el) continue;
        if (OVERLAY_IDS[i] === 'v01ObsidianFuryModal') {
          if (el.classList.contains('open')) return true;
        } else if (!el.classList.contains('hidden')) {
          return true;
        }
      }
      return false;
    }

    function isWinterAllowed() {
      const root = document.documentElement;
      return root.classList.contains('armaco-winter-theme') &&
        !root.classList.contains('low-ram-guard') &&
        !document.hidden &&
        !hasOpenOverlay();
    }

    function resize() {
      W = Math.max(240, Math.min(720, Math.round(window.innerWidth || 360)));
      H = Math.max(420, Math.min(1280, Math.round(window.innerHeight || 640)));
      canvas.width = W;
      canvas.height = H;
    }

    function seedParticles() {
      farFlakes.length = 0;
      midCrystals.length = 0;
      nearFlakes.length = 0;
      sparks.length = 0;
      // Layer 1: Dense Sonmarg fine drifting snow dots (72 crisp micro-flakes)
      for (let i = 0; i < 72; i++) {
        farFlakes.push({
          x: Math.random() * W, y: Math.random() * H,
          r: 1.0 + Math.random() * 1.4, vy: 22 + Math.random() * 24,
          vx: -8 + Math.random() * 14, phase: Math.random() * Math.PI * 2,
          alpha: 0.42 + Math.random() * 0.40
        });
      }
      // Layer 2: Multi-small dendritic 6-branch ❄️ crystal snowflakes (26 visible crystals)
      for (let i = 0; i < 26; i++) {
        midCrystals.push({
          x: Math.random() * W, y: Math.random() * H,
          r: 3.6 + Math.random() * 3.6, vy: 28 + Math.random() * 22,
          amp: 14 + Math.random() * 18, freq: 0.55 + Math.random() * 0.5,
          phase: Math.random() * Math.PI * 2, rot: Math.random() * Math.PI,
          vRot: (Math.random() - 0.5) * 0.85,
          mint: i % 5 === 0, alpha: 0.58 + Math.random() * 0.36
        });
      }
      // Layer 3: Soft foreground bokeh flakes (14 depth flakes)
      for (let i = 0; i < 14; i++) {
        nearFlakes.push({
          x: Math.random() * W, y: Math.random() * H,
          r: 3.2 + Math.random() * 2.3, vy: 48 + Math.random() * 30,
          amp: 20 + Math.random() * 22, freq: 0.72 + Math.random() * 0.48,
          phase: Math.random() * Math.PI * 2, alpha: 0.28 + Math.random() * 0.28
        });
      }
      // Layer 4: Champagne-gold New Year 2027 sparks (18 starlight sparks)
      for (let i = 0; i < 18; i++) {
        sparks.push({
          x: Math.random() * W, y: H * (0.06 + Math.random() * 0.88),
          r: 1.7 + Math.random() * 2.2, vy: 6 + Math.random() * 10,
          phase: Math.random() * Math.PI * 2, twinkleSpeed: 1.4 + Math.random() * 1.6,
          baseAlpha: 0.34 + Math.random() * 0.42
        });
      }
    }

    function sampleBeat(dtSec) {
      let target = 0;
      try {
        const S = window.S;
        const playing = !!(
          (S && (S.playing || S.isPlaying)) ||
          window.__armacoGeminiSynthPlaying ||
          document.querySelector('#v01Deck.is-playing-deck')
        );
        if (playing) {
          const analyser = S && (S.analyserOut || S.analyser);
          let gotFft = false;
          if (analyser && typeof analyser.getByteFrequencyData === 'function') {
            const bins = analyser.frequencyBinCount || 64;
            if (fftBins.length !== bins) fftBins = new Uint8Array(bins);
            analyser.getByteFrequencyData(fftBins);
            const end = Math.min(bins, 14);
            let sum = 0;
            for (let i = 1; i < end; i++) sum += fftBins[i];
            const val = end > 1 ? sum / ((end - 1) * 255) : 0;
            if (val > 0.025) { target = val; gotFft = true; }
          }
          if (!gotFft) {
            const nb = Number(S && S.curBass);
            if (Number.isFinite(nb) && nb > 0.02) {
              target = Math.min(1, nb);
            } else {
              target = 0.22 + 0.45 * Math.exp(-(((clockSec * 1.98) % 1.0) * 6.0));
            }
          }
        }
      } catch (_) {}
      const lerp = target > beatEnergy ? Math.min(1, dtSec * 10) : Math.min(1, dtSec * 4.5);
      beatEnergy += (target - beatEnergy) * lerp;
    }

    function drawCrystal(x, y, r, rot, color, alpha) {
      ctx.save();
      ctx.translate(x, y);
      ctx.rotate(rot);
      ctx.strokeStyle = color;
      ctx.globalAlpha = alpha;
      ctx.lineWidth = r > 5 ? 1.15 : 0.95;
      ctx.lineCap = 'round';
      const barbAt = r * 0.60;
      const barbLen = r * 0.28;
      for (let arm = 0; arm < 6; arm++) {
        ctx.beginPath();
        ctx.moveTo(0, 0);
        ctx.lineTo(0, -r);
        ctx.moveTo(-barbLen, -barbAt - barbLen * 0.45);
        ctx.lineTo(0, -barbAt);
        ctx.lineTo(barbLen, -barbAt - barbLen * 0.45);
        ctx.stroke();
        ctx.rotate(Math.PI / 3);
      }
      ctx.fillStyle = '#FFFFFF';
      ctx.beginPath();
      ctx.arc(0, 0, Math.max(0.85, r * 0.16), 0, Math.PI * 2);
      ctx.fill();
      ctx.restore();
    }

    function drawSpark(x, y, r, alpha) {
      ctx.save();
      ctx.translate(x, y);
      ctx.globalAlpha = alpha;
      ctx.fillStyle = '#FDE68A';
      ctx.beginPath();
      ctx.moveTo(0, -r * 1.75);
      ctx.lineTo(r * 0.48, -r * 0.48);
      ctx.lineTo(r * 1.75, 0);
      ctx.lineTo(r * 0.48, r * 0.48);
      ctx.lineTo(0, r * 1.75);
      ctx.lineTo(-r * 0.48, r * 0.48);
      ctx.lineTo(-r * 1.75, 0);
      ctx.lineTo(-r * 0.48, -r * 0.48);
      ctx.closePath();
      ctx.fill();
      ctx.restore();
    }

    function renderFrame(dtSec, animate) {
      ctx.clearRect(0, 0, W, H);
      if (animate) {
        clockSec += dtSec;
        sampleBeat(dtSec);
      }

      // Layer 1: Dense Sonmarg fine snow dots
      ctx.fillStyle = '#F0F9FF';
      for (let i = 0; i < farFlakes.length; i++) {
        const f = farFlakes[i];
        if (animate) {
          f.y += f.vy * dtSec;
          f.x += (f.vx + Math.sin(clockSec * 0.55 + f.phase) * 9) * dtSec;
          if (f.y > H + 10) { f.y = -10; f.x = Math.random() * W; }
          if (f.x < -12) f.x = W + 12;
          else if (f.x > W + 12) f.x = -12;
        }
        ctx.globalAlpha = f.alpha;
        ctx.beginPath();
        ctx.arc(f.x, f.y, f.r, 0, Math.PI * 2);
        ctx.fill();
      }

      // Layer 2: Multi-small dendritic 6-branch crystal snowflakes with sine-wave wind
      for (let i = 0; i < midCrystals.length; i++) {
        const c = midCrystals[i];
        if (animate) {
          c.y += c.vy * dtSec;
          c.rot += c.vRot * dtSec;
          if (c.y > H + 18) { c.y = -18; c.x = Math.random() * W; }
        }
        const swayX = c.x + Math.sin(clockSec * c.freq + c.phase) * c.amp;
        drawCrystal(swayX, c.y, c.r, c.rot, c.mint ? '#CCFBF1' : '#FFFFFF', c.alpha);
      }

      // Champagne-gold New Year 2027 starlight sparks (lift gently on live beats)
      const beatLift = animate ? beatEnergy : 0;
      for (let i = 0; i < sparks.length; i++) {
        const s = sparks[i];
        if (animate) {
          s.y -= (s.vy * 0.45 + beatLift * 28) * dtSec;
          if (s.y < -14) { s.y = H + 14; s.x = Math.random() * W; }
        }
        const twinkle = 0.55 + 0.45 * Math.sin(clockSec * s.twinkleSpeed + s.phase);
        const alpha = Math.min(0.95, s.baseAlpha * twinkle + beatLift * 0.28);
        const size = s.r * (0.9 + beatLift * 0.42);
        drawSpark(s.x, s.y, size, alpha);
      }

      // Layer 3: Soft foreground depth bokeh flakes
      ctx.fillStyle = '#FFFFFF';
      for (let i = 0; i < nearFlakes.length; i++) {
        const n = nearFlakes[i];
        if (animate) {
          n.y += n.vy * dtSec;
          if (n.y > H + 16) { n.y = -16; n.x = Math.random() * W; }
        }
        const nx = n.x + Math.sin(clockSec * n.freq + n.phase) * n.amp;
        ctx.globalAlpha = n.alpha;
        ctx.beginPath();
        ctx.arc(nx, n.y, n.r, 0, Math.PI * 2);
        ctx.fill();
      }
      ctx.globalAlpha = 1;
    }

    function tick(now) {
      if (!isWinterAllowed() || (reducedMotionMq && reducedMotionMq.matches)) {
        rafId = null;
        return;
      }
      rafId = requestAnimationFrame(tick);
      if (lastFrameMs && now - lastFrameMs < 38) return;
      const dtSec = lastFrameMs ? Math.min(0.08, (now - lastFrameMs) / 1000) : 0.033;
      lastFrameMs = now;
      renderFrame(dtSec, true);
    }

    function syncLoop() {
      if (!isWinterAllowed()) {
        if (rafId) {
          cancelAnimationFrame(rafId);
          rafId = null;
        }
        ctx.clearRect(0, 0, W, H);
        return;
      }
      resize();
      if (!farFlakes.length) seedParticles();
      if (reducedMotionMq && reducedMotionMq.matches) {
        if (rafId) {
          cancelAnimationFrame(rafId);
          rafId = null;
        }
        renderFrame(0, false);
        return;
      }
      if (!rafId) {
        lastFrameMs = 0;
        rafId = requestAnimationFrame(tick);
      }
    }

    resize();
    seedParticles();
    window.addEventListener('resize', resize, { passive: true });
    document.addEventListener('visibilitychange', syncLoop);
    if (reducedMotionMq && typeof reducedMotionMq.addEventListener === 'function') {
      reducedMotionMq.addEventListener('change', syncLoop);
    }
    try {
      const mo = new MutationObserver(syncLoop);
      mo.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
      OVERLAY_IDS.forEach((id) => {
        const el = document.getElementById(id);
        if (el) mo.observe(el, { attributes: true, attributeFilter: ['class'] });
      });
    } catch (_) {}
    window.__tbSyncWinterSnow = syncLoop;
    syncLoop();
  }

  // 12. New Year Party 2027 — Universal Banner Toggle, 16s 4-Beat Canvas Stage & Jan 4, 2027 Self-Destruct
  function initNewYear2027CardToggle() {
    const NY2027_EXPIRY_MS = new Date(2027, 0, 4, 0, 0, 0).getTime();
    const KEY = 'tb_ny2027_banner_hidden';
    const card = document.getElementById('tbNewYear2027Banner');
    const closeBtn = document.getElementById('btnCloseNewYear2027Banner');
    const replayBtn = document.getElementById('btnReplayNewYearCurtain');
    const pillBtn = document.getElementById('btnToggleNewYear2027Banner');
    const canvas = document.getElementById('ny2027StageCanvas');

    let destroyed = false;
    let rafId = 0;
    let expiryIntervalId = 0;
    let expiryTimeoutId = 0;
    let mo = null;
    let lastDrawTs = 0;
    let stageStartTs = 0;
    let cssW = 360;
    let cssH = 200;

    const clearNy2027StorageKeys = () => {
      try {
        localStorage.removeItem(KEY);
        const toRemove = [];
        for (let i = 0; i < localStorage.length; i++) {
          const k = localStorage.key(i);
          if (k && /ny2027/i.test(k)) toRemove.push(k);
        }
        for (let i = 0; i < toRemove.length; i++) localStorage.removeItem(toRemove[i]);
      } catch (_) {}
    };

    const stopLoop = () => {
      if (rafId) {
        cancelAnimationFrame(rafId);
        rafId = 0;
      }
    };

    const OVERLAY_IDS = [
      'settingsModal', 'googleAuthModal', 'exportModal', 'v01QueueModal',
      'v01QuickActionSheet', 'slSystemModal', 'tbProfileHubModal', 'tbNotifModal',
      'v01LibraryPlaylistModal', 'whatsNewModal', 'tourModal', 'shortcutsModal',
      'variantPanel', 'v01ObsidianFuryModal', 'progress'
    ];
    const reducedMotionMq = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;

    const hasOpenModal = () => {
      for (let i = 0; i < OVERLAY_IDS.length; i++) {
        const el = document.getElementById(OVERLAY_IDS[i]);
        if (!el) continue;
        if (OVERLAY_IDS[i] === 'v01ObsidianFuryModal') {
          if (el.classList.contains('open')) return true;
        } else if (!el.classList.contains('hidden')) {
          return true;
        }
      }
      return false;
    };

    const replayCurtains = () => {
      if (destroyed || !card) return;
      card.classList.add('is-curtain-reset');
      void card.offsetWidth;
      card.classList.remove('is-curtain-reset');
      stageStartTs = 0;
    };

    const onCloseClick = () => {
      setHidden(true, true);
      if (typeof window.toast === 'function') {
        window.toast('Tap ✦ 2027 anytime to show the New Year card.');
      }
    };

    const onPillClick = () => {
      if (destroyed || !card) return;
      setHidden(!card.classList.contains('is-dismissed'), true);
    };

    const onResize = () => {
      if (destroyed || !canvas) return;
      resizeCanvas();
    };

    const onVisibilityChange = () => {
      if (Date.now() >= NY2027_EXPIRY_MS) {
        selfDestruct();
        return;
      }
      syncStageLoop();
    };

    const selfDestruct = () => {
      if (destroyed) return;
      destroyed = true;
      stopLoop();
      if (expiryIntervalId) { clearInterval(expiryIntervalId); expiryIntervalId = 0; }
      if (expiryTimeoutId) { clearTimeout(expiryTimeoutId); expiryTimeoutId = 0; }
      if (mo) { try { mo.disconnect(); } catch (_) {} mo = null; }
      document.removeEventListener('visibilitychange', onVisibilityChange);
      window.removeEventListener('resize', onResize);
      if (closeBtn) closeBtn.removeEventListener('click', onCloseClick);
      if (replayBtn) replayBtn.removeEventListener('click', replayCurtains);
      if (pillBtn) pillBtn.removeEventListener('click', onPillClick);
      if (canvas) {
        try { canvas.width = 0; canvas.height = 0; } catch (_) {}
      }
      if (card && card.parentNode) card.parentNode.removeChild(card);
      if (pillBtn && pillBtn.parentNode) pillBtn.parentNode.removeChild(pillBtn);
      clearNy2027StorageKeys();
    };

    if (Date.now() >= NY2027_EXPIRY_MS) {
      selfDestruct();
      return;
    }

    if (!card) return;

    const ctx = canvas && canvas.getContext ? canvas.getContext('2d', { alpha: false }) : null;

    const stardust = Array.from({ length: 46 }, (_, i) => ({
      x: ((i * 73.13) % 100) / 100,
      y: ((i * 41.77) % 100) / 100,
      r: 0.9 + (i % 4) * 0.55,
      phase: i * 1.37,
      speed: 0.9 + (i % 5) * 0.25,
      gold: i % 3 !== 0
    }));
    const confetti = Array.from({ length: 34 }, (_, i) => ({
      x: ((i * 29.41) % 100) / 100,
      y: ((i * 19.83) % 100) / 100,
      w: 3.5 + (i % 4) * 1.5,
      h: 1.8 + (i % 3) * 0.9,
      vy: 0.08 + (i % 5) * 0.022,
      sway: 0.015 + (i % 4) * 0.006,
      rot: i * 0.9,
      color: i % 3 === 0 ? '#fde68a' : (i % 3 === 1 ? '#f472b6' : '#fffbeb')
    }));
    const sparks = Array.from({ length: 24 }, (_, i) => ({
      angle: (i / 24) * Math.PI * 2,
      speed: 0.65 + (i % 4) * 0.18,
      size: 1.4 + (i % 3) * 0.7,
      gold: i % 2 === 0
    }));
    const ribbons = Array.from({ length: 6 }, (_, i) => ({
      xBase: 0.08 + i * 0.165,
      phase: i * 1.15,
      amp: 8 + (i % 3) * 4,
      gold: i % 2 === 0
    }));

    function resizeCanvas() {
      if (!canvas) return;
      const rect = canvas.getBoundingClientRect();
      const w = Math.max(240, Math.min(720, Math.round(rect.width || 360)));
      const h = Math.max(135, Math.min(405, Math.round(rect.height || Math.round(w * 9 / 16))));
      const dpr = Math.min(1.5, window.devicePixelRatio || 1);
      cssW = w;
      cssH = h;
      const bw = Math.round(w * dpr);
      const bh = Math.round(h * dpr);
      if (canvas.width !== bw || canvas.height !== bh) {
        canvas.width = bw;
        canvas.height = bh;
      }
      if (ctx) ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }

    const easeOutCubic = (x) => 1 - Math.pow(1 - x, 3);
    const clamp01 = (x) => (x < 0 ? 0 : (x > 1 ? 1 : x));

    function drawBackdrop(w, h, t) {
      const bg = ctx.createRadialGradient(w * 0.5, h * 0.42, h * 0.06, w * 0.5, h * 0.5, Math.max(w, h) * 0.78);
      bg.addColorStop(0, '#5a0939');
      bg.addColorStop(0.52, '#340522');
      bg.addColorStop(1, '#1f0418');
      ctx.fillStyle = bg;
      ctx.fillRect(0, 0, w, h);

      // Soft warm stardust present across all 4 beats
      for (let i = 0; i < stardust.length; i++) {
        const d = stardust[i];
        const tw = 0.25 + 0.75 * (0.5 + 0.5 * Math.sin(t * d.speed * 2.2 + d.phase));
        ctx.fillStyle = d.gold
          ? `rgba(253,230,138,${(tw * 0.65).toFixed(3)})`
          : `rgba(244,114,182,${(tw * 0.58).toFixed(3)})`;
        ctx.beginPath();
        ctx.arc(d.x * w, d.y * h, d.r, 0, Math.PI * 2);
        ctx.fill();
      }
    }

    function drawDiscoBeat(w, h, u, alpha) {
      // u in [0..4]
      ctx.save();
      ctx.globalAlpha = alpha;
      const cx = w * 0.5;
      const cy = h * 0.48;
      const radius = Math.min(w, h) * 0.25;

      // Rotating pink & gold spotlight beams
      for (let i = 0; i < 6; i++) {
        const baseA = (i / 6) * Math.PI * 2 + u * 0.85;
        const spread = 0.14;
        const len = Math.max(w, h) * 0.9;
        const isGold = i % 2 === 0;
        const beam = ctx.createRadialGradient(cx, cy, radius * 0.4, cx, cy, len);
        beam.addColorStop(0, isGold ? 'rgba(253,230,138,0.28)' : 'rgba(244,114,182,0.28)');
        beam.addColorStop(1, 'rgba(244,114,182,0)');
        ctx.fillStyle = beam;
        ctx.beginPath();
        ctx.moveTo(cx, cy);
        ctx.lineTo(cx + Math.cos(baseA - spread) * len, cy + Math.sin(baseA - spread) * len);
        ctx.lineTo(cx + Math.cos(baseA + spread) * len, cy + Math.sin(baseA + spread) * len);
        ctx.closePath();
        ctx.fill();
      }

      // Soft magenta halo behind disco ball
      const halo = ctx.createRadialGradient(cx, cy, radius * 0.5, cx, cy, radius * 2.1);
      halo.addColorStop(0, 'rgba(244,114,182,0.42)');
      halo.addColorStop(0.55, 'rgba(253,230,138,0.16)');
      halo.addColorStop(1, 'rgba(31,4,24,0)');
      ctx.fillStyle = halo;
      ctx.beginPath();
      ctx.arc(cx, cy, radius * 2.1, 0, Math.PI * 2);
      ctx.fill();

      // Hanging cord
      ctx.strokeStyle = 'rgba(253,230,138,0.75)';
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(cx, 0);
      ctx.lineTo(cx, cy - radius);
      ctx.stroke();

      // Sphere base
      const baseGrad = ctx.createRadialGradient(cx - radius * 0.3, cy - radius * 0.3, radius * 0.12, cx, cy, radius);
      baseGrad.addColorStop(0, '#fffbeb');
      baseGrad.addColorStop(0.45, '#e879a8');
      baseGrad.addColorStop(1, '#3b0624');
      ctx.fillStyle = baseGrad;
      ctx.beginPath();
      ctx.arc(cx, cy, radius, 0, Math.PI * 2);
      ctx.fill();

      // Spinning faceted mirror tiles
      ctx.save();
      ctx.beginPath();
      ctx.arc(cx, cy, radius - 1, 0, Math.PI * 2);
      ctx.clip();
      const rows = 9;
      const cols = 14;
      const spin = u * 1.45;
      for (let r = 0; r < rows; r++) {
        const phi = ((r + 0.5) / rows - 0.5) * Math.PI;
        const y = cy + Math.sin(phi) * radius;
        const ringR = Math.cos(phi) * radius;
        const tileH = (radius * 1.95) / rows;
        for (let c = 0; c < cols; c++) {
          const theta = (c / cols) * Math.PI * 2 + spin;
          const z = Math.cos(theta);
          if (z < -0.1) continue;
          const x = cx + Math.sin(theta) * ringR;
          const tileW = Math.max(2, (ringR * Math.PI * 2 / cols) * Math.max(0.25, z) * 0.88);
          const sheen = clamp01(0.5 + 0.5 * Math.sin(theta * 2 + r * 0.9 + u * 3.1));
          const isHot = sheen > 0.78 && z > 0.35;
          ctx.fillStyle = isHot
            ? `rgba(255,251,235,${(0.7 + z * 0.28).toFixed(2)})`
            : (r + c) % 2 === 0
              ? `rgba(249,168,212,${(0.22 + sheen * 0.52).toFixed(2)})`
              : `rgba(253,230,138,${(0.18 + sheen * 0.48).toFixed(2)})`;
          ctx.fillRect(x - tileW * 0.5, y - tileH * 0.46, tileW, tileH * 0.9);
        }
      }
      ctx.restore();

      // Glint crosshairs
      const gX = cx - radius * 0.34;
      const gY = cy - radius * 0.28;
      const gl = 6 + 4 * Math.sin(u * 5.2);
      ctx.strokeStyle = 'rgba(255,251,235,0.92)';
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      ctx.moveTo(gX - gl, gY); ctx.lineTo(gX + gl, gY);
      ctx.moveTo(gX, gY - gl); ctx.lineTo(gX, gY + gl);
      ctx.stroke();

      ctx.restore();
    }

    function drawClockBeat(w, h, u, alpha) {
      ctx.save();
      ctx.globalAlpha = alpha;
      const rise = easeOutCubic(clamp01(u / 1.1));
      const cx = w * 0.5;
      const cy = h * 0.5 + (1 - rise) * h * 0.45;
      const r = Math.min(w, h) * 0.33;
      const strikeP = clamp01((u - 1.9) / 1.8);

      // Radiating champagne rays at midnight
      const rayAlpha = u >= 1.8 ? (0.18 + 0.26 * Math.sin(clamp01((u - 1.8) / 1.4) * Math.PI)) : 0.1;
      for (let i = 0; i < 16; i++) {
        const a = (i / 16) * Math.PI * 2 + u * 0.28;
        const inner = r * 0.92;
        const outer = r * (1.85 + 0.45 * (i % 2) + strikeP * 0.4);
        ctx.strokeStyle = i % 2 === 0
          ? `rgba(253,230,138,${rayAlpha.toFixed(3)})`
          : `rgba(244,114,182,${(rayAlpha * 0.72).toFixed(3)})`;
        ctx.lineWidth = i % 2 === 0 ? 3 : 1.5;
        ctx.beginPath();
        ctx.moveTo(cx + Math.cos(a) * inner, cy + Math.sin(a) * inner);
        ctx.lineTo(cx + Math.cos(a) * outer, cy + Math.sin(a) * outer);
        ctx.stroke();
      }

      // Clock face
      const face = ctx.createRadialGradient(cx, cy, r * 0.1, cx, cy, r);
      face.addColorStop(0, '#3a0624');
      face.addColorStop(0.75, '#1d0315');
      face.addColorStop(1, '#12010d');
      ctx.fillStyle = face;
      ctx.beginPath();
      ctx.arc(cx, cy, r, 0, Math.PI * 2);
      ctx.fill();

      // Double Art-Deco gold bezel
      ctx.strokeStyle = '#fde68a';
      ctx.lineWidth = 3.2;
      ctx.beginPath();
      ctx.arc(cx, cy, r, 0, Math.PI * 2);
      ctx.stroke();

      ctx.strokeStyle = 'rgba(245,158,11,0.75)';
      ctx.lineWidth = 1.4;
      ctx.beginPath();
      ctx.arc(cx, cy, r * 0.87, 0, Math.PI * 2);
      ctx.stroke();

      // Tick markers
      for (let i = 0; i < 12; i++) {
        const a = (i / 12) * Math.PI * 2 - Math.PI / 2;
        const major = i % 3 === 0;
        ctx.strokeStyle = major ? '#fffbeb' : 'rgba(253,230,138,0.75)';
        ctx.lineWidth = major ? 2.6 : 1.4;
        ctx.beginPath();
        ctx.moveTo(cx + Math.cos(a) * r * (major ? 0.68 : 0.75), cy + Math.sin(a) * r * (major ? 0.68 : 0.75));
        ctx.lineTo(cx + Math.cos(a) * r * 0.85, cy + Math.sin(a) * r * 0.85);
        ctx.stroke();
      }

      // Hands ticking cleanly to 12:00 around u=2.1s
      const tickP = clamp01(u / 2.1);
      const minAngle = -Math.PI / 2 - (1 - tickP) * (Math.PI / 3.4);
      const hrAngle = -Math.PI / 2 - (1 - tickP) * (Math.PI / 24);
      ctx.lineCap = 'round';

      ctx.strokeStyle = '#fde68a';
      ctx.lineWidth = 3.4;
      ctx.beginPath();
      ctx.moveTo(cx, cy);
      ctx.lineTo(cx + Math.cos(hrAngle) * r * 0.48, cy + Math.sin(hrAngle) * r * 0.48);
      ctx.stroke();

      ctx.strokeStyle = '#fffbeb';
      ctx.lineWidth = 2.4;
      ctx.beginPath();
      ctx.moveTo(cx, cy);
      ctx.lineTo(cx + Math.cos(minAngle) * r * 0.72, cy + Math.sin(minAngle) * r * 0.72);
      ctx.stroke();

      ctx.fillStyle = '#fde68a';
      ctx.beginPath();
      ctx.arc(cx, cy, 4.2, 0, Math.PI * 2);
      ctx.fill();

      // 12:00 sparkle burst
      if (u > 1.95) {
        const bp = clamp01((u - 1.95) / 1.55);
        const ba = 1 - bp;
        for (let i = 0; i < sparks.length; i++) {
          const sp = sparks[i];
          const dist = r * (0.95 + bp * 1.15 * sp.speed);
          ctx.fillStyle = sp.gold
            ? `rgba(253,230,138,${(ba * 0.95).toFixed(3)})`
            : `rgba(244,114,182,${(ba * 0.9).toFixed(3)})`;
          ctx.beginPath();
          ctx.arc(cx + Math.cos(sp.angle) * dist, cy + Math.sin(sp.angle) * dist, sp.size * (1 - bp * 0.45), 0, Math.PI * 2);
          ctx.fill();
        }
      }

      ctx.restore();
    }

    function drawTitleBeat(w, h, u, alpha) {
      ctx.save();
      ctx.globalAlpha = alpha;
      const pop = easeOutCubic(clamp01(u / 0.85));
      const cx = w * 0.5;
      const cy = h * 0.5;

      // Drifting golden ribbons
      for (let i = 0; i < ribbons.length; i++) {
        const rb = ribbons[i];
        const rx = rb.xBase * w;
        const yOff = ((u * 26 + i * 32) % (h + 40)) - 20;
        ctx.strokeStyle = rb.gold ? 'rgba(253,230,138,0.42)' : 'rgba(244,114,182,0.34)';
        ctx.lineWidth = 2.4;
        ctx.beginPath();
        for (let s = 0; s <= 12; s++) {
          const sy = yOff - s * 4.5;
          const sx = rx + Math.sin(u * 3 + rb.phase + s * 0.45) * rb.amp;
          if (s === 0) ctx.moveTo(sx, sy);
          else ctx.lineTo(sx, sy);
        }
        ctx.stroke();
      }

      // Falling confetti
      for (let i = 0; i < confetti.length; i++) {
        const cf = confetti[i];
        const cyPos = ((cf.y + u * cf.vy) % 1.12) * h - 10;
        const cxPos = (cf.x + Math.sin(u * 2.3 + cf.rot) * cf.sway) * w;
        ctx.save();
        ctx.translate(cxPos, cyPos);
        ctx.rotate(cf.rot + u * 2.5);
        ctx.fillStyle = cf.color;
        ctx.fillRect(-cf.w * 0.5, -cf.h * 0.5, cf.w, cf.h);
        ctx.restore();
      }

      // Bold 3D metallic gold & ivory shimmer reveal
      ctx.save();
      ctx.translate(cx, cy);
      const scale = 0.88 + 0.12 * pop;
      ctx.scale(scale, scale);

      const shimmerPos = -w * 0.45 + ((u / 3.2) % 1) * w * 0.9;
      const goldGrad = ctx.createLinearGradient(shimmerPos - 60, -40, shimmerPos + 60, 40);
      goldGrad.addColorStop(0, '#d97706');
      goldGrad.addColorStop(0.45, '#fde68a');
      goldGrad.addColorStop(0.55, '#fffbeb');
      goldGrad.addColorStop(1, '#b45309');

      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';

      const subSize = Math.max(12, Math.round(Math.min(w * 0.056, h * 0.125)));
      ctx.font = `900 ${subSize}px Georgia, "Times New Roman", serif`;
      ctx.fillStyle = 'rgba(20, 2, 12, 0.85)';
      ctx.fillText('NEW YEAR PARTY', 0, -h * 0.13 + 3);
      ctx.fillStyle = '#fffbeb';
      ctx.fillText('NEW YEAR PARTY', 0, -h * 0.13);

      const yearSize = Math.max(36, Math.round(Math.min(w * 0.18, h * 0.42)));
      ctx.font = `900 ${yearSize}px Georgia, "Times New Roman", serif`;
      for (let d = 5; d >= 1; d--) {
        ctx.fillStyle = d === 1 ? '#78350f' : 'rgba(28, 3, 16, 0.72)';
        ctx.fillText('2027', d * 0.9, h * 0.12 + d * 1.1);
      }
      ctx.fillStyle = goldGrad;
      ctx.fillText('2027', 0, h * 0.12);
      ctx.lineWidth = 1.2;
      ctx.strokeStyle = 'rgba(255,251,235,0.68)';
      ctx.strokeText('2027', 0, h * 0.12);

      ctx.restore();
      ctx.restore();
    }

    function drawVinylBeat(w, h, u, alpha) {
      ctx.save();
      ctx.globalAlpha = alpha;
      const enter = easeOutCubic(clamp01(u / 0.9));
      const cx = w * 0.46 - (1 - enter) * w * 0.25;
      const cy = h * 0.52;
      const r = Math.min(w, h) * 0.34;
      const spin = u * 3.1;

      // Ambient warm halo
      const halo = ctx.createRadialGradient(cx, cy, r * 0.5, cx, cy, r * 1.55);
      halo.addColorStop(0, 'rgba(253,230,138,0.28)');
      halo.addColorStop(0.6, 'rgba(244,114,182,0.16)');
      halo.addColorStop(1, 'rgba(31,4,24,0)');
      ctx.fillStyle = halo;
      ctx.beginPath();
      ctx.arc(cx, cy, r * 1.55, 0, Math.PI * 2);
      ctx.fill();

      // Vinyl body
      ctx.save();
      ctx.translate(cx, cy);
      ctx.rotate(spin);

      const disc = ctx.createRadialGradient(0, 0, r * 0.25, 0, 0, r);
      disc.addColorStop(0, '#2a061c');
      disc.addColorStop(0.6, '#14030e');
      disc.addColorStop(1, '#0b0108');
      ctx.fillStyle = disc;
      ctx.beginPath();
      ctx.arc(0, 0, r, 0, Math.PI * 2);
      ctx.fill();

      // Gold micro-grooves
      for (let g = 0.42; g <= 0.95; g += 0.06) {
        ctx.strokeStyle = g > 0.88 ? 'rgba(253,230,138,0.52)' : 'rgba(253,230,138,0.24)';
        ctx.lineWidth = g > 0.88 ? 1.4 : 0.9;
        ctx.beginPath();
        ctx.arc(0, 0, r * g, 0, Math.PI * 2);
        ctx.stroke();
      }

      // Rotating light sheen wedges
      ctx.fillStyle = 'rgba(255,251,235,0.11)';
      ctx.beginPath();
      ctx.moveTo(0, 0);
      ctx.arc(0, 0, r * 0.96, -0.32, 0.32);
      ctx.closePath();
      ctx.fill();
      ctx.beginPath();
      ctx.moveTo(0, 0);
      ctx.arc(0, 0, r * 0.96, Math.PI - 0.32, Math.PI + 0.32);
      ctx.closePath();
      ctx.fill();

      // Center rose-gold/burgundy label
      const lbl = ctx.createRadialGradient(0, 0, 2, 0, 0, r * 0.32);
      lbl.addColorStop(0, '#f472b6');
      lbl.addColorStop(0.65, '#831843');
      lbl.addColorStop(1, '#fde68a');
      ctx.fillStyle = lbl;
      ctx.beginPath();
      ctx.arc(0, 0, r * 0.32, 0, Math.PI * 2);
      ctx.fill();

      ctx.fillStyle = '#1f0418';
      ctx.beginPath();
      ctx.arc(0, 0, r * 0.06, 0, Math.PI * 2);
      ctx.fill();

      ctx.restore();

      // Golden tonearm swinging into the groove
      const px = cx + r * 1.18;
      const py = cy - r * 0.62;
      const swingIn = easeOutCubic(clamp01((u - 0.2) / 1.0));
      const liftOut = clamp01((u - 3.35) / 0.55);
      const armAngle = 2.02 + (swingIn - liftOut) * 0.42;
      const armLen = r * 1.12;
      const tipX = px + Math.cos(armAngle) * armLen;
      const tipY = py + Math.sin(armAngle) * armLen;

      // Pivot base
      ctx.fillStyle = '#fde68a';
      ctx.beginPath();
      ctx.arc(px, py, 9, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = '#4a0730';
      ctx.beginPath();
      ctx.arc(px, py, 4, 0, Math.PI * 2);
      ctx.fill();

      // Arm tube
      ctx.strokeStyle = '#fde68a';
      ctx.lineWidth = 4;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(px, py);
      ctx.lineTo(tipX, tipY);
      ctx.stroke();

      // Headshell
      ctx.fillStyle = '#fffbeb';
      ctx.beginPath();
      ctx.arc(tipX, tipY, 3.8, 0, Math.PI * 2);
      ctx.fill();

      // Golden sparkle trail trailing directly off the needle tip along the groove arc
      if (swingIn > 0.7 && liftOut < 0.2) {
        const tipAngle = Math.atan2(tipY - cy, tipX - cx);
        const grooveR = Math.hypot(tipX - cx, tipY - cy);
        for (let k = 0; k < 7; k++) {
          const sa = tipAngle - k * 0.13 + Math.sin(u * 4.2 + k) * 0.025;
          const sr = grooveR + (k % 2) * 2.2;
          const sx = cx + Math.cos(sa) * sr;
          const sy = cy + Math.sin(sa) * sr;
          ctx.fillStyle = `rgba(253,230,138,${((1 - k / 7) * 0.85).toFixed(2)})`;
          ctx.beginPath();
          ctx.arc(sx, sy, 2.5 - k * 0.24, 0, Math.PI * 2);
          ctx.fill();
        }
      }

      ctx.restore();
    }

    function renderFrame(now) {
      rafId = 0;
      if (destroyed) return;
      if (Date.now() >= NY2027_EXPIRY_MS) {
        selfDestruct();
        return;
      }
      if (!canAnimate()) return;

      rafId = requestAnimationFrame(renderFrame);
      if (now - lastDrawTs < 27) return; // ~36 fps cap for smooth audio & low GPU load
      lastDrawTs = now;
      if (!stageStartTs) stageStartTs = now;

      const t = (now - stageStartTs) / 1000;
      const cycle = ((t % 16) + 16) % 16;
      const w = cssW;
      const h = cssH;
      if (!ctx || w <= 0 || h <= 0) return;

      drawBackdrop(w, h, t);

      const fade = 0.45;
      const beatAlpha = (start) => {
        let local = cycle - start;
        if (local < -fade) local += 16;
        if (local >= 0 && local < 4) {
          const inA = clamp01(local / fade);
          const outA = clamp01((4 - local) / fade);
          return Math.min(inA, outA);
        }
        return 0;
      };

      const a1 = beatAlpha(0);
      const a2 = beatAlpha(4);
      const a3 = beatAlpha(8);
      const a4 = beatAlpha(12);

      if (a1 > 0.01) drawDiscoBeat(w, h, cycle, a1);
      if (a2 > 0.01) drawClockBeat(w, h, cycle - 4, a2);
      if (a3 > 0.01) drawTitleBeat(w, h, cycle - 8, a3);
      if (a4 > 0.01) drawVinylBeat(w, h, cycle - 12, a4);
    }

    function canAnimate() {
      return !destroyed &&
        Boolean(ctx) &&
        Date.now() < NY2027_EXPIRY_MS &&
        !document.hidden &&
        !card.classList.contains('is-dismissed') &&
        !document.documentElement.classList.contains('low-ram-guard') &&
        !(reducedMotionMq && reducedMotionMq.matches) &&
        !hasOpenModal();
    }

    function syncStageLoop() {
      if (Date.now() >= NY2027_EXPIRY_MS) {
        selfDestruct();
        return;
      }
      if (canAnimate()) {
        resizeCanvas();
        if (!rafId) rafId = requestAnimationFrame(renderFrame);
      } else {
        stopLoop();
      }
    }

    const setHidden = (hidden, persist) => {
      if (destroyed) return;
      card.classList.toggle('is-dismissed', hidden);
      if (pillBtn) pillBtn.setAttribute('aria-expanded', hidden ? 'false' : 'true');
      if (!hidden && persist) replayCurtains();
      if (persist) {
        try {
          if (hidden) localStorage.setItem(KEY, '1');
          else localStorage.removeItem(KEY);
        } catch (_) {}
      }
      syncStageLoop();
    };

    try { setHidden(localStorage.getItem(KEY) === '1', false); } catch (_) {}
    if (closeBtn && closeBtn.dataset.tbWired !== '1') {
      closeBtn.dataset.tbWired = '1';
      closeBtn.addEventListener('click', onCloseClick);
    }
    if (replayBtn && replayBtn.dataset.tbWired !== '1') {
      replayBtn.dataset.tbWired = '1';
      replayBtn.addEventListener('click', replayCurtains);
    }
    if (pillBtn && pillBtn.dataset.tbWired !== '1') {
      pillBtn.dataset.tbWired = '1';
      pillBtn.addEventListener('click', onPillClick);
    }

    document.addEventListener('visibilitychange', onVisibilityChange);
    window.addEventListener('resize', onResize, { passive: true });
    if (typeof MutationObserver !== 'undefined') {
      mo = new MutationObserver(syncStageLoop);
      mo.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
      for (let i = 0; i < OVERLAY_IDS.length; i++) {
        const el = document.getElementById(OVERLAY_IDS[i]);
        if (el) mo.observe(el, { attributes: true, attributeFilter: ['class'] });
      }
    }

    expiryIntervalId = setInterval(() => {
      if (Date.now() >= NY2027_EXPIRY_MS) selfDestruct();
    }, 60_000);
    const msLeft = NY2027_EXPIRY_MS - Date.now();
    if (msLeft > 0 && msLeft < 86_400_000) {
      expiryTimeoutId = setTimeout(selfDestruct, msLeft + 50);
    }

    syncStageLoop();
  }

  const boot = () => {
    initUpperBarCollapseArrow();
    initMgArmacoSystemAudioButton();
    initLamboAuroraAtmosphere();
    initAuroraSakuraJugnuGroups();
    initWinterSnowAtmosphere();
    initNewYear2027CardToggle();
    initSakuroStatsHud();
    wireMiniPlayerProgressRail();
    wireShortcuts();
    mountSealAndReVancedCard();
    mountGeminiDawCoProducerCard();
    mountPlayerListeningEnhancements();
    mountYouTubeHubEnhancements();
    mountRoundDiscYouTubeFlipPortal();
    initTHubModeSwitcher();
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();

