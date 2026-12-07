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

  // 5. Permanent Seal Lightning Engine (with switchable options) + ReVanced + Background Mini-Player + Hyper FX
  function mountSealAndReVancedCard() {
    const bridge = window.AndroidBridge;
    const host = document.getElementById('v9NativeConverter');
    if (!bridge || !host || document.getElementById('v10SealProCard')) return;

    const card = document.createElement('div');
    card.id = 'v10SealProCard';
    card.className = 'v10-seal-card';

    const title = document.createElement('div');
    title.className = 'v10-seal-title';
    title.textContent = '⚡ SEAL LIGHTNING (PERMANENT) · FFmpeg + PO TOKEN · DOLBY/REVANCED';
    card.appendChild(title);

    const statusLine = document.createElement('div');
    statusLine.id = 'v10SealStatusLine';
    statusLine.className = 'v10-seal-status';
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

    const refreshStatus = (force) => {
      if (!force && document.hidden) return;
      const ytSec = document.getElementById('v7ScreenYoutube');
      if (!force && ytSec && ytSec.classList.contains('hidden')) return;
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
    window.onPoTokenUpdated = () => refreshStatus(true);
    refreshStatus(true);
    setInterval(() => refreshStatus(false), 6000);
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
    heading.className = 'v10-gemini-heading';
    heading.textContent = '✨ GEMINI AI MUSIC STUDIO (FREE TRIAL)';
    const trialBadge = document.createElement('span');
    trialBadge.id = 'v10GeminiTrialBadge';
    trialBadge.className = 'v10-gemini-badge';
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
    promptInput.className = 'v10-gemini-input';
    card.appendChild(promptInput);

    const actionRow = document.createElement('div');
    actionRow.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;align-items:center;';

    const btnGenerate = makeStudioBtn('✨ Generate Track with Gemini', () => triggerGeneration());
    btnGenerate.classList.add('v10-gemini-cta');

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
    statusText.className = 'v10-gemini-status';
    statusText.textContent = 'Compose a real multi-track instrumental with Gemini AI, play live, or load onto the Turntable Deck.';
    card.appendChild(statusText);

    // Live Sequencer Preview & Controls (shown once Gemini returns a real composition)
    const deckBox = document.createElement('div');
    deckBox.className = 'v10-gemini-deck';

    const trackMeta = document.createElement('div');
    trackMeta.className = 'v10-gemini-meta';
    deckBox.appendChild(trackMeta);

    const prodNote = document.createElement('div');
    prodNote.className = 'v10-gemini-note';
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
      const activePal = typeof window.getArmacoThemePalette === 'function' ? window.getArmacoThemePalette() : null;
      statusText.style.color = activePal ? activePal.secondary : '#FF536D';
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

    // Synced Live Lyrics Drawer (Theme-Matched Frosted Card)
    const lyricsDrawer = document.createElement('div');
    lyricsDrawer.id = 'v12LyricsDrawer';
    lyricsDrawer.className = 'v12-lyrics-drawer hidden relative z-10 w-full max-w-xl rounded-2xl p-3.5';
    lyricsDrawer.innerHTML = `
      <div class="flex items-center justify-between gap-2 pb-2 mb-2 border-b border-slate-700/40">
        <div class="min-w-0">
          <div class="text-[11px] font-extrabold tracking-wider uppercase v12-lyrics-heading">🎙 Live Synced Lyrics</div>
          <div id="v12LyricsTrackMeta" class="text-[10px] mono opacity-75 truncate">Tap any synced line to jump there</div>
        </div>
        <div class="flex items-center gap-1.5 shrink-0">
          <button type="button" id="btnV12LyricsRefresh" class="daw-btn v11-util-pill py-1 px-2 text-[10px] rounded-full">↻ Refresh</button>
          <button type="button" id="btnV12LyricsClose" class="daw-btn v11-util-pill py-1 px-2 text-[10px] rounded-full">✕</button>
        </div>
      </div>
      <div id="v12LyricsBody" class="v12-lyrics-body max-h-56 overflow-y-auto pr-1 text-center space-y-1.5"></div>
    `;

    utilDock.parentNode.insertBefore(strip, utilDock.nextSibling);
    strip.parentNode.insertBefore(lyricsDrawer, strip.nextSibling);

    const lyricsBody = lyricsDrawer.querySelector('#v12LyricsBody');
    const lyricsMeta = lyricsDrawer.querySelector('#v12LyricsTrackMeta');

    function cleanTrackQuery(rawTitle) {
      return String(rawTitle || '')
        .replace(/\(official.*?\)|\[official.*?\]|\(lyrics.*?\)|\[lyrics.*?\]|\(audio.*?\)|\(music video.*?\)|\|.*$/gi, '')
        .replace(/Armaco MG Audio\s*[—-]\s*No Track Loaded/i, '')
        .replace(/\s+/g, ' ')
        .trim();
    }

    async function fetchLiveLyrics(forceReload) {
      const titleEl = document.getElementById('v7PlayerTitle');
      const rawTitle = (titleEl ? titleEl.textContent : '').trim();
      const cleaned = cleanTrackQuery(rawTitle);
      if (!cleaned) {
        lyricsMeta.textContent = 'Play any song to load live synced lyrics';
        lyricsBody.innerHTML = '<p class="text-xs opacity-70 py-6">Load a song or stream from YouTube Hub first.</p>';
        return;
      }
      if (!forceReload && cleaned === loadedLyricsTrack && lyricsBody.children.length > 0) return;
      loadedLyricsTrack = cleaned;
      syncedLines = [];
      activeLineIndex = -1;
      lyricsMeta.textContent = 'Searching lyrics for "' + cleaned + '"…';
      lyricsBody.innerHTML = '<p class="text-xs mono opacity-75 py-5">⏳ Fetching synced lyrics from LRCLIB…</p>';

      const apiUrl = 'https://lrclib.net/api/search?q=' + encodeURIComponent(cleaned);
      const isAndroid = !!(window.AndroidBridge && typeof window.AndroidBridge.isAndroidApp === 'function');
      const fetchUrl = isAndroid ? ('/__cors_proxy__?url=' + encodeURIComponent(apiUrl)) : apiUrl;

      try {
        const res = await fetch(fetchUrl, { signal: AbortSignal.timeout(7000) });
        if (!res.ok) throw new Error('HTTP ' + res.status);
        const list = await res.json();
        if (!Array.isArray(list) || list.length === 0) {
          lyricsMeta.textContent = cleaned;
          lyricsBody.innerHTML = '<p class="text-xs opacity-70 py-5">No synced lyrics found for this track yet.</p>';
          return;
        }
        const best = list.find((x) => x && x.syncedLyrics) || list.find((x) => x && x.plainLyrics) || list[0];
        lyricsMeta.textContent = `${best.trackName || cleaned}${best.artistName ? ' · ' + best.artistName : ''}${best.syncedLyrics ? ' · Synced (tap line to seek)' : ' · Plain Lyrics'}`;
        lyricsBody.innerHTML = '';

        if (best.syncedLyrics) {
          syncedLines = parseLrcText(best.syncedLyrics);
          syncedLines.forEach((line, idx) => {
            const btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'v12-lyric-line block w-full text-center px-2.5 py-1.5 rounded-xl text-xs transition-all';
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
        } else if (best.plainLyrics) {
          String(best.plainLyrics).split(/\r?\n/).forEach((txt) => {
            const p = document.createElement('p');
            p.className = 'text-xs opacity-85 py-0.5';
            p.textContent = txt.trim() || '♪';
            lyricsBody.appendChild(p);
          });
        } else {
          lyricsBody.innerHTML = '<p class="text-xs opacity-70 py-5">Instrumental track or lyrics unavailable.</p>';
        }
      } catch (_) {
        lyricsMeta.textContent = cleaned;
        lyricsBody.innerHTML = '<p class="text-xs opacity-70 py-5">Could not reach LRCLIB right now. Tap Refresh to retry.</p>';
      }
    }

    function syncActiveLyricLine() {
      if (!lyricsOpen || !syncedLines.length) return;
      const curEl = document.getElementById('v7TimeCur');
      const curSec = parseTimeToSec(curEl ? curEl.textContent : '0:00');
      let found = -1;
      for (let i = 0; i < syncedLines.length; i++) {
        if (curSec + 0.25 >= syncedLines[i].time) found = i;
        else break;
      }
      if (found === activeLineIndex) return;
      activeLineIndex = found;
      const nodes = lyricsBody.querySelectorAll('.v12-lyric-line');
      nodes.forEach((el, idx) => {
        const isCur = idx === found;
        el.classList.toggle('is-current-lyric', isCur);
        if (isCur) {
          try { el.scrollIntoView({ behavior: 'smooth', block: 'center' }); } catch (_) {}
        }
      });
    }

    function setLyricsVisible(open) {
      lyricsOpen = open;
      btnLyrics.classList.toggle('is-active-pill', open);
      lyricsDrawer.classList.toggle('hidden', !open);
      if (open) {
        fetchLiveLyrics(false);
        if (!lyricsTicker) lyricsTicker = setInterval(() => {
          const t = cleanTrackQuery(document.getElementById('v7PlayerTitle')?.textContent || '');
          if (t && t !== loadedLyricsTrack) fetchLiveLyrics(false);
          syncActiveLyricLine();
        }, 450);
      } else if (lyricsTicker) {
        clearInterval(lyricsTicker);
        lyricsTicker = null;
      }
    }

    btnLyrics.addEventListener('click', () => setLyricsVisible(!lyricsOpen));
    lyricsDrawer.querySelector('#btnV12LyricsClose')?.addEventListener('click', () => setLyricsVisible(false));
    lyricsDrawer.querySelector('#btnV12LyricsRefresh')?.addEventListener('click', () => fetchLiveLyrics(true));
  }

  // ---------------------------------------------------------------------------
  // 8. YOUTUBE HUB ENHANCEMENTS (Inbuilt uBlock Origin Lite Shield + Discovery Chips + Recent Searches)
  // ---------------------------------------------------------------------------
  function mountYouTubeHubEnhancements() {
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
    wrap.className = 'v12-yt-hub-extras flex flex-col gap-2.5';

    // A) Inbuilt uBlock Origin Lite Shield Control Strip (Zero Yandex Required)
    const ubolBar = document.createElement('div');
    ubolBar.id = 'v12UbolBar';
    ubolBar.className = 'v12-ubol-bar rounded-xl px-3 py-2.5 flex flex-wrap items-center justify-between gap-2';
    ubolBar.innerHTML = `
      <div class="flex items-center gap-2 min-w-0">
        <span class="v12-ubol-shield-dot" aria-hidden="true">🛡</span>
        <div class="min-w-0">
          <div class="flex items-center gap-1.5 flex-wrap">
            <span class="text-[11px] font-extrabold tracking-wide v12-ubol-title">uBlock Origin Lite · Inbuilt</span>
            <span id="v12UbolBadge" class="v12-ubol-badge mono text-[9.5px] font-bold px-2 py-0.5 rounded-full">OPTIMAL</span>
          </div>
          <div id="v12UbolStats" class="text-[10px] mono opacity-75 truncate">Built-in ad &amp; tracker shield · No Yandex browser needed</div>
        </div>
      </div>
      <div class="flex items-center gap-1.5 flex-wrap">
        <button type="button" data-ubol-mode="basic" class="v12-ubol-mode-btn text-[10px] font-bold px-2 py-1 rounded-lg">Basic</button>
        <button type="button" data-ubol-mode="optimal" class="v12-ubol-mode-btn text-[10px] font-bold px-2 py-1 rounded-lg">Optimal</button>
        <button type="button" data-ubol-mode="complete" class="v12-ubol-mode-btn text-[10px] font-bold px-2 py-1 rounded-lg">Complete</button>
        <button type="button" id="btnV12OpenYtApp" class="daw-btn daw-btn-blue py-1 px-2.5 text-[10.5px] font-bold rounded-lg">▶ Ad-Free YT</button>
      </div>
    `;

    // B) Instant Discovery Mood/Genre Chips Row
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

    // C) Recent Searches Chips Row (persisted in localStorage)
    const recentRow = document.createElement('div');
    recentRow.id = 'v12YtRecentRow';
    recentRow.className = 'hidden flex items-center gap-1.5 flex-wrap';

    wrap.append(ubolBar, moodRow, recentRow);
    statusBanner.parentNode.insertBefore(wrap, statusBanner);

    function refreshUbolUi(statusObj) {
      let st = statusObj;
      if (!st && window.AndroidBridge && typeof window.AndroidBridge.getUBlockLiteStatusJson === 'function') {
        try { st = JSON.parse(window.AndroidBridge.getUBlockLiteStatusJson() || '{}'); } catch (_) {}
      }
      if (!st || typeof st !== 'object') return;
      const mode = String(st.mode || 'optimal').toLowerCase();
      const enabled = st.enabled !== false;
      const badge = ubolBar.querySelector('#v12UbolBadge');
      const stats = ubolBar.querySelector('#v12UbolStats');
      if (badge) badge.textContent = enabled ? String(st.modeLabel || mode).toUpperCase() : 'PAUSED';
      if (stats) {
        const sess = Number(st.sessionBlocked) || 0;
        const life = Number(st.lifetimeBlocked) || 0;
        const rules = Number(st.activeRuleCount) || 0;
        stats.textContent = `${rules} rules active · ${sess} blocked now · ${life} total · No external browser needed`;
      }
      ubolBar.querySelectorAll('[data-ubol-mode]').forEach((b) => {
        b.classList.toggle('is-active-mode', enabled && b.dataset.ubolMode === mode);
      });
    }

    ubolBar.querySelectorAll('[data-ubol-mode]').forEach((b) => {
      b.addEventListener('click', () => {
        const mode = b.dataset.ubolMode;
        if (window.AndroidBridge && typeof window.AndroidBridge.setUBlockLiteOption === 'function') {
          try {
            const next = JSON.parse(window.AndroidBridge.setUBlockLiteOption('mode', mode) || '{}');
            refreshUbolUi(next);
            if (typeof window.toast === 'function') window.toast(`🛡 uBlock Origin Lite: ${next.modeLabel || mode} Mode`);
            return;
          } catch (_) {}
        }
        refreshUbolUi({ enabled: true, mode, modeLabel: mode });
      });
    });

    ubolBar.querySelector('#btnV12OpenYtApp')?.addEventListener('click', () => {
      if (window.AndroidBridge && typeof window.AndroidBridge.openYouTubeVideoInApp === 'function') {
        window.AndroidBridge.openYouTubeVideoInApp('');
      } else if (window.AndroidBridge && typeof window.AndroidBridge.openYouTubeBrowser === 'function') {
        window.AndroidBridge.openYouTubeBrowser();
      }
    });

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

    // Auto-hydrate live YouTube Discovery results once when user first visits YouTube Hub
    let autoHydrated = false;
    const ytTabBtn = document.querySelector('[data-v7-tab="youtube"]');
    if (ytTabBtn) {
      ytTabBtn.addEventListener('click', () => {
        refreshUbolUi();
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

    refreshUbolUi();
    renderRecentSearches();
  }

  const boot = () => {
    initSakuroStatsHud();
    wireMiniPlayerProgressRail();
    wireShortcuts();
    mountSealAndReVancedCard();
    mountGeminiMusicStudioCard();
    mountPlayerListeningEnhancements();
    mountYouTubeHubEnhancements();
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
