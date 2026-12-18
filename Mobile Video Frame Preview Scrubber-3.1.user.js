// ==UserScript==
// @name         Mobile Video Frame Preview Scrubber
// @namespace    local
// @version      3.1
// @description  Captures VTT/JWPlayer storyboards, HLS m3u8 previews, or direct video frames on mobile drag.
// @match        *://*/*
// @run-at       document-start
// @grant        none
// ==/UserScript==

(function () {
    'use strict';

    try {
        Object.defineProperty(Navigator.prototype, 'maxTouchPoints', {
            get: () => 0,
            configurable: true
        });
    } catch (_) {}

    try {
        const origMatchMedia = window.matchMedia;
        if (typeof origMatchMedia === 'function') {
            window.matchMedia = function (query) {
                const res = origMatchMedia.call(this, query);
                const q = String(query || '').toLowerCase().replace(/\s+/g, '');
                const forceTrue =
                    q.includes('(hover:hover)') ||
                    q.includes('(any-hover:hover)') ||
                    q.includes('(pointer:fine)') ||
                    q.includes('(any-pointer:fine)');
                const forceFalse =
                    q.includes('(hover:none)') ||
                    q.includes('(pointer:coarse)');
                if (!forceTrue && !forceFalse) return res;

                const forced = Boolean(forceTrue);
                return new Proxy(res, {
                    get(target, prop) {
                        if (prop === 'matches') return forced;
                        const val = Reflect.get(target, prop);
                        return typeof val === 'function' ? val.bind(target) : val;
                    }
                });
            };
        }
    } catch (_) {}

    const origFetch = window.fetch.bind(window);
    let vttCues = [];
    let capturedM3u8 = '';
    let hasJw = false;
    const seenVttUrls = new Set();
    const spriteCache = new Map();

    function parseTime(str) {
        const parts = str.trim().replace(',', '.').split(':').map(Number);
        if (parts.some(Number.isNaN)) return NaN;
        if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
        if (parts.length === 2) return parts[0] * 60 + parts[1];
        if (parts.length === 1) return parts[0];
        return NaN;
    }

    function parseVttThumbnails(text, baseUrl) {
        if (!text || !text.includes('-->')) return;
        const lines = text.replace(/\r\n?/g, '\n').split('\n');
        const parsed = [];

        for (let i = 0; i < lines.length; i++) {
            const line = lines[i];
            if (!line.includes('-->')) continue;

            const [rawStart, rawEndRest] = line.split('-->');
            const start = parseTime(rawStart);
            const end = parseTime((rawEndRest || '').trim().split(/\s+/)[0]);
            if (!Number.isFinite(start) || !Number.isFinite(end)) continue;

            let payload = '';
            for (let j = i + 1; j < lines.length; j++) {
                const next = lines[j].trim();
                if (!next) {
                    i = j;
                    break;
                }
                if (!payload) payload = next;
                i = j;
            }
            if (!payload) continue;

            const isSprite = /#xywh=/i.test(payload);
            const isImg = /\.(jpe?g|png|webp|avif|gif)(\?|#|$)/i.test(payload);
            if (!isSprite && !isImg) continue;

            const [urlPart, hashPart = ''] = payload.split('#');
            let resolvedUrl;
            try {
                resolvedUrl = new URL(urlPart.trim(), baseUrl || location.href).href;
            } catch (_) {
                continue;
            }

            const xywhMatch = hashPart.match(/xywh=(?:pixel:)?(\d+),(\d+),(\d+),(\d+)/i);
            parsed.push({
                start,
                end,
                url: resolvedUrl,
                x: xywhMatch ? Number(xywhMatch[1]) : 0,
                y: xywhMatch ? Number(xywhMatch[2]) : 0,
                w: xywhMatch ? Number(xywhMatch[3]) : 0,
                h: xywhMatch ? Number(xywhMatch[4]) : 0
            });
        }

        if (parsed.length > 0) {
            vttCues = parsed.sort((a, b) => a.start - b.start);
        }
    }

    function fetchAndParseVtt(url) {
        if (!url || seenVttUrls.has(url)) return;
        seenVttUrls.add(url);
        origFetch(url)
            .then((r) => (r.ok ? r.text() : ''))
            .then((txt) => parseVttThumbnails(txt, url))
            .catch(() => {});
    }

    function inspectTextPayload(txt, url) {
        if (!txt || txt.length > 512000) return;
        const trimmed = txt.trimStart();
        if (trimmed.startsWith('#EXTM3U')) {
            if (!capturedM3u8 || txt.includes('#EXT-X-STREAM-INF')) {
                capturedM3u8 = url;
            }
            return;
        }
        if (txt.includes('-->')) {
            parseVttThumbnails(txt, url);
        }
        if (txt.includes('.vtt')) {
            const unescaped = txt.replace(/\\\//g, '/');
            const matches = unescaped.match(
                /(?:https?:)?\/\/[^"'\s<>\\]+\.vtt(?:\?[^"'\s<>\\]*)?|\/[^"'\s<>\\]+\.vtt(?:\?[^"'\s<>\\]*)?/gi
            );
            if (matches) {
                for (const m of matches) {
                    try {
                        fetchAndParseVtt(new URL(m, url || location.href).href);
                    } catch (_) {}
                }
            }
        }
    }

    function isInspectableResponse(url, ct, size) {
        if (size > 512000) return false;
        const c = (ct || '').toLowerCase();
        if (c.startsWith('video/') || c.startsWith('audio/') || c.startsWith('image/') || c.includes('javascript') || c.includes('octet-stream')) {
            return false;
        }
        return !/\.(ts|m4s|mp4|webm|js|css|woff2?|png|jpe?g|webp|gif)(\?|#|$)/i.test(url || '');
    }

    window.fetch = async function (...args) {
        const res = await origFetch(...args);
        try {
            const reqUrl = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || res.url;
            const finalUrl = res.url || reqUrl || '';
            const ct = res.headers.get('content-type') || '';
            const cl = Number(res.headers.get('content-length') || 0);
            if (res.ok && isInspectableResponse(finalUrl, ct, cl)) {
                res.clone().text().then((txt) => inspectTextPayload(txt, finalUrl)).catch(() => {});
            }
        } catch (_) {}
        return res;
    };

    const origXhrOpen = XMLHttpRequest.prototype.open;
    const origXhrSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url, ...rest) {
        this._tmUrl = typeof url === 'string' ? url : '';
        return origXhrOpen.call(this, method, url, ...rest);
    };
    XMLHttpRequest.prototype.send = function (...args) {
        this.addEventListener('load', function () {
            try {
                if (this.responseType && this.responseType !== 'text') return;
                const url = this.responseURL || this._tmUrl || '';
                const ct = this.getResponseHeader('content-type') || '';
                if (isInspectableResponse(url, ct, (this.responseText || '').length)) {
                    inspectTextPayload(this.responseText, url);
                }
            } catch (_) {}
        });
        return origXhrSend.apply(this, args);
    };

    function inspectJwPlayer() {
        try {
            if (typeof window.jwplayer !== 'function') return;
            hasJw = true;
            const p = window.jwplayer();
            if (!p) return;
            const items = [];
            if (typeof p.getPlaylist === 'function') {
                const pl = p.getPlaylist();
                if (Array.isArray(pl)) items.push(...pl);
            }
            if (typeof p.getPlaylistItem === 'function') {
                const cur = p.getPlaylistItem();
                if (cur) items.push(cur);
            }
            for (const item of items) {
                if (!item) continue;
                if (Array.isArray(item.tracks)) {
                    for (const t of item.tracks) {
                        if (t && t.file && (t.kind === 'thumbnails' || /\.vtt/i.test(t.file))) {
                            fetchAndParseVtt(new URL(t.file, location.href).href);
                        }
                    }
                }
                if (item.file && /\.m3u8/i.test(item.file) && !capturedM3u8) {
                    capturedM3u8 = new URL(item.file, location.href).href;
                }
            }
        } catch (_) {}
    }

    function findCue(sec) {
        if (!vttCues.length) return null;
        let lo = 0;
        let hi = vttCues.length - 1;
        while (lo <= hi) {
            const mid = (lo + hi) >> 1;
            const c = vttCues[mid];
            if (sec >= c.start && sec <= c.end) return c;
            if (sec < c.start) hi = mid - 1;
            else lo = mid + 1;
        }
        return vttCues[Math.max(0, Math.min(vttCues.length - 1, lo))];
    }

    function getSpriteEntry(url, onReady) {
        let entry = spriteCache.get(url);
        if (!entry) {
            const img = new Image();
            entry = { img, loaded: false, failed: false, width: 0, height: 0 };
            spriteCache.set(url, entry);
            img.onload = () => {
                entry.loaded = true;
                entry.width = img.naturalWidth;
                entry.height = img.naturalHeight;
                onReady();
            };
            img.onerror = () => {
                entry.failed = true;
                onReady();
            };
            img.src = url;
        }
        return entry;
    }

    function formatTime(sec) {
        if (!Number.isFinite(sec) || sec < 0) return '0:00';
        const s = Math.floor(sec % 60);
        const m = Math.floor((sec / 60) % 60);
        const h = Math.floor(sec / 3600);
        const mm = h > 0 ? String(m).padStart(2, '0') : String(m);
        return h > 0 ? `${h}:${mm}:${String(s).padStart(2, '0')}` : `${mm}:${String(s).padStart(2, '0')}`;
    }

    const SEEKBAR_SELECTORS = [
        '[role="slider"]',
        'input[type="range"]',
        '[class*="progress" i]',
        '[class*="seek" i]',
        '[class*="slider" i]',
        '[class*="timeline" i]',
        '[class*="scrub" i]'
    ].join(',');

    function emitHover(el, mouseType, pointerType, touch) {
        const opts = {
            bubbles: true,
            cancelable: true,
            view: window,
            clientX: touch.clientX,
            clientY: touch.clientY
        };
        el.dispatchEvent(new MouseEvent(mouseType, opts));
        if (typeof PointerEvent === 'function') {
            el.dispatchEvent(new PointerEvent(pointerType, {
                ...opts,
                pointerType: 'mouse',
                isPrimary: true
            }));
        }
    }

    function hookSeekbar(bar) {
        if (bar.dataset.tmTouchHover || bar.dataset.tmOwnBar) return;
        const rect = bar.getBoundingClientRect();
        if (rect.width < 80 || rect.height > 60) return;
        bar.dataset.tmTouchHover = '1';

        bar.addEventListener('touchstart', (e) => {
            if (e.touches[0]) emitHover(bar, 'mouseenter', 'pointerenter', e.touches[0]);
        }, { passive: true });
        bar.addEventListener('touchmove', (e) => {
            if (e.touches[0]) emitHover(bar, 'mousemove', 'pointermove', e.touches[0]);
        }, { passive: true });
        const leave = () => {
            bar.dispatchEvent(new MouseEvent('mouseleave', { bubbles: true }));
            if (typeof PointerEvent === 'function') {
                bar.dispatchEvent(new PointerEvent('pointerleave', { bubbles: true, pointerType: 'mouse' }));
            }
        };
        bar.addEventListener('touchend', leave, { passive: true });
        bar.addEventListener('touchcancel', leave, { passive: true });
    }

    function hookVideo(video) {
        if (video.dataset.tmPreviewBox) return;
        video.dataset.tmPreviewBox = '1';

        const parent = video.parentElement;
        if (!parent) return;
        if (getComputedStyle(parent).position === 'static') {
            parent.style.position = 'relative';
        }

        const bar = document.createElement('div');
        bar.dataset.tmOwnBar = '1';
        Object.assign(bar.style, {
            position: 'absolute',
            top: '0',
            left: '0',
            right: '0',
            height: '24px',
            zIndex: '2147483646',
            touchAction: 'none',
            background: 'linear-gradient(to bottom, rgba(0,0,0,0.45), transparent)'
        });

        const fill = document.createElement('div');
        Object.assign(fill.style, {
            height: '4px',
            width: '0%',
            background: '#ff4757',
            pointerEvents: 'none'
        });
        bar.appendChild(fill);

        const popup = document.createElement('div');
        Object.assign(popup.style, {
            position: 'absolute',
            top: '28px',
            width: '160px',
            height: '90px',
            transform: 'translateX(-50%)',
            backgroundColor: '#111',
            backgroundRepeat: 'no-repeat',
            border: '2px solid rgba(255,255,255,0.85)',
            borderRadius: '6px',
            boxShadow: '0 6px 18px rgba(0,0,0,0.65)',
            overflow: 'hidden',
            display: 'none',
            pointerEvents: 'none',
            zIndex: '2147483647'
        });

        const status = document.createElement('div');
        Object.assign(status.style, {
            position: 'absolute',
            inset: '0',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: '6px',
            textAlign: 'center',
            color: '#ccc',
            font: '500 11px/1.3 sans-serif'
        });
        popup.appendChild(status);

        const label = document.createElement('div');
        Object.assign(label.style, {
            position: 'absolute',
            left: '0',
            right: '0',
            bottom: '0',
            padding: '2px 4px',
            textAlign: 'center',
            background: 'rgba(0,0,0,0.75)',
            color: '#fff',
            font: '600 11px/1.3 sans-serif'
        });
        popup.appendChild(label);
        bar.appendChild(popup);
        parent.appendChild(bar);

        let previewVideo = null;
        let previewHls = null;
        let previewBroken = false;
        let lastSeekAt = 0;
        let pendingTarget = 0;
        let cancelled = false;

        function createPreviewElement() {
            if (previewVideo) return previewVideo;
            previewVideo = document.createElement('video');
            previewVideo.muted = true;
            previewVideo.playsInline = true;
            previewVideo.preload = 'auto';
            Object.assign(previewVideo.style, {
                width: '100%',
                height: '100%',
                objectFit: 'contain',
                display: 'block'
            });
            previewVideo.addEventListener('error', () => {
                previewBroken = true;
                previewVideo.style.display = 'none';
                status.textContent = 'Frame preview blocked by host';
                status.style.display = 'flex';
            });
            popup.insertBefore(previewVideo, label);
            return previewVideo;
        }

        function renderVttFrame(target) {
            const cue = findCue(target);
            if (!cue) return false;

            const entry = getSpriteEntry(cue.url, () => {
                if (popup.style.display === 'block') renderVttFrame(pendingTarget);
            });
            if (entry.failed) return false;
            if (!entry.loaded) {
                status.textContent = 'Loading sprite...';
                status.style.display = 'flex';
                return true;
            }

            status.style.display = 'none';
            if (previewVideo) previewVideo.style.display = 'none';
            popup.style.backgroundImage = `url("${cue.url}")`;

            if (cue.w > 0 && cue.h > 0) {
                const scale = 160 / cue.w;
                popup.style.height = `${Math.round(cue.h * scale)}px`;
                popup.style.backgroundSize = `${entry.width * scale}px ${entry.height * scale}px`;
                popup.style.backgroundPosition = `${-cue.x * scale}px ${-cue.y * scale}px`;
            } else {
                popup.style.height = '90px';
                popup.style.backgroundSize = 'cover';
                popup.style.backgroundPosition = 'center';
            }
            return true;
        }

        function renderHlsOrDirect(target) {
            const src = video.currentSrc || video.src;
            const hasHls = typeof window.Hls === 'function' && window.Hls.isSupported();

            if (src && !src.startsWith('blob:')) {
                if (previewBroken) return;
                const pv = createPreviewElement();
                if (pv.src !== src) {
                    previewBroken = false;
                    pv.src = src;
                }
                pv.style.display = 'block';
                popup.style.backgroundImage = 'none';
                status.style.display = 'none';

                const now = Date.now();
                if (!cancelled && now - lastSeekAt >= 180) {
                    lastSeekAt = now;
                    try { pv.currentTime = target; } catch (_) {}
                }
                return;
            }

            if (hasHls && capturedM3u8 && !previewBroken) {
                const pv = createPreviewElement();
                if (!previewHls) {
                    previewHls = new window.Hls({
                        autoStartLoad: false,
                        startLevel: 0,
                        capLevelToPlayerSize: true,
                        maxBufferLength: 2,
                        maxMaxBufferLength: 4
                    });
                    previewHls.on(window.Hls.Events.ERROR, (_, data) => {
                        if (data && data.fatal) previewBroken = true;
                    });
                    previewHls.loadSource(capturedM3u8);
                    previewHls.attachMedia(pv);
                }
                pv.style.display = 'block';
                popup.style.backgroundImage = 'none';
                status.style.display = 'none';

                const now = Date.now();
                if (!cancelled && now - lastSeekAt >= 400) {
                    lastSeekAt = now;
                    try {
                        previewHls.startLoad(target);
                        pv.currentTime = target;
                    } catch (_) {}
                }
                return;
            }

            popup.style.backgroundImage = 'none';
            popup.style.height = '90px';
            status.textContent = `No VTT | jw:${hasJw ? 1 : 0} hls:${hasHls ? 1 : 0} m3u8:${capturedM3u8 ? 1 : 0} vtt:${seenVttUrls.size}`;
            status.style.display = 'flex';
        }

        function updatePreview(touch) {
            if (!Number.isFinite(video.duration) || video.duration <= 5) return;
            const rect = bar.getBoundingClientRect();
            if (rect.width < 120) return;

            inspectJwPlayer();
            cancelled = touch.clientY - rect.bottom > 85;
            const ratio = Math.max(0, Math.min(1, (touch.clientX - rect.left) / rect.width));
            pendingTarget = ratio * video.duration;

            const halfW = 82;
            const x = Math.max(halfW, Math.min(rect.width - halfW, touch.clientX - rect.left));
            popup.style.left = `${x}px`;
            popup.style.display = 'block';
            label.textContent = cancelled
                ? 'Release to cancel'
                : `${formatTime(pendingTarget)} / ${formatTime(video.duration)}`;

            if (!renderVttFrame(pendingTarget)) {
                renderHlsOrDirect(pendingTarget);
            }
        }

        bar.addEventListener('touchstart', (e) => {
            if (e.touches[0]) updatePreview(e.touches[0]);
        }, { passive: true });
        bar.addEventListener('touchmove', (e) => {
            if (e.touches[0]) updatePreview(e.touches[0]);
        }, { passive: true });

        const finish = (apply) => {
            popup.style.display = 'none';
            if (previewHls) {
                try { previewHls.stopLoad(); } catch (_) {}
            }
            if (apply && !cancelled && Number.isFinite(video.duration) && video.duration > 5) {
                video.currentTime = pendingTarget;
            }
            cancelled = false;
        };
        bar.addEventListener('touchend', () => finish(true), { passive: true });
        bar.addEventListener('touchcancel', () => finish(false), { passive: true });

        video.addEventListener('timeupdate', () => {
            if (video.duration > 0) {
                fill.style.width = `${(video.currentTime / video.duration) * 100}%`;
            }
        });
    }

    function scan() {
        inspectJwPlayer();
        document.querySelectorAll('track').forEach((tr) => {
            if (tr.src) fetchAndParseVtt(tr.src);
        });
        document.querySelectorAll('script:not([src])').forEach((s) => {
            if (!s.dataset.tmScanned && s.textContent && s.textContent.includes('.vtt')) {
                s.dataset.tmScanned = '1';
                inspectTextPayload(s.textContent, location.href);
            }
        });
        document.querySelectorAll('video').forEach(hookVideo);
        document.querySelectorAll(SEEKBAR_SELECTORS).forEach(hookSeekbar);
    }

    function init() {
        if (!document.documentElement) return;
        scan();
        new MutationObserver(scan).observe(document.documentElement, {
            childList: true,
            subtree: true
        });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init, { once: true });
    } else {
        init();
    }// ==UserScript==
// @name         Mobile Video Frame Preview Scrubber
// @namespace    local
// @version      3.1
// @description  Captures VTT/JWPlayer storyboards, HLS m3u8 previews, or direct video frames on mobile drag.
// @match        *://*/*
// @run-at       document-start
// @grant        none
// ==/UserScript==

(function () {
    'use strict';

    try {
        Object.defineProperty(Navigator.prototype, 'maxTouchPoints', {
            get: () => 0,
            configurable: true
        });
    } catch (_) {}

    try {
        const origMatchMedia = window.matchMedia;
        if (typeof origMatchMedia === 'function') {
            window.matchMedia = function (query) {
                const res = origMatchMedia.call(this, query);
                const q = String(query || '').toLowerCase().replace(/\s+/g, '');
                const forceTrue =
                    q.includes('(hover:hover)') ||
                    q.includes('(any-hover:hover)') ||
                    q.includes('(pointer:fine)') ||
                    q.includes('(any-pointer:fine)');
                const forceFalse =
                    q.includes('(hover:none)') ||
                    q.includes('(pointer:coarse)');
                if (!forceTrue && !forceFalse) return res;

                const forced = Boolean(forceTrue);
                return new Proxy(res, {
                    get(target, prop) {
                        if (prop === 'matches') return forced;
                        const val = Reflect.get(target, prop);
                        return typeof val === 'function' ? val.bind(target) : val;
                    }
                });
            };
        }
    } catch (_) {}

    const origFetch = window.fetch.bind(window);
    let vttCues = [];
    let capturedM3u8 = '';
    let hasJw = false;
    const seenVttUrls = new Set();
    const spriteCache = new Map();

    function parseTime(str) {
        const parts = str.trim().replace(',', '.').split(':').map(Number);
        if (parts.some(Number.isNaN)) return NaN;
        if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
        if (parts.length === 2) return parts[0] * 60 + parts[1];
        if (parts.length === 1) return parts[0];
        return NaN;
    }

    function parseVttThumbnails(text, baseUrl) {
        if (!text || !text.includes('-->')) return;
        const lines = text.replace(/\r\n?/g, '\n').split('\n');
        const parsed = [];

        for (let i = 0; i < lines.length; i++) {
            const line = lines[i];
            if (!line.includes('-->')) continue;

            const [rawStart, rawEndRest] = line.split('-->');
            const start = parseTime(rawStart);
            const end = parseTime((rawEndRest || '').trim().split(/\s+/)[0]);
            if (!Number.isFinite(start) || !Number.isFinite(end)) continue;

            let payload = '';
            for (let j = i + 1; j < lines.length; j++) {
                const next = lines[j].trim();
                if (!next) {
                    i = j;
                    break;
                }
                if (!payload) payload = next;
                i = j;
            }
            if (!payload) continue;

            const isSprite = /#xywh=/i.test(payload);
            const isImg = /\.(jpe?g|png|webp|avif|gif)(\?|#|$)/i.test(payload);
            if (!isSprite && !isImg) continue;

            const [urlPart, hashPart = ''] = payload.split('#');
            let resolvedUrl;
            try {
                resolvedUrl = new URL(urlPart.trim(), baseUrl || location.href).href;
            } catch (_) {
                continue;
            }

            const xywhMatch = hashPart.match(/xywh=(?:pixel:)?(\d+),(\d+),(\d+),(\d+)/i);
            parsed.push({
                start,
                end,
                url: resolvedUrl,
                x: xywhMatch ? Number(xywhMatch[1]) : 0,
                y: xywhMatch ? Number(xywhMatch[2]) : 0,
                w: xywhMatch ? Number(xywhMatch[3]) : 0,
                h: xywhMatch ? Number(xywhMatch[4]) : 0
            });
        }

        if (parsed.length > 0) {
            vttCues = parsed.sort((a, b) => a.start - b.start);
        }
    }

    function fetchAndParseVtt(url) {
        if (!url || seenVttUrls.has(url)) return;
        seenVttUrls.add(url);
        origFetch(url)
            .then((r) => (r.ok ? r.text() : ''))
            .then((txt) => parseVttThumbnails(txt, url))
            .catch(() => {});
    }

    function inspectTextPayload(txt, url) {
        if (!txt || txt.length > 512000) return;
        const trimmed = txt.trimStart();
        if (trimmed.startsWith('#EXTM3U')) {
            if (!capturedM3u8 || txt.includes('#EXT-X-STREAM-INF')) {
                capturedM3u8 = url;
            }
            return;
        }
        if (txt.includes('-->')) {
            parseVttThumbnails(txt, url);
        }
        if (txt.includes('.vtt')) {
            const unescaped = txt.replace(/\\\//g, '/');
            const matches = unescaped.match(
                /(?:https?:)?\/\/[^"'\s<>\\]+\.vtt(?:\?[^"'\s<>\\]*)?|\/[^"'\s<>\\]+\.vtt(?:\?[^"'\s<>\\]*)?/gi
            );
            if (matches) {
                for (const m of matches) {
                    try {
                        fetchAndParseVtt(new URL(m, url || location.href).href);
                    } catch (_) {}
                }
            }
        }
    }

    function isInspectableResponse(url, ct, size) {
        if (size > 512000) return false;
        const c = (ct || '').toLowerCase();
        if (c.startsWith('video/') || c.startsWith('audio/') || c.startsWith('image/') || c.includes('javascript') || c.includes('octet-stream')) {
            return false;
        }
        return !/\.(ts|m4s|mp4|webm|js|css|woff2?|png|jpe?g|webp|gif)(\?|#|$)/i.test(url || '');
    }

    window.fetch = async function (...args) {
        const res = await origFetch(...args);
        try {
            const reqUrl = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || res.url;
            const finalUrl = res.url || reqUrl || '';
            const ct = res.headers.get('content-type') || '';
            const cl = Number(res.headers.get('content-length') || 0);
            if (res.ok && isInspectableResponse(finalUrl, ct, cl)) {
                res.clone().text().then((txt) => inspectTextPayload(txt, finalUrl)).catch(() => {});
            }
        } catch (_) {}
        return res;
    };

    const origXhrOpen = XMLHttpRequest.prototype.open;
    const origXhrSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url, ...rest) {
        this._tmUrl = typeof url === 'string' ? url : '';
        return origXhrOpen.call(this, method, url, ...rest);
    };
    XMLHttpRequest.prototype.send = function (...args) {
        this.addEventListener('load', function () {
            try {
                if (this.responseType && this.responseType !== 'text') return;
                const url = this.responseURL || this._tmUrl || '';
                const ct = this.getResponseHeader('content-type') || '';
                if (isInspectableResponse(url, ct, (this.responseText || '').length)) {
                    inspectTextPayload(this.responseText, url);
                }
            } catch (_) {}
        });
        return origXhrSend.apply(this, args);
    };

    function inspectJwPlayer() {
        try {
            if (typeof window.jwplayer !== 'function') return;
            hasJw = true;
            const p = window.jwplayer();
            if (!p) return;
            const items = [];
            if (typeof p.getPlaylist === 'function') {
                const pl = p.getPlaylist();
                if (Array.isArray(pl)) items.push(...pl);
            }
            if (typeof p.getPlaylistItem === 'function') {
                const cur = p.getPlaylistItem();
                if (cur) items.push(cur);
            }
            for (const item of items) {
                if (!item) continue;
                if (Array.isArray(item.tracks)) {
                    for (const t of item.tracks) {
                        if (t && t.file && (t.kind === 'thumbnails' || /\.vtt/i.test(t.file))) {
                            fetchAndParseVtt(new URL(t.file, location.href).href);
                        }
                    }
                }
                if (item.file && /\.m3u8/i.test(item.file) && !capturedM3u8) {
                    capturedM3u8 = new URL(item.file, location.href).href;
                }
            }
        } catch (_) {}
    }

    function findCue(sec) {
        if (!vttCues.length) return null;
        let lo = 0;
        let hi = vttCues.length - 1;
        while (lo <= hi) {
            const mid = (lo + hi) >> 1;
            const c = vttCues[mid];
            if (sec >= c.start && sec <= c.end) return c;
            if (sec < c.start) hi = mid - 1;
            else lo = mid + 1;
        }
        return vttCues[Math.max(0, Math.min(vttCues.length - 1, lo))];
    }

    function getSpriteEntry(url, onReady) {
        let entry = spriteCache.get(url);
        if (!entry) {
            const img = new Image();
            entry = { img, loaded: false, failed: false, width: 0, height: 0 };
            spriteCache.set(url, entry);
            img.onload = () => {
                entry.loaded = true;
                entry.width = img.naturalWidth;
                entry.height = img.naturalHeight;
                onReady();
            };
            img.onerror = () => {
                entry.failed = true;
                onReady();
            };
            img.src = url;
        }
        return entry;
    }

    function formatTime(sec) {
        if (!Number.isFinite(sec) || sec < 0) return '0:00';
        const s = Math.floor(sec % 60);
        const m = Math.floor((sec / 60) % 60);
        const h = Math.floor(sec / 3600);
        const mm = h > 0 ? String(m).padStart(2, '0') : String(m);
        return h > 0 ? `${h}:${mm}:${String(s).padStart(2, '0')}` : `${mm}:${String(s).padStart(2, '0')}`;
    }

    const SEEKBAR_SELECTORS = [
        '[role="slider"]',
        'input[type="range"]',
        '[class*="progress" i]',
        '[class*="seek" i]',
        '[class*="slider" i]',
        '[class*="timeline" i]',
        '[class*="scrub" i]'
    ].join(',');

    function emitHover(el, mouseType, pointerType, touch) {
        const opts = {
            bubbles: true,
            cancelable: true,
            view: window,
            clientX: touch.clientX,
            clientY: touch.clientY
        };
        el.dispatchEvent(new MouseEvent(mouseType, opts));
        if (typeof PointerEvent === 'function') {
            el.dispatchEvent(new PointerEvent(pointerType, {
                ...opts,
                pointerType: 'mouse',
                isPrimary: true
            }));
        }
    }

    function hookSeekbar(bar) {
        if (bar.dataset.tmTouchHover || bar.dataset.tmOwnBar) return;
        const rect = bar.getBoundingClientRect();
        if (rect.width < 80 || rect.height > 60) return;
        bar.dataset.tmTouchHover = '1';

        bar.addEventListener('touchstart', (e) => {
            if (e.touches[0]) emitHover(bar, 'mouseenter', 'pointerenter', e.touches[0]);
        }, { passive: true });
        bar.addEventListener('touchmove', (e) => {
            if (e.touches[0]) emitHover(bar, 'mousemove', 'pointermove', e.touches[0]);
        }, { passive: true });
        const leave = () => {
            bar.dispatchEvent(new MouseEvent('mouseleave', { bubbles: true }));
            if (typeof PointerEvent === 'function') {
                bar.dispatchEvent(new PointerEvent('pointerleave', { bubbles: true, pointerType: 'mouse' }));
            }
        };
        bar.addEventListener('touchend', leave, { passive: true });
        bar.addEventListener('touchcancel', leave, { passive: true });
    }

    function hookVideo(video) {
        if (video.dataset.tmPreviewBox) return;
        video.dataset.tmPreviewBox = '1';

        const parent = video.parentElement;
        if (!parent) return;
        if (getComputedStyle(parent).position === 'static') {
            parent.style.position = 'relative';
        }

        const bar = document.createElement('div');
        bar.dataset.tmOwnBar = '1';
        Object.assign(bar.style, {
            position: 'absolute',
            top: '0',
            left: '0',
            right: '0',
            height: '24px',
            zIndex: '2147483646',
            touchAction: 'none',
            background: 'linear-gradient(to bottom, rgba(0,0,0,0.45), transparent)'
        });

        const fill = document.createElement('div');
        Object.assign(fill.style, {
            height: '4px',
            width: '0%',
            background: '#ff4757',
            pointerEvents: 'none'
        });
        bar.appendChild(fill);

        const popup = document.createElement('div');
        Object.assign(popup.style, {
            position: 'absolute',
            top: '28px',
            width: '160px',
            height: '90px',
            transform: 'translateX(-50%)',
            backgroundColor: '#111',
            backgroundRepeat: 'no-repeat',
            border: '2px solid rgba(255,255,255,0.85)',
            borderRadius: '6px',
            boxShadow: '0 6px 18px rgba(0,0,0,0.65)',
            overflow: 'hidden',
            display: 'none',
            pointerEvents: 'none',
            zIndex: '2147483647'
        });

        const status = document.createElement('div');
        Object.assign(status.style, {
            position: 'absolute',
            inset: '0',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: '6px',
            textAlign: 'center',
            color: '#ccc',
            font: '500 11px/1.3 sans-serif'
        });
        popup.appendChild(status);

        const label = document.createElement('div');
        Object.assign(label.style, {
            position: 'absolute',
            left: '0',
            right: '0',
            bottom: '0',
            padding: '2px 4px',
            textAlign: 'center',
            background: 'rgba(0,0,0,0.75)',
            color: '#fff',
            font: '600 11px/1.3 sans-serif'
        });
        popup.appendChild(label);
        bar.appendChild(popup);
        parent.appendChild(bar);

        let previewVideo = null;
        let previewHls = null;
        let previewBroken = false;
        let lastSeekAt = 0;
        let pendingTarget = 0;
        let cancelled = false;

        function createPreviewElement() {
            if (previewVideo) return previewVideo;
            previewVideo = document.createElement('video');
            previewVideo.muted = true;
            previewVideo.playsInline = true;
            previewVideo.preload = 'auto';
            Object.assign(previewVideo.style, {
                width: '100%',
                height: '100%',
                objectFit: 'contain',
                display: 'block'
            });
            previewVideo.addEventListener('error', () => {
                previewBroken = true;
                previewVideo.style.display = 'none';
                status.textContent = 'Frame preview blocked by host';
                status.style.display = 'flex';
            });
            popup.insertBefore(previewVideo, label);
            return previewVideo;
        }

        function renderVttFrame(target) {
            const cue = findCue(target);
            if (!cue) return false;

            const entry = getSpriteEntry(cue.url, () => {
                if (popup.style.display === 'block') renderVttFrame(pendingTarget);
            });
            if (entry.failed) return false;
            if (!entry.loaded) {
                status.textContent = 'Loading sprite...';
                status.style.display = 'flex';
                return true;
            }

            status.style.display = 'none';
            if (previewVideo) previewVideo.style.display = 'none';
            popup.style.backgroundImage = `url("${cue.url}")`;

            if (cue.w > 0 && cue.h > 0) {
                const scale = 160 / cue.w;
                popup.style.height = `${Math.round(cue.h * scale)}px`;
                popup.style.backgroundSize = `${entry.width * scale}px ${entry.height * scale}px`;
                popup.style.backgroundPosition = `${-cue.x * scale}px ${-cue.y * scale}px`;
            } else {
                popup.style.height = '90px';
                popup.style.backgroundSize = 'cover';
                popup.style.backgroundPosition = 'center';
            }
            return true;
        }

        function renderHlsOrDirect(target) {
            const src = video.currentSrc || video.src;
            const hasHls = typeof window.Hls === 'function' && window.Hls.isSupported();

            if (src && !src.startsWith('blob:')) {
                if (previewBroken) return;
                const pv = createPreviewElement();
                if (pv.src !== src) {
                    previewBroken = false;
                    pv.src = src;
                }
                pv.style.display = 'block';
                popup.style.backgroundImage = 'none';
                status.style.display = 'none';

                const now = Date.now();
                if (!cancelled && now - lastSeekAt >= 180) {
                    lastSeekAt = now;
                    try { pv.currentTime = target; } catch (_) {}
                }
                return;
            }

            if (hasHls && capturedM3u8 && !previewBroken) {
                const pv = createPreviewElement();
                if (!previewHls) {
                    previewHls = new window.Hls({
                        autoStartLoad: false,
                        startLevel: 0,
                        capLevelToPlayerSize: true,
                        maxBufferLength: 2,
                        maxMaxBufferLength: 4
                    });
                    previewHls.on(window.Hls.Events.ERROR, (_, data) => {
                        if (data && data.fatal) previewBroken = true;
                    });
                    previewHls.loadSource(capturedM3u8);
                    previewHls.attachMedia(pv);
                }
                pv.style.display = 'block';
                popup.style.backgroundImage = 'none';
                status.style.display = 'none';

                const now = Date.now();
                if (!cancelled && now - lastSeekAt >= 400) {
                    lastSeekAt = now;
                    try {
                        previewHls.startLoad(target);
                        pv.currentTime = target;
                    } catch (_) {}
                }
                return;
            }

            popup.style.backgroundImage = 'none';
            popup.style.height = '90px';
            status.textContent = `No VTT | jw:${hasJw ? 1 : 0} hls:${hasHls ? 1 : 0} m3u8:${capturedM3u8 ? 1 : 0} vtt:${seenVttUrls.size}`;
            status.style.display = 'flex';
        }

        function updatePreview(touch) {
            if (!Number.isFinite(video.duration) || video.duration <= 5) return;
            const rect = bar.getBoundingClientRect();
            if (rect.width < 120) return;

            inspectJwPlayer();
            cancelled = touch.clientY - rect.bottom > 85;
            const ratio = Math.max(0, Math.min(1, (touch.clientX - rect.left) / rect.width));
            pendingTarget = ratio * video.duration;

            const halfW = 82;
            const x = Math.max(halfW, Math.min(rect.width - halfW, touch.clientX - rect.left));
            popup.style.left = `${x}px`;
            popup.style.display = 'block';
            label.textContent = cancelled
                ? 'Release to cancel'
                : `${formatTime(pendingTarget)} / ${formatTime(video.duration)}`;

            if (!renderVttFrame(pendingTarget)) {
                renderHlsOrDirect(pendingTarget);
            }
        }

        bar.addEventListener('touchstart', (e) => {
            if (e.touches[0]) updatePreview(e.touches[0]);
        }, { passive: true });
        bar.addEventListener('touchmove', (e) => {
            if (e.touches[0]) updatePreview(e.touches[0]);
        }, { passive: true });

        const finish = (apply) => {
            popup.style.display = 'none';
            if (previewHls) {
                try { previewHls.stopLoad(); } catch (_) {}
            }
            if (apply && !cancelled && Number.isFinite(video.duration) && video.duration > 5) {
                video.currentTime = pendingTarget;
            }
            cancelled = false;
        };
        bar.addEventListener('touchend', () => finish(true), { passive: true });
        bar.addEventListener('touchcancel', () => finish(false), { passive: true });

        video.addEventListener('timeupdate', () => {
            if (video.duration > 0) {
                fill.style.width = `${(video.currentTime / video.duration) * 100}%`;
            }
        });
    }

    function scan() {
        inspectJwPlayer();
        document.querySelectorAll('track').forEach((tr) => {
            if (tr.src) fetchAndParseVtt(tr.src);
        });
        document.querySelectorAll('script:not([src])').forEach((s) => {
            if (!s.dataset.tmScanned && s.textContent && s.textContent.includes('.vtt')) {
                s.dataset.tmScanned = '1';
                inspectTextPayload(s.textContent, location.href);
            }
        });
        document.querySelectorAll('video').forEach(hookVideo);
        document.querySelectorAll(SEEKBAR_SELECTORS).forEach(hookSeekbar);
    }

    function init() {
        if (!document.documentElement) return;
        scan();
        new MutationObserver(scan).observe(document.documentElement, {
            childList: true,
            subtree: true
        });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init, { once: true });
    } else {
        init();
    }
})();
})();