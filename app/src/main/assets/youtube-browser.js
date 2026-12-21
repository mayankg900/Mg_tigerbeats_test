(() => {
  'use strict';

  const watchHosts = new Set(['youtube.com', 'www.youtube.com', 'm.youtube.com', 'music.youtube.com']);
  const embedHosts = new Set(['youtube-nocookie.com', 'www.youtube-nocookie.com']);
  const shortHosts = new Set(['youtu.be', 'www.youtu.be']);
  const idPattern = /^[A-Za-z0-9_-]{11}$/;

  function classify(value) {
    const text = value.trim();
    if (!text) return { kind: 'empty' };
    const bareDomain = /^[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}(?=[:/?#]|$)/i.test(text);
    if (!bareDomain && !/^(?:https?:|[a-z][\w+.-]*:\/\/|\/\/)/i.test(text)) {
      return { kind: 'search', text };
    }

    let url;
    try {
      url = new URL(bareDomain ? 'https://' + text
        : text.startsWith('//') ? 'https:' + text : text);
    } catch (_) {
      return { kind: 'invalid' };
    }
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || url.port) {
      return { kind: 'invalid' };
    }
    const host = url.hostname;
    const path = url.pathname.split('/').filter(Boolean);
    const allowed = watchHosts.has(host) || embedHosts.has(host) || shortHosts.has(host);
    if (!allowed) return { kind: 'invalid' };

    let id;
    if (shortHosts.has(host) && path.length === 1) id = path[0];
    if (watchHosts.has(host) && url.pathname === '/watch') id = url.searchParams.get('v');
    if ((watchHosts.has(host) && ['shorts', 'live', 'embed'].includes(path[0])
      || embedHosts.has(host) && path[0] === 'embed') && path.length === 2) id = path[1];

    if (!idPattern.test(id || '')) return { kind: 'unsupported' };
    return { kind: 'video', id };
  }

  let ui;
  function resetPreview() {
    if (!ui) return;
    ui.viewport.replaceChildren();
    ui.player.hidden = true;
  }

  function resetResult() {
    resetPreview();
    ui.watch.hidden = true;
    ui.watch.removeAttribute('href');
  }

  function updateAction() {
    ui.submit.textContent = classify(ui.input.value).kind === 'search' ? 'Search YouTube' : 'Preview video';
    ui.clear.disabled = !ui.input.value;
  }

  function showResult(value) {
    resetResult();
    const result = classify(value);
    if (result.kind === 'search') {
      const search = new URL('https://www.youtube.com/results');
      search.searchParams.set('search_query', result.text);
      ui.watch.href = search.href;
      ui.watch.textContent = 'Open search on YouTube ↗';
      ui.watch.hidden = false;
      ui.status.textContent = 'Search opens on YouTube. Copy a video link from the results to preview it here.';
      window.open(search.href, '_blank', 'noopener,noreferrer');
      return;
    }

    if (result.kind !== 'video') {
      ui.status.textContent = result.kind === 'unsupported'
        ? 'Use a single video link. Channel and playlist pages cannot be previewed here.'
        : result.kind === 'empty' ? 'Enter a video link or a search term.'
        : 'Enter a YouTube video link or search by title.';
      return;
    }

    ui.watch.href = 'https://www.youtube.com/watch?v=' + result.id;
    ui.watch.textContent = 'Watch on YouTube ↗';
    ui.watch.hidden = false;
    if(window.AndroidBridge?.previewVideo){
      window.AndroidBridge.previewVideo(result.id);
      ui.status.textContent='Preview opened. You can also watch on YouTube.';
      return;
    }
    const frame = document.createElement('iframe');
    frame.title = 'YouTube video preview';
    frame.referrerPolicy = 'strict-origin-when-cross-origin';
    frame.allow = 'encrypted-media; picture-in-picture; fullscreen';
    frame.allowFullscreen = true;
    frame.src = 'https://www.youtube-nocookie.com/embed/' + result.id;
    ui.viewport.append(frame);
    ui.player.hidden = false;
    ui.status.textContent = 'Press play to watch here. If the video won’t play in an embed, use Watch on YouTube.';
  }

  window.TigerBeatsYouTube = {
    mount({ openHub, openAudioFile, localTools }) {
      const hub = document.getElementById('ytWebHub');
      if (!hub || ui) return;
      const get = id => document.getElementById(id);
      ui = {
        input: get('ytWebInput'), submit: get('ytWebSubmit'), clear: get('ytWebClear'),
        status: get('ytWebStatus'), watch: get('ytWebWatch'), player: get('ytWebPlayer'),
        viewport: get('ytWebViewport')
      };
      hub.hidden = false;
      if (localTools) {
        const toolsHost = get('ytWebTools');
        if (toolsHost) toolsHost.append(localTools);
        const toolsHeading = localTools.querySelector('[data-yt-tools-heading]');
        if (toolsHeading) toolsHeading.textContent = 'Tools for the currently loaded audio file';
        localTools.querySelectorAll('[data-yt-tools-legacy]').forEach(el => { el.hidden = true; });
        const setTxt = (id, txt) => { const el = get(id); if (el) el.textContent = txt; };
        setTxt('v01LocalMp3Title', 'Normalize and export MP3');
        setTxt('btnV01Mp3ToMp3', 'Export MP3');
        setTxt('v01VisualizerTitle', 'Visualizer clip · 720p or 1080p');
        setTxt('btnV01Mp3ToMp4', 'Render clip');
        get('v01Mp4Res')?.setAttribute('aria-label', 'Visualizer resolution');
        get('v01Mp3Bitrate')?.setAttribute('aria-label', 'MP3 bitrate');
        const localStatus = get('v01YtStatusBanner');
        if (localStatus) {
          localStatus.textContent = 'Open an audio file or use the current Studio track.';
          localStatus.setAttribute('role', 'status');
          if (toolsHost) toolsHost.append(localStatus);
        }
        setTxt('v01GeminiInsightText', 'Applies a listening profile to the current track without analyzing or exporting it.');
      }
      get('ytWebOpenFile')?.addEventListener('click', openAudioFile);
      ui.input.addEventListener('input', () => {
        updateAction();
        resetResult();
        ui.status.textContent = 'Enter a video link or a search term.';
      });
      ui.clear.addEventListener('click', () => {
        ui.input.value = '';
        updateAction();
        resetResult();
        ui.status.textContent = 'Enter a video link or a search term.';
        ui.input.focus();
      });
      get('ytWebForm').addEventListener('submit', event => {
        event.preventDefault();
        showResult(ui.input.value);
      });
      get('ytWebClose').addEventListener('click', () => {
        resetPreview();
        ui.status.textContent = 'Preview closed. You can open it again or watch on YouTube.';
        ui.submit.focus();
      });
      addEventListener('pagehide', resetPreview);
      const params = new URLSearchParams(location.hash.slice(1));
      const initial = params.get('q') || params.get('u');
      if (initial) {
        ui.input.value = initial.slice(0, ui.input.maxLength);
        openHub();
      }
      updateAction();
    },
    openLink(value) {
      if (!ui || !['video', 'unsupported'].includes(classify(value).kind)) return false;
      ui.input.value = value;
      updateAction();
      showResult(value);
      return true;
    },
    leave() {
      if (ui && !ui.player.hidden) {
        resetPreview();
        ui.status.textContent = 'Preview closed when you left YouTube.';
      }
    }
  };
})();
