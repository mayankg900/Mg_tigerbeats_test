(() => {
  'use strict';

  // 1. Resilient ad-free YouTube stream resolver backed by MainActivity's 5-node Piped pool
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
          thumbnail: data.thumbnailUrl || '',
          bitrate: streams[0].bitrate || 0,
          mimeType: streams[0].mimeType || 'audio/mp4',
          proxiedUrl: 'https://appassets.androidplatform.net/__cors_proxy__?url=' + encodeURIComponent(streams[0].url)
        };
      } catch (_) {
        return null;
      }
    }
  };

  // 2. Sakuro-inspired toggleable Stats HUD & Adaptive Low-RAM Status Pill
  function initSakuroStatsHud() {
    const hud = document.createElement('div');
    hud.id = 'armacoStatsHud';
    hud.style.cssText = [
      'position:fixed', 'top:58px', 'right:12px', 'z-index:60', 'display:none',
      'background:rgba(7,9,14,0.84)', 'border:1px solid rgba(var(--liquid-rim),0.38)',
      'border-radius:10px', 'padding:8px 10px', 'font:11px/1.45 "JetBrains Mono",monospace',
      'color:#d4fffa', 'pointer-events:none', 'max-width:240px'
    ].join(';');
    document.body.appendChild(hud);

    window.toggleArmacoStatsHud = (force) => {
      const show = typeof force === 'boolean' ? force : hud.style.display === 'none';
      hud.style.display = show ? 'block' : 'none';
      if (show) updateHud();
    };

    function updateHud() {
      if (hud.style.display === 'none') return;
      const lowRam = document.documentElement.classList.contains('low-ram-guard') ||
        (window.AndroidBridge && window.AndroidBridge.isLowRamAudioDevice && window.AndroidBridge.isLowRamAudioDevice());
      const hp = (window.AndroidBridge && window.AndroidBridge.getConnectedHeadphoneType)
        ? window.AndroidBridge.getConnectedHeadphoneType() : 'web';
      const fps = document.getElementById('fpsLabel')?.textContent || '60fps';
      hud.textContent =
        `ENGINE : ARMaco V10
` +
        `OUTPUT : ${hp.toUpperCase()}
` +
        `RENDER : ${fps}
` +
        `ADAPT  : ${lowRam ? 'L1 Low-RAM Guard' : 'Full Liquid 3D'}`;
    }
    setInterval(updateHud, 1200);
  }

  // 3. Just Player-style long-press on Settings gear opens Stats HUD
  function wireShortcuts() {
    const gear = document.getElementById('btnSettingsPrimary');
    if (!gear) return;
    let pressTimer = null;
    gear.addEventListener('pointerdown', () => {
      pressTimer = setTimeout(() => {
        if (window.toggleArmacoStatsHud) window.toggleArmacoStatsHud();
      }, 650);
    });
    const cancel = () => { if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; } };
    gear.addEventListener('pointerup', cancel);
    gear.addEventListener('pointerleave', cancel);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => { initSakuroStatsHud(); wireShortcuts(); });
  } else {
    initSakuroStatsHud();
    wireShortcuts();
  }
})();
