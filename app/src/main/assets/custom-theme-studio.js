/* TigerBeats Studio — Custom Theme Studio Runtime Bridge
 * Applies user-customized colors, glass depth, blur, glow, corners, gradient angle,
 * and bundled font choices on top of ANY of the 5 preserved original base architectures.
 */
(function() {
  'use strict';

  var STORAGE_KEY = 'tigerbeats_custom_theme_json';
  var activeCustom = null;

  function hexToRgbTuple(hex, fallback) {
    if (!hex || typeof hex !== 'string') return fallback;
    var clean = hex.trim().replace(/^#/, '');
    if (!/^[0-9a-fA-F]{6}$/.test(clean)) return fallback;
    var n = parseInt(clean, 16);
    return ((n >> 16) & 255) + ', ' + ((n >> 8) & 255) + ', ' + (n & 255);
  }

  function luminance(hex) {
    var clean = (hex || '').replace(/^#/, '');
    if (!/^[0-9a-fA-F]{6}$/.test(clean)) return 0.5;
    var n = parseInt(clean, 16);
    var r = ((n >> 16) & 255) / 255;
    var g = ((n >> 8) & 255) / 255;
    var b = (n & 255) / 255;
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  }

  function safeParse(raw) {
    if (!raw || typeof raw !== 'string') return null;
    try {
      var obj = JSON.parse(raw);
      return (obj && typeof obj === 'object' && obj.primaryAccent) ? obj : null;
    } catch (_) {
      return null;
    }
  }

  var SCOPE_CLASSES = [
    'tbc-scope-deck', 'tbc-scope-controls', 'tbc-scope-nav',
    'tbc-scope-modals', 'tbc-scope-library', 'tbc-scope-lyrics', 'tbc-scope-font'
  ];

  var MANAGED_VARS = [
    '--tbc-primary', '--tbc-primary-rgb', '--tbc-secondary', '--tbc-secondary-rgb',
    '--tbc-tertiary', '--tbc-tertiary-rgb', '--tbc-bg0', '--tbc-bg1',
    '--tbc-surface-rgb', '--tbc-glass-alpha', '--tbc-blur', '--tbc-glow',
    '--tbc-radius', '--tbc-border-w', '--tbc-text-scale', '--tbc-angle',
    '--tbc-border-alpha', '--tbc-text', '--tbc-subtext', '--tbc-on-accent', '--tbc-font',
    '--tb-accent', '--tb-accent-rgb', '--tb-accent-2', '--tb-accent-2-rgb', '--tb-accent-3',
    '--tb-play-bg', '--tb-play-text', '--tb-slider-grad', '--tb-text', '--tb-text-muted'
  ];

  function clearCustomState(root) {
    activeCustom = null;
    root.classList.remove('tb-custom-theme-active', 'tb-custom-no-aurora');
    SCOPE_CLASSES.forEach(function(cls) { root.classList.remove(cls); });
    MANAGED_VARS.forEach(function(v) { root.style.removeProperty(v); });
    var badge = document.getElementById('tbCustomThemeBadge');
    if (badge) badge.style.display = 'none';
  }

  function applyVars(cfg) {
    var root = document.documentElement;
    if (!cfg || !cfg.enabled) {
      clearCustomState(root);
      return;
    }

    activeCustom = cfg;
    var base = cfg.basePresetId || 'obsidian-fury-armaco';
    root.classList.remove(
      'light-theme', 'armaco-gold-theme', 'armaco-violet-theme', 'armaco-winter-theme',
      'armaco-rose-theme', 'armaco-azure-theme', 'obsidian-fury-armaco', 'flare-tiger-theme'
    );
    if (cfg.isLight || base === 'light') root.classList.add('light-theme');
    else if (base === 'gold') root.classList.add('armaco-gold-theme');
    else if (base === 'violet') root.classList.add('armaco-violet-theme');
    else if (base === 'winter') root.classList.add('armaco-winter-theme');
    else if (base === 'obsidian-fury-armaco') root.classList.add('obsidian-fury-armaco');

    root.classList.add('tb-custom-theme-active');
    root.classList.toggle('tb-custom-no-aurora', cfg.auroraAnimation === false);
    root.classList.toggle('tbc-scope-deck', cfg.applyToDeck !== false);
    root.classList.toggle('tbc-scope-controls', cfg.applyToControls !== false);
    root.classList.toggle('tbc-scope-nav', cfg.applyToNav !== false);
    root.classList.toggle('tbc-scope-modals', cfg.applyToModals !== false);
    root.classList.toggle('tbc-scope-library', cfg.applyToLibrary !== false);
    root.classList.toggle('tbc-scope-lyrics', cfg.applyToLyrics !== false);
    root.classList.toggle('tbc-scope-font', cfg.applyToTypography !== false);

    var tertiary = cfg.tertiaryAccent || '#FDE68A';
    var pRgb = hexToRgbTuple(cfg.primaryAccent, '0, 242, 254');
    var sRgb = hexToRgbTuple(cfg.secondaryAccent, '168, 85, 247');
    var tRgb = hexToRgbTuple(tertiary, '253, 230, 138');
    var surfRgb = hexToRgbTuple(cfg.surfaceTint, cfg.isLight ? '255, 255, 255' : '16, 30, 58');
    var textCol = cfg.isLight ? '#18181B' : '#F8FAFC';
    var subCol = cfg.isLight ? '#475569' : '#CBD5E1';
    var onAccent = luminance(cfg.primaryAccent) > 0.50 ? '#0B0F19' : '#FFFFFF';
    var glow = typeof cfg.glowIntensity === 'number' ? Math.max(0, Math.min(1.5, cfg.glowIntensity)) : 0.9;
    var glass = typeof cfg.glassOpacity === 'number' ? Math.max(0.18, Math.min(0.95, cfg.glassOpacity)) : 0.72;
    var blur = typeof cfg.blurIntensity === 'number' ? Math.max(0, Math.min(32, cfg.blurIntensity)) : 18;
    var radius = typeof cfg.cornerRadiusPx === 'number' ? Math.max(8, Math.min(32, cfg.cornerRadiusPx)) : 20;
    var borderW = typeof cfg.borderWidthPx === 'number' ? Math.max(0.5, Math.min(2.5, cfg.borderWidthPx)) : 1;
    var textScale = typeof cfg.textScale === 'number' ? Math.max(0.90, Math.min(1.12, cfg.textScale)) : 1;
    var angle = typeof cfg.gradientAngle === 'number' ? cfg.gradientAngle : 135;
    var triGrad = 'linear-gradient(135deg, ' + cfg.primaryAccent + ' 0%, ' + cfg.secondaryAccent + ' 56%, ' + tertiary + ' 100%)';

    root.style.setProperty('--tbc-primary', cfg.primaryAccent);
    root.style.setProperty('--tbc-primary-rgb', pRgb);
    root.style.setProperty('--tbc-secondary', cfg.secondaryAccent);
    root.style.setProperty('--tbc-secondary-rgb', sRgb);
    root.style.setProperty('--tbc-tertiary', tertiary);
    root.style.setProperty('--tbc-tertiary-rgb', tRgb);
    root.style.setProperty('--tbc-bg0', cfg.bgStart || '#0A1429');
    root.style.setProperty('--tbc-bg1', cfg.bgEnd || '#03060E');
    root.style.setProperty('--tbc-surface-rgb', surfRgb);
    root.style.setProperty('--tbc-glass-alpha', String(glass));
    root.style.setProperty('--tbc-blur', blur + 'px');
    root.style.setProperty('--tbc-glow', String(glow));
    root.style.setProperty('--tbc-radius', radius + 'px');
    root.style.setProperty('--tbc-border-w', borderW + 'px');
    root.style.setProperty('--tbc-text-scale', String(textScale));
    root.style.setProperty('--tbc-angle', angle + 'deg');
    root.style.setProperty('--tbc-border-alpha', cfg.borderGlow === false ? '0.16' : String(Math.min(0.88, 0.34 + glow * 0.25)));
    root.style.setProperty('--tbc-text', textCol);
    root.style.setProperty('--tbc-subtext', subCol);
    root.style.setProperty('--tbc-on-accent', onAccent);
    if (cfg.fontCssFamily) root.style.setProperty('--tbc-font', cfg.fontCssFamily);

    // Bridge core --tb-* variables so theme-aware components inherit custom colors app-wide
    root.style.setProperty('--tb-accent', cfg.primaryAccent);
    root.style.setProperty('--tb-accent-rgb', pRgb);
    root.style.setProperty('--tb-accent-2', cfg.secondaryAccent);
    root.style.setProperty('--tb-accent-2-rgb', sRgb);
    root.style.setProperty('--tb-accent-3', tertiary);
    root.style.setProperty('--tb-play-bg', triGrad);
    root.style.setProperty('--tb-play-text', onAccent);
    root.style.setProperty('--tb-slider-grad', 'linear-gradient(90deg, ' + cfg.primaryAccent + ' 0%, ' + cfg.secondaryAccent + ' 54%, ' + tertiary + ' 100%)');
    root.style.setProperty('--tb-text', textCol);
    root.style.setProperty('--tb-text-muted', subCol);

    var nameEl = document.getElementById('tbCustomThemeName');
    if (nameEl) nameEl.textContent = 'Custom: ' + (cfg.name || 'My Signature');
    var badge = document.getElementById('tbCustomThemeBadge');
    if (badge) badge.style.display = 'flex';

    window._v01CachedThemeKey = '';
    try {
      if (typeof window.syncTonearmThemeColors === 'function' && typeof window.getArmacoThemePalette === 'function') {
        window.syncTonearmThemeColors(window.getArmacoThemePalette(base));
      }
      if (typeof window.drawV01RotatingDisc === 'function') window.drawV01RotatingDisc();
    } catch (_) {}
  }

  // Wrap getArmacoThemePalette so canvas vinyl disc, tonearm LEDs, and waveform visualizer match custom theme
  var origGetPalette = window.getArmacoThemePalette;
  if (typeof origGetPalette === 'function' && !origGetPalette._tbCustomWrapped) {
    var wrapped = function(themeKey) {
      var base = origGetPalette.call(this, themeKey);
      if (!activeCustom || !activeCustom.enabled) return base;
      var tertiary = activeCustom.tertiaryAccent || '#FDE68A';
      var pRgb = hexToRgbTuple(activeCustom.primaryAccent, '0, 242, 254');
      var sRgb = hexToRgbTuple(activeCustom.secondaryAccent, '168, 85, 247');
      return Object.assign({}, base, {
        key: 'custom_' + (activeCustom.basePresetId || base.key),
        label: activeCustom.name || 'Custom Studio',
        isLight: !!activeCustom.isLight,
        primary: activeCustom.primaryAccent,
        secondary: activeCustom.secondaryAccent,
        tertiary: tertiary,
        highlightBlue: activeCustom.primaryAccent,
        highlightRose: activeCustom.secondaryAccent,
        wave0: activeCustom.primaryAccent,
        wave1: activeCustom.secondaryAccent,
        wave2: tertiary,
        glow0: 'rgba(' + pRgb + ', 0.38)',
        glow1: 'rgba(' + sRgb + ', 0.28)',
        armMid: activeCustom.secondaryAccent,
        disc0: activeCustom.surfaceTint || base.disc0,
        disc1: activeCustom.bgEnd || base.disc1,
        needle: activeCustom.isLight ? activeCustom.primaryAccent : '#FFFFFF'
      });
    };
    wrapped._tbCustomWrapped = true;
    window.getArmacoThemePalette = wrapped;
  }

  // Wrap applyStudioTheme so tapping any of the 6 pure original presets clears the custom override cleanly
  var origApply = window.applyStudioTheme;
  if (typeof origApply === 'function' && !origApply._tbCustomWrapped) {
    var wrappedApply = function(theme, persist) {
      if (persist) {
        clearCustomState(document.documentElement);
        try { localStorage.removeItem(STORAGE_KEY); } catch (_) {}
        try {
          if (window.AndroidBridge && typeof window.AndroidBridge.clearCustomThemeConfig === 'function') {
            window.AndroidBridge.clearCustomThemeConfig();
          }
        } catch (_) {}
      }
      return origApply.call(this, theme, persist);
    };
    wrappedApply._tbCustomWrapped = true;
    window.applyStudioTheme = wrappedApply;
  }

  window.applyCustomStudioTheme = function(rawJsonOrObj) {
    var cfg = (typeof rawJsonOrObj === 'string') ? safeParse(rawJsonOrObj) : rawJsonOrObj;
    if (!cfg || !cfg.enabled) {
      applyVars(null);
      try { localStorage.removeItem(STORAGE_KEY); } catch (_) {}
      return;
    }
    try { localStorage.setItem(STORAGE_KEY, JSON.stringify(cfg)); } catch (_) {}
    applyVars(cfg);
  };

  window.clearCustomStudioTheme = function() {
    applyVars(null);
    try { localStorage.removeItem(STORAGE_KEY); } catch (_) {}
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.clearCustomThemeConfig === 'function') {
        window.AndroidBridge.clearCustomThemeConfig();
      }
    } catch (_) {}
    if (typeof origApply === 'function') {
      try {
        var base = localStorage.getItem('tigerbeats_studio_theme') || 'obsidian-fury-armaco';
        origApply(base, false);
      } catch (_) {}
    }
  };

  window.openNativeThemeStudio = function() {
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.openThemeStudio === 'function') {
        window.AndroidBridge.openThemeStudio();
      }
    } catch (_) {}
  };

  function bindUiControls() {
    if (document._tbCustomThemeDelegated) return;
    document._tbCustomThemeDelegated = true;
    document.addEventListener('click', function(ev) {
      var target = ev.target && ev.target.closest ? ev.target.closest('#btnOpenThemeStudio, #btnResetCustomTheme') : null;
      if (!target) return;
      ev.preventDefault();
      if (target.id === 'btnOpenThemeStudio') {
        window.openNativeThemeStudio();
      } else if (target.id === 'btnResetCustomTheme') {
        window.clearCustomStudioTheme();
        try {
          if (typeof toast === 'function') toast('Original theme restored');
        } catch (_) {}
      }
    });
  }

  function boot() {
    bindUiControls();
    var raw = null;
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.getCustomThemeConfigJson === 'function') {
        raw = window.AndroidBridge.getCustomThemeConfigJson();
      }
    } catch (_) {}
    if (!raw) {
      try { raw = localStorage.getItem(STORAGE_KEY); } catch (_) {}
    }
    var cfg = safeParse(raw);
    if (cfg && cfg.enabled) applyVars(cfg);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
