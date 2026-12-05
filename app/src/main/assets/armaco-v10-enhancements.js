(() => {
  'use strict';

  // Apply adaptive low-RAM guard class automatically on constrained audio devices
  try {
    if (window.AndroidBridge && window.AndroidBridge.isLowRamAudioDevice && window.AndroidBridge.isLowRamAudioDevice()) {
      document.documentElement.classList.add('low-ram-guard');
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

    window.toggleArmacoStatsHud = (force) => {
      const show = typeof force === 'boolean' ? force : hud.style.display === 'none';
      hud.style.display = show ? 'block' : 'none';
      if (show) updateHud();
      return show;
    };

    function formatCacheMb(bytes) {
      if (!Number.isFinite(bytes) || bytes <= 0) return '0.0 MB';
      return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
    }

    function updateHud() {
      if (hud.style.display === 'none') return;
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

    setInterval(updateHud, 1200);
  }

  // 3. Live AlgerMusicPlayer-style 2px progress rail synced to seek slider
  function wireMiniPlayerProgressRail() {
    const syncRail = () => {
      const mini = document.getElementById('v7MiniPlayer');
      const slider = document.getElementById('v7SeekSlider');
      if (!mini || !slider) return;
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
    setInterval(syncRail, 500);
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
    b.style.cssText = [
      'padding:7px 11px', 'border-radius:10px', 'font:700 11px/1.2 "JetBrains Mono",monospace',
      'background:rgba(20,36,56,0.92)', 'color:#d4fffa',
      'border:1px solid rgba(102,229,223,0.38)', 'cursor:pointer', 'min-height:36px'
    ].join(';');
    b.addEventListener('click', onClick);
    return b;
  }

  function styleStudioToggle(btn, active) {
    btn.style.background = active ? 'rgba(102,229,223,0.94)' : 'rgba(20,36,56,0.92)';
    btn.style.color = active ? '#07090E' : '#cbd5e1';
  }

  // 5. Permanent Seal Lightning Engine (with switchable options) + ReVanced + Background Mini-Player + Hyper FX
  function mountSealAndReVancedCard() {
    const bridge = window.AndroidBridge;
    const host = document.getElementById('v9NativeConverter');
    if (!bridge || !host || document.getElementById('v10SealProCard')) return;

    const card = document.createElement('div');
    card.id = 'v10SealProCard';
    card.style.cssText = [
      'margin-top:10px', 'padding:12px', 'border-radius:14px',
      'background:rgba(8,14,24,0.88)', 'border:1px solid rgba(102,229,223,0.38)',
      'display:flex', 'flex-direction:column', 'gap:8px'
    ].join(';');

    const title = document.createElement('div');
    title.style.cssText = 'font:700 11px/1.3 "JetBrains Mono",monospace;color:#66E5DF;letter-spacing:0.06em;';
    title.textContent = '⚡ SEAL LIGHTNING (PERMANENT) · FFmpeg + PO TOKEN · DOLBY/REVANCED';
    card.appendChild(title);

    const statusLine = document.createElement('div');
    statusLine.id = 'v10SealStatusLine';
    statusLine.style.cssText = 'font:11px/1.4 "JetBrains Mono",monospace;color:#cbd5e1;';
    card.appendChild(statusLine);

    const row1 = document.createElement('div');
    row1.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;';
    card.appendChild(row1);

    const row2 = document.createElement('div');
    row2.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;';
    card.appendChild(row2);

    const engineOrder = ['seal_permanent', 'auto_hybrid', 'gateway_fast'];
    const engineLabels = {
      seal_permanent: '⚡ Engine: Seal Permanent',
      auto_hybrid: '⚡ Engine: Auto Hybrid',
      gateway_fast: '⚡ Engine: Fast Gateway'
    };

    const readSettings = () => {
      try {
        return JSON.parse((bridge.getReVancedSettingsJson && bridge.getReVancedSettingsJson()) || '{}');
      } catch (_) {
        return {};
      }
    };

    const refreshStatus = () => {
      try {
        const pot = JSON.parse((bridge.getPoTokenStatus && bridge.getPoTokenStatus()) || '{}');
        const seal = JSON.parse((bridge.getSealEngineStatus && bridge.getSealEngineStatus()) || '{}');
        const rv = readSettings();
        const mode = rv.downloadEngineMode || (rv.preferYtDlpEngine === false ? 'auto_hybrid' : 'seal_permanent');
        const potTxt = pot.fresh ? `ACTIVE (${pot.source})` : (pot.hasVisitorData ? 'VisitorData Ready' : 'Auto-Mint');
        statusLine.textContent =
          `Engine: ${mode === 'seal_permanent' ? 'SEAL PERMANENT' : (mode === 'gateway_fast' ? 'FAST GATEWAY' : 'AUTO HYBRID')} · ` +
          `${seal.ytDlpReady ? 'yt-dlp READY' : 'yt-dlp Standby'} · ` +
          `${seal.ffmpegReady ? 'FFmpeg READY' : 'FFmpeg Bundled'} · PO Token: ${potTxt}`;
        btnEngineMode.textContent = engineLabels[mode] || engineLabels.seal_permanent;
        styleStudioToggle(btnEngineMode, mode === 'seal_permanent');
        styleStudioToggle(btnSponsor, rv.sponsorBlockEnabled !== false);
        styleStudioToggle(btnSilence, !!rv.skipSilenceEnabled);
        btnBoost.textContent = `🔊 Boost +${rv.loudnessBoostDb || 0}dB`;
        const hyperOn = document.documentElement.classList.contains('hyper-liquid-fx');
        btnHyperFx.textContent = hyperOn ? '🌈 Hyper FX: ON' : '🌈 Hyper FX: OFF';
        styleStudioToggle(btnHyperFx, hyperOn);
      } catch (_) {}
    };

    const btnEngineMode = makeStudioBtn('⚡ Engine: Seal Permanent', () => {
      const rv = readSettings();
      const cur = rv.downloadEngineMode || 'seal_permanent';
      const next = engineOrder[(engineOrder.indexOf(cur) + 1) % engineOrder.length];
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('downloadEngineMode', next);
        refreshStatus();
        if (typeof window.toast === 'function') {
          window.toast('Download Engine switched to ' + (engineLabels[next] || next));
        }
      }
    });

    const btnMint = makeStudioBtn('🔑 Mint PO Token', () => {
      if (bridge.mintPoTokenAsync) {
        statusLine.textContent = 'Minting fresh BotGuard PO Token on-device…';
        bridge.mintPoTokenAsync();
      }
    });

    const btnBgMini = makeStudioBtn('🎧 Background Mini', () => {
      if (bridge.triggerBackgroundMiniPlayer) {
        bridge.triggerBackgroundMiniPlayer();
      } else if (typeof window.__setBackgroundMiniPlayerActive === 'function') {
        window.__setBackgroundMiniPlayerActive(!window.__armacoBgMiniActive);
      }
    });

    const btnSponsor = makeStudioBtn('⏭ SponsorBlock', () => {
      const rv = readSettings();
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('sponsorBlockEnabled', String(!(rv.sponsorBlockEnabled !== false)));
        refreshStatus();
      }
    });

    const btnSilence = makeStudioBtn('🔇 Skip Silence', () => {
      const rv = readSettings();
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('skipSilenceEnabled', String(!rv.skipSilenceEnabled));
        refreshStatus();
      }
    });

    let sleepIdx = 0;
    const sleepSteps = [0, 15, 30, 45, 60];
    const btnSleep = makeStudioBtn('🌙 Sleep: Off', () => {
      sleepIdx = (sleepIdx + 1) % sleepSteps.length;
      const mins = sleepSteps[sleepIdx];
      if (bridge.setSleepTimerMinutes) bridge.setSleepTimerMinutes(mins);
      btnSleep.textContent = mins > 0 ? `🌙 Sleep: ${mins}m` : '🌙 Sleep: Off';
      styleStudioToggle(btnSleep, mins > 0);
    });

    const btnBoost = makeStudioBtn('🔊 Boost +0dB', () => {
      const rv = readSettings();
      const nextDb = ((rv.loudnessBoostDb || 0) + 3) % 12;
      const clamped = nextDb > 9 ? 0 : nextDb;
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('loudnessBoostDb', String(clamped));
        refreshStatus();
      }
    });

    const btnHyperFx = makeStudioBtn('🌈 Hyper FX: ON', () => {
      const next = !document.documentElement.classList.contains('hyper-liquid-fx');
      document.documentElement.classList.toggle('hyper-liquid-fx', next);
      try { localStorage.setItem('armaco_hyper_liquid_fx', next ? '1' : '0'); } catch (_) {}
      refreshStatus();
    });

    const btnWidget = makeStudioBtn('📌 Add Home Widget', () => {
      if (bridge.requestPinHomeWidget) {
        bridge.requestPinHomeWidget();
      }
    });

    row1.appendChild(btnEngineMode);
    row1.appendChild(btnMint);
    row1.appendChild(btnBgMini);
    row1.appendChild(btnSponsor);
    row2.appendChild(btnSilence);
    row2.appendChild(btnSleep);
    row2.appendChild(btnBoost);
    row2.appendChild(btnHyperFx);
    row2.appendChild(btnWidget);

    host.appendChild(card);
    window.onPoTokenUpdated = () => refreshStatus();
    refreshStatus();
    setInterval(refreshStatus, 6000);
  }

  // 6. Gemini AI Music Generation Trial Studio (Firebase AI Logic -> Multi-Track Web Audio Synth + Deck WAV Loader)
  const pendingGeminiCallbacks = new Map();
  window.__onGeminiMusicDone = (cbId, b64) => {
    const resolve = pendingGeminiCallbacks.get(cbId);
    if (!resolve) return;
    pendingGeminiCallbacks.delete(cbId);
    try {
      const bin = atob(String(b64 || ''));
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      const jsonText = new TextDecoder('utf-8').decode(bytes);
      resolve(JSON.parse(jsonText));
    } catch (e) {
      resolve({ ok: false, error: 'Failed to decode Gemini composition payload.' });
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

  function mountGeminiMusicStudioCard() {
    const bridge = window.AndroidBridge;
    const playerHost = document.getElementById('v7ScreenPlayer');
    if (!playerHost || document.getElementById('v10GeminiStudioCard')) return;

    const card = document.createElement('div');
    card.id = 'v10GeminiStudioCard';
    card.style.cssText = [
      'width:100%', 'max-width:560px', 'margin:14px auto 10px auto', 'padding:14px',
      'border-radius:16px', 'display:flex', 'flex-direction:column', 'gap:10px', 'position:relative', 'z-index:2'
    ].join(';');

    const headerRow = document.createElement('div');
    headerRow.style.cssText = 'display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;';
    const heading = document.createElement('div');
    heading.style.cssText = 'font:800 12px/1.3 "JetBrains Mono",monospace;color:#E9D5FF;letter-spacing:0.06em;';
    heading.textContent = '✨ GEMINI AI MUSIC STUDIO (FREE TRIAL)';
    const trialBadge = document.createElement('span');
    trialBadge.id = 'v10GeminiTrialBadge';
    trialBadge.style.cssText = [
      'font:700 10.5px/1 "JetBrains Mono",monospace', 'padding:4px 9px', 'border-radius:999px',
      'background:rgba(168,85,247,0.22)', 'border:1px solid rgba(192,132,252,0.52)', 'color:#F3E8FF'
    ].join(';');
    trialBadge.textContent = '5 / 5 Free Trials';
    headerRow.appendChild(heading);
    headerRow.appendChild(trialBadge);
    card.appendChild(headerRow);

    // Quick Style Presets
    const presets = [
      { label: '🌙 Slowed + Reverb Hit', style: 'Viral Slowed + Reverb', prompt: 'Emotional midnight slowed reverb hit with lush ethereal pads and deep 808 sub bass' },
      { label: '🔥 boAt Cyber Phonk', style: 'boAt Bass Phonk', prompt: 'Aggressive phonk beat with distorted 808 bass, cowbell lead, and punchy trap drums' },
      { label: '🌌 Dolby Synthwave', style: 'Dolby Atmos Synthwave', prompt: 'Cinematic 80s neon synthwave anthem with wide stereo chords and driving arpeggio' },
      { label: '☕ Midnight Lo-Fi', style: 'Lo-Fi Chill', prompt: 'Warm rainy night lo-fi hip hop with dusty jazz chords and gentle swing' }
    ];
    let selectedStyle = presets[0].style;

    const chipRow = document.createElement('div');
    chipRow.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;';
    const chipBtns = [];
    presets.forEach((p, idx) => {
      const b = makeStudioBtn(p.label, () => {
        selectedStyle = p.style;
        promptInput.value = p.prompt;
        chipBtns.forEach((btn, i) => styleStudioToggle(btn, i === idx));
      });
      styleStudioToggle(b, idx === 0);
      chipBtns.push(b);
      chipRow.appendChild(b);
    });
    card.appendChild(chipRow);

    const promptInput = document.createElement('input');
    promptInput.type = 'text';
    promptInput.id = 'v10GeminiPromptInput';
    promptInput.placeholder = 'Describe your hit track (mood, bass, reverb, instruments)…';
    promptInput.value = presets[0].prompt;
    promptInput.style.cssText = [
      'width:100%', 'padding:10px 12px', 'border-radius:11px', 'font:12px/1.35 system-ui,sans-serif',
      'background:rgba(7,11,20,0.88)', 'color:#EFFCF5', 'border:1px solid rgba(102,229,223,0.34)', 'outline:none'
    ].join(';');
    card.appendChild(promptInput);

    const actionRow = document.createElement('div');
    actionRow.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;align-items:center;';

    const btnGenerate = makeStudioBtn('✨ Generate Track with Gemini', () => triggerGeneration());
    btnGenerate.style.background = 'linear-gradient(135deg,#66E5DF,#A855F7)';
    btnGenerate.style.color = '#07090E';
    btnGenerate.style.border = 'none';

    const btnBgPlay = makeStudioBtn('🎧 Background Mini', () => {
      if (bridge && bridge.triggerBackgroundMiniPlayer) {
        bridge.triggerBackgroundMiniPlayer();
      } else if (typeof window.__setBackgroundMiniPlayerActive === 'function') {
        window.__setBackgroundMiniPlayerActive(!window.__armacoBgMiniActive);
      }
    });

    const btnResetTrial = makeStudioBtn('↺ Reset Trial', () => {
      if (bridge && bridge.resetGeminiMusicTrial) {
        try {
          const st = JSON.parse(bridge.resetGeminiMusicTrial());
          updateTrialBadge(st);
          statusText.textContent = 'Free trial quota reset. Ready to compose with Gemini!';
        } catch (_) {}
      }
    });
    btnResetTrial.style.display = 'none';

    actionRow.appendChild(btnGenerate);
    actionRow.appendChild(btnBgPlay);
    actionRow.appendChild(btnResetTrial);
    card.appendChild(actionRow);

    const statusText = document.createElement('div');
    statusText.id = 'v10GeminiStatusText';
    statusText.style.cssText = 'font:11.5px/1.4 "JetBrains Mono",monospace;color:#cbd5e1;';
    statusText.textContent = 'Compose a real multi-track instrumental with Gemini AI, play live, or load onto the Turntable Deck.';
    card.appendChild(statusText);

    // Live Sequencer Preview & Controls (shown once Gemini returns a real composition)
    const deckBox = document.createElement('div');
    deckBox.style.cssText = [
      'display:none', 'flex-direction:column', 'gap:8px', 'padding:10px', 'border-radius:12px',
      'background:rgba(6,10,18,0.82)', 'border:1px solid rgba(102,229,223,0.30)'
    ].join(';');

    const trackMeta = document.createElement('div');
    trackMeta.style.cssText = 'font:700 12px/1.35 "JetBrains Mono",monospace;color:#66E5DF;';
    deckBox.appendChild(trackMeta);

    const prodNote = document.createElement('div');
    prodNote.style.cssText = 'font:11px/1.4 system-ui,sans-serif;color:#94a3b8;';
    deckBox.appendChild(prodNote);

    const stepsBar = document.createElement('div');
    stepsBar.className = 'v10-gem-steps';
    const stepCells = [];
    for (let i = 0; i < 16; i++) {
      const cell = document.createElement('div');
      cell.className = 'v10-gem-step';
      stepsBar.appendChild(cell);
      stepCells.push(cell);
    }
    deckBox.appendChild(stepsBar);

    const deckControls = document.createElement('div');
    deckControls.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;';

    let currentComp = null;
    let synthCtx = null;
    let synthTimer = null;
    let synthStep = 0;
    let synthSlowedMode = true;

    const stopSynth = () => {
      if (synthTimer) {
        clearInterval(synthTimer);
        synthTimer = null;
      }
      window.__armacoGeminiSynthPlaying = false;
      btnPlaySynth.textContent = '▶ Play Live Synth';
      styleStudioToggle(btnPlaySynth, false);
      stepCells.forEach(c => c.classList.remove('is-active'));
      if (typeof window.__setTonearmState === 'function' && !(window.S && window.S.playing)) {
        window.__setTonearmState('parked');
      }
    };

    const startSynth = () => {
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
      btnPlaySynth.textContent = '⏸ Stop Synth';
      styleStudioToggle(btnPlaySynth, true);
      if (typeof window.__setTonearmState === 'function') window.__setTonearmState('playing');

      const tick = () => {
        if (!currentComp || !synthCtx) return;
        const idx = synthStep % 16;
        stepCells.forEach((c, i) => c.classList.toggle('is-active', i === idx));
        scheduleSynthStep(synthCtx, master, convolver, currentComp, idx, synthCtx.currentTime + 0.02, stepDur, effectiveRate);
        synthStep++;
      };
      tick();
      synthTimer = setInterval(tick, Math.max(70, Math.round(stepDur * 1000)));
    };

    const btnPlaySynth = makeStudioBtn('▶ Play Live Synth', () => {
      if (synthTimer) stopSynth(); else startSynth();
    });

    const btnSlowedMix = makeStudioBtn('🌙 Slowed+Reverb: ON', () => {
      synthSlowedMode = !synthSlowedMode;
      btnSlowedMix.textContent = synthSlowedMode ? '🌙 Slowed+Reverb: ON' : '🌙 Slowed+Reverb: OFF';
      styleStudioToggle(btnSlowedMix, synthSlowedMode);
      if (synthTimer) startSynth();
    });
    styleStudioToggle(btnSlowedMix, true);

    const btnLoadDeck = makeStudioBtn('💿 Render & Load to Deck', async () => {
      if (!currentComp) return;
      stopSynth();
      btnLoadDeck.disabled = true;
      btnLoadDeck.textContent = '⏳ Rendering Studio Master…';
      try {
        const OfflineCtx = window.OfflineAudioContext || window.webkitOfflineAudioContext;
        const rate = synthSlowedMode ? Math.min(0.85, Number(currentComp.slowedRate) || 0.84) : 1.0;
        const bpm = Math.max(65, Math.min(160, Number(currentComp.bpm) || 112)) * rate;
        const stepDur = (60 / bpm) / 4;
        const totalSteps = 64; // 4 full loops for turntable remixing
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
        const trackTitle = (currentComp.title || 'Gemini Studio Hit') + (synthSlowedMode ? ' (Slowed+Reverb)' : '');
        if (typeof window.onAudioReady === 'function') {
          window.onAudioReady(renderedBuf, trackTitle);
          if (typeof window.switchV7Screen === 'function') window.switchV7Screen('player');
          if (typeof window.play === 'function') window.play();
          statusText.textContent = '✓ Loaded "' + trackTitle + '" onto TigerBeats Turntable Deck!';
        }
      } catch (err) {
        statusText.textContent = '⚠️ Could not render track to deck: ' + (err && err.message ? err.message : 'audio error');
      } finally {
        btnLoadDeck.disabled = false;
        btnLoadDeck.textContent = '💿 Render & Load to Deck';
      }
    });

    deckControls.appendChild(btnPlaySynth);
    deckControls.appendChild(btnSlowedMix);
    deckControls.appendChild(btnLoadDeck);
    deckBox.appendChild(deckControls);
    card.appendChild(deckBox);

    function updateTrialBadge(st) {
      if (!st) return;
      const rem = Number(st.remaining ?? 5);
      const max = Number(st.maxTrials ?? 5);
      trialBadge.textContent = `${rem} / ${max} Free Trials`;
      btnResetTrial.style.display = rem <= 0 ? 'inline-block' : 'none';
    }

    function refreshTrialBadge() {
      if (bridge && bridge.getGeminiTrialStatusJson) {
        try { updateTrialBadge(JSON.parse(bridge.getGeminiTrialStatusJson())); } catch (_) {}
      }
    }

    async function triggerGeneration() {
      if (!bridge || !bridge.generateGeminiMusicTrialAsync) {
        statusText.textContent = '⚠️ Gemini AI Music Studio requires the Android app build.';
        return;
      }
      stopSynth();
      btnGenerate.disabled = true;
      btnGenerate.textContent = '✨ Composing with Gemini…';
      statusText.style.color = '#66E5DF';
      statusText.textContent = 'Gemini is composing chords, melody, 808 bass & drums…';

      const cbId = 'gem_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
      const result = await new Promise((resolve) => {
        const timer = setTimeout(() => {
          pendingGeminiCallbacks.delete(cbId);
          resolve({ ok: false, error: 'Gemini generation timed out. Please try again.' });
        }, 62000);
        pendingGeminiCallbacks.set(cbId, (payload) => {
          clearTimeout(timer);
          resolve(payload);
        });
        bridge.generateGeminiMusicTrialAsync(promptInput.value.trim(), selectedStyle, cbId);
      });

      btnGenerate.disabled = false;
      btnGenerate.textContent = '✨ Generate Track with Gemini';

      if (result && result.trial) updateTrialBadge(result.trial);

      if (result && result.ok && result.composition) {
        currentComp = result.composition;
        deckBox.style.display = 'flex';
        statusText.style.color = '#86EFAC';
        statusText.textContent = `✓ Composed by ${result.model || 'Gemini'} · Ready to play or load on Turntable!`;
        trackMeta.textContent =
          `${currentComp.title || 'Gemini Hit'} · ${currentComp.genre || selectedStyle} · ` +
          `${currentComp.bpm || 112} BPM · ${currentComp.musicalKey || 'F minor'}`;
        prodNote.textContent = currentComp.productionNotes || 'Ready for Dolby Atmos & Slowed+Reverb playback.';
        const mel = Array.isArray(currentComp.melodyMidi) ? currentComp.melodyMidi : [];
        const kicks = Array.isArray(currentComp.kickSteps) ? currentComp.kickSteps : [];
        stepCells.forEach((cell, i) => {
          cell.classList.toggle('has-note', (Number(mel[i]) || 0) > 0 || (Number(kicks[i]) || 0) > 0);
        });
        startSynth();
      } else {
        statusText.style.color = '#FDA4AF';
        statusText.textContent = '⚠️ ' + ((result && result.error) || 'Gemini could not generate a track right now.');
      }
    }

    refreshTrialBadge();
    playerHost.appendChild(card);
  }

  const boot = () => {
    initSakuroStatsHud();
    wireMiniPlayerProgressRail();
    wireShortcuts();
    mountSealAndReVancedCard();
    mountGeminiMusicStudioCard();
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
