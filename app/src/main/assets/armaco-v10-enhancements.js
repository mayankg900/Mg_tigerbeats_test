(() => {
  'use strict';

  // Apply adaptive low-RAM guard class automatically on constrained audio devices
  try {
    if (window.AndroidBridge && window.AndroidBridge.isLowRamAudioDevice && window.AndroidBridge.isLowRamAudioDevice()) {
      document.documentElement.classList.add('low-ram-guard');
    }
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
      hud.textContent =
        `ENGINE : ARMaco V10\n` +
        `OUTPUT : ${String(hp).toUpperCase()}\n` +
        `RENDER : ${fps}\n` +
        `THEME  : ${String(theme).toUpperCase()}\n` +
        `CACHE  : ${formatCacheMb(cacheBytes)}\n` +
        `ADAPT  : ${lowRam ? 'L1 Low-RAM Guard' : 'Full Liquid 3D'}`;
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

  // 5. Seal yt-dlp + FFmpeg + PO Token + ReVanced + Media3 ExoPlayer Pro Panel inside Converter
  function mountSealAndReVancedCard() {
    const bridge = window.AndroidBridge;
    const host = document.getElementById('v9NativeConverter');
    if (!bridge || !host || document.getElementById('v10SealProCard')) return;

    const card = document.createElement('div');
    card.id = 'v10SealProCard';
    card.style.cssText = [
      'margin-top:10px', 'padding:12px', 'border-radius:12px',
      'background:rgba(8,14,24,0.88)', 'border:1px solid rgba(102,229,223,0.34)',
      'display:flex', 'flex-direction:column', 'gap:8px'
    ].join(';');

    const title = document.createElement('div');
    title.style.cssText = 'font:700 11px/1.3 "JetBrains Mono",monospace;color:#66E5DF;letter-spacing:0.06em;';
    title.textContent = '⚡ SEAL yt-dlp + FFmpeg + PO TOKEN · REVANCED MEDIA3 ENGINE';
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

    const makeBtn = (label, onClick) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.textContent = label;
      b.style.cssText = [
        'padding:6px 10px', 'border-radius:10px', 'font:700 11px/1.2 "JetBrains Mono",monospace',
        'background:rgba(20,36,56,0.92)', 'color:#d4fffa',
        'border:1px solid rgba(102,229,223,0.38)', 'cursor:pointer', 'min-height:34px'
      ].join(';');
      b.addEventListener('click', onClick);
      return b;
    };

    const styleToggle = (btn, active) => {
      btn.style.background = active ? 'rgba(102,229,223,0.92)' : 'rgba(20,36,56,0.92)';
      btn.style.color = active ? '#07090E' : '#cbd5e1';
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
        const potTxt = pot.fresh ? `ACTIVE (${pot.source})` : (pot.hasVisitorData ? 'VisitorData Ready' : 'Auto-Mint');
        statusLine.textContent =
          `Backup: ${seal.ytDlpReady ? 'yt-dlp READY' : 'yt-dlp Standby'} · ` +
          `${seal.ffmpegReady ? 'FFmpeg READY' : 'FFmpeg Bundled'} · PO Token: ${potTxt}`;
        styleToggle(btnPreferSeal, !!rv.preferYtDlpEngine);
        styleToggle(btnSponsor, rv.sponsorBlockEnabled !== false);
        styleToggle(btnSilence, !!rv.skipSilenceEnabled);
        btnBoost.textContent = `🔊 Boost +${rv.loudnessBoostDb || 0}dB`;
      } catch (_) {}
    };

    const btnMint = makeBtn('🔑 Mint PO Token', () => {
      if (bridge.mintPoTokenAsync) {
        statusLine.textContent = 'Minting fresh BotGuard PO Token on-device…';
        bridge.mintPoTokenAsync();
      }
    });

    const btnPreferSeal = makeBtn('🦭 Seal yt-dlp Primary', () => {
      const rv = readSettings();
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('preferYtDlpEngine', String(!rv.preferYtDlpEngine));
        refreshStatus();
      }
    });

    const btnSponsor = makeBtn('⏭ SponsorBlock', () => {
      const rv = readSettings();
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('sponsorBlockEnabled', String(!(rv.sponsorBlockEnabled !== false)));
        refreshStatus();
      }
    });

    const btnSilence = makeBtn('🔇 Skip Silence', () => {
      const rv = readSettings();
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('skipSilenceEnabled', String(!rv.skipSilenceEnabled));
        refreshStatus();
      }
    });

    let sleepIdx = 0;
    const sleepSteps = [0, 15, 30, 45, 60];
    const btnSleep = makeBtn('🌙 Sleep: Off', () => {
      sleepIdx = (sleepIdx + 1) % sleepSteps.length;
      const mins = sleepSteps[sleepIdx];
      if (bridge.setSleepTimerMinutes) bridge.setSleepTimerMinutes(mins);
      btnSleep.textContent = mins > 0 ? `🌙 Sleep: ${mins}m` : '🌙 Sleep: Off';
      styleToggle(btnSleep, mins > 0);
    });

    const btnBoost = makeBtn('🔊 Boost +0dB', () => {
      const rv = readSettings();
      const nextDb = ((rv.loudnessBoostDb || 0) + 3) % 12;
      const clamped = nextDb > 9 ? 0 : nextDb;
      if (bridge.setReVancedOption) {
        bridge.setReVancedOption('loudnessBoostDb', String(clamped));
        refreshStatus();
      }
    });

    row1.appendChild(btnMint);
    row1.appendChild(btnPreferSeal);
    row1.appendChild(btnSponsor);
    row2.appendChild(btnSilence);
    row2.appendChild(btnSleep);
    row2.appendChild(btnBoost);

    host.appendChild(card);
    window.onPoTokenUpdated = () => refreshStatus();
    refreshStatus();
    setInterval(refreshStatus, 6000);
  }

  const boot = () => {
    initSakuroStatsHud();
    wireMiniPlayerProgressRail();
    wireShortcuts();
    mountSealAndReVancedCard();
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
