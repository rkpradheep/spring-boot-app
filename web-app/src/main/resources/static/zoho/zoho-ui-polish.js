/* Zoho UI Polish — shared theme toggle + loading overlay.
   Loaded by all zoho/*.html pages. Runs its head-phase as soon as it parses so
   the theme attribute is on <html> before layout (no flash of wrong theme). */

(function () {
    'use strict';

    const THEME_KEY = 'dbtool-theme'; // same key dbtool.html / zohologin.html already use

    // ---------- Theme ----------
    function readStoredTheme() {
        try {
            const v = localStorage.getItem(THEME_KEY);
            return (v === 'light' || v === 'dark') ? v : null;
        } catch (_e) { return null; }
    }

    function systemTheme() {
        if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) return 'dark';
        return 'light';
    }

    function applyTheme(theme) {
        document.documentElement.setAttribute('data-theme', theme);
        try { localStorage.setItem(THEME_KEY, theme); } catch (_e) {}
        const btn = document.querySelector('.zp-theme-toggle');
        if (btn) {
            btn.textContent = theme === 'dark' ? '☀' : '☾'; // ☀ in dark (switch to light), ☾ in light (switch to dark)
            btn.setAttribute('aria-label', theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme');
            btn.setAttribute('title',      theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme');
        }
    }

    // Apply theme before body renders (avoid flash).
    const initialTheme = readStoredTheme() || systemTheme();
    applyTheme(initialTheme);

    function toggleTheme() {
        const current = document.documentElement.getAttribute('data-theme') || 'light';
        applyTheme(current === 'dark' ? 'light' : 'dark');
    }
    // Expose for pages that want to hook in.
    window.zohoToggleTheme = toggleTheme;

    // ---------- Loading overlay ----------
    function ensureLoaderInserted() {
        if (document.querySelector('.zp-loader')) return;
        const loader = document.createElement('div');
        loader.className = 'zp-loader';
        loader.setAttribute('role', 'status');
        loader.setAttribute('aria-live', 'polite');
        loader.innerHTML = '<div class="zp-loader-spinner" aria-hidden="true"></div><div class="zp-loader-label">Loading</div>';
        // Insert as first child so it covers everything.
        (document.body || document.documentElement).insertBefore(loader, (document.body || document.documentElement).firstChild);
    }

    function hideLoader() {
        const loader = document.querySelector('.zp-loader');
        if (!loader) return;
        loader.classList.add('zp-hidden');
        setTimeout(() => { if (loader && loader.parentNode) loader.parentNode.removeChild(loader); }, 500);
    }

    window.zohoLoading = {
        show: () => { ensureLoaderInserted(); const l = document.querySelector('.zp-loader'); if (l) l.classList.remove('zp-hidden'); },
        hide: hideLoader
    };

    // ---------- Theme toggle button ----------
    function ensureToggleInserted() {
        if (document.querySelector('.zp-theme-toggle')) return;
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'zp-theme-toggle';
        btn.addEventListener('click', toggleTheme);
        document.body.appendChild(btn);
        applyTheme(document.documentElement.getAttribute('data-theme') || 'light'); // set initial icon
    }

    // Shared user-info fetch — cached so avatar + sleigh riders share one request.
    let _userInfoPromise = null;
    function currentUser() {
        if (!_userInfoPromise) {
            _userInfoPromise = fetch('/api/v1/zoho/current-user', { credentials: 'same-origin' })
                .then(r => r.ok ? r.json() : null)
                .catch(() => null);
        }
        return _userInfoPromise;
    }

    // ---------- Profile avatar ----------
    function ensureAvatarInserted() {
        if (document.querySelector('.zp-profile-avatar')) return;
        const el = document.createElement('div');
        el.className = 'zp-profile-avatar zp-profile-loading';
        el.setAttribute('title', 'Signed-in user');
        document.body.appendChild(el);

        currentUser().then(info => {
            if (!info || !info.profileImageUrl) {
                el.classList.remove('zp-profile-loading');
                el.classList.add('zp-profile-anon');
                el.textContent = info && info.email ? info.email.charAt(0).toUpperCase() : '?';
                if (info && info.email) el.setAttribute('title', info.email);
                return;
            }
            const img = new Image();
            img.alt = info.email || 'User';
            img.src = info.profileImageUrl;
            img.onload = () => {
                el.classList.remove('zp-profile-loading');
                el.innerHTML = '';
                el.appendChild(img);
                if (info.email) el.setAttribute('title', info.email);
            };
            img.onerror = () => {
                el.classList.remove('zp-profile-loading');
                el.classList.add('zp-profile-anon');
                el.textContent = info.email ? info.email.charAt(0).toUpperCase() : '?';
                if (info.email) el.setAttribute('title', info.email);
            };
        });
    }

    // Fill a rider avatar inside a sleigh using cached user info.
    // If the user has no profile image, remove the rider — no initials fallback here.
    function fillRider(riderEl) {
        currentUser().then(info => {
            if (!info || !info.profileImageUrl) {
                if (riderEl.parentNode) riderEl.parentNode.removeChild(riderEl);
                return;
            }
            const img = new Image();
            img.alt = info.email || '';
            img.src = info.profileImageUrl;
            img.onload = () => {
                riderEl.innerHTML = '';
                riderEl.appendChild(img);
            };
            img.onerror = () => {
                if (riderEl.parentNode) riderEl.parentNode.removeChild(riderEl);
            };
        });
    }

    // ---------- Shared helpers ----------
    function prefersReducedMotion() {
        return !!(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
    }

    // ---------- Static corner santa (with optional user's face overlay) ----------
    function ensureCornerSanta() {
        if (document.querySelector('.zp-santa-corner')) return;

        const wrap = document.createElement('div');
        wrap.className = 'zp-santa-corner';
        wrap.setAttribute('aria-hidden', 'true');

        const bg = document.createElement('img');
        bg.className = 'zp-santa-corner-img';
        bg.src = '/zoho/santa-corner.webp';
        bg.alt = '';
        bg.draggable = false;
        wrap.appendChild(bg);

        document.body.appendChild(wrap);

        // Overlay the user's photo on Santa's face only if we actually have one.
        currentUser().then(info => {
            if (!info || !info.profileImageUrl) return;
            const face = document.createElement('div');
            face.className = 'zp-santa-corner-face';
            const userImg = new Image();
            userImg.alt = info.email || '';
            userImg.src = info.profileImageUrl;
            userImg.onload = () => {
                face.appendChild(userImg);
                wrap.appendChild(face);
            };
        });
    }

    // ---------- Christmas decor: top lights + bottom trees + running santa ----------
    function ensureXmasDecor() {
        if (document.querySelector('.zp-xmas-bottom')) return;

        const parser = new DOMParser();

        // --- Top: light-bulb garland (no text banner) ---
        const lightsStrip = document.createElement('div');
        lightsStrip.className = 'zp-xmas-lights-strip';
        lightsStrip.setAttribute('aria-hidden', 'true');

        const bulbColors = ['#ff4d4d', '#ffd166', '#2ec4b6', '#4cc9f0', '#f72585', '#9d4edd', '#fb8500'];
        const bulbCount  = 28;
        let bulbsSvg = '';
        for (let i = 0; i < bulbCount; i++) {
            const t   = i / (bulbCount - 1);
            const cx  = 20 + t * 1560;
            const sag = Math.sin(t * Math.PI * 7) * 8 + 24;
            const cy  = sag;
            const color = bulbColors[i % bulbColors.length];
            bulbsSvg += `<line x1="${cx.toFixed(1)}" y1="${(cy - 10).toFixed(1)}" x2="${cx.toFixed(1)}" y2="${(cy - 2).toFixed(1)}" stroke="#4a3522" stroke-width="1.4"/>`;
            bulbsSvg += `<ellipse class="zp-xmas-bulb" cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" rx="7" ry="10" fill="${color}" stroke="#2a1a0f" stroke-width="1.2" color="${color}" style="animation-delay:${(i * 0.08).toFixed(2)}s"/>`;
            bulbsSvg += `<ellipse cx="${(cx - 2).toFixed(1)}" cy="${(cy - 3).toFixed(1)}" rx="1.6" ry="3" fill="rgba(255,255,255,0.75)"/>`;
        }
        let wire = `M 0 20`;
        for (let i = 0; i <= 40; i++) {
            const t = i / 40;
            const x = t * 1600;
            const y = 20 + Math.sin(t * Math.PI * 7) * 8;
            wire += ` L ${x.toFixed(1)} ${y.toFixed(1)}`;
        }
        const lightsSvg =
            `<svg class="zp-xmas-lights" viewBox="0 0 1600 46" preserveAspectRatio="none" xmlns="http://www.w3.org/2000/svg">` +
            `<path d="${wire}" stroke="#2a1a0f" stroke-width="2" fill="none"/>` +
            bulbsSvg +
            `</svg>`;
        lightsStrip.appendChild(parser.parseFromString(lightsSvg, 'image/svg+xml').documentElement);
        document.body.appendChild(lightsStrip);

        // --- Bottom: snowy ground + pines ---
        const bottom = document.createElement('div');
        bottom.className = 'zp-xmas-bottom';
        bottom.setAttribute('aria-hidden', 'true');

        const pine = (cx, baseY, size) => {
            const s = size;
            return `<g>
                <polygon points="${cx},${baseY-s*2} ${cx-s*0.55},${baseY-s*0.95} ${cx-s*0.28},${baseY-s*0.95} ${cx-s*0.85},${baseY-s*0.25} ${cx-s*0.5},${baseY-s*0.25} ${cx-s},${baseY+s*0.4} ${cx+s},${baseY+s*0.4} ${cx+s*0.5},${baseY-s*0.25} ${cx+s*0.85},${baseY-s*0.25} ${cx+s*0.28},${baseY-s*0.95} ${cx+s*0.55},${baseY-s*0.95}" fill="#1f5c38" stroke="#0e3220" stroke-width="2"/>
                <polyline points="${cx-s*0.65},${baseY-s*0.5} ${cx-s*0.2},${baseY-s*1.3} ${cx},${baseY-s*1.9} ${cx+s*0.2},${baseY-s*1.3} ${cx+s*0.65},${baseY-s*0.5}" fill="none" stroke="#ffffff" stroke-width="4" stroke-linecap="round" stroke-linejoin="round"/>
                <rect x="${cx-5}" y="${baseY+s*0.4}" width="10" height="${s*0.22}" fill="#3d2a16"/>
            </g>`;
        };

        const treesSvg =
            `<svg class="zp-xmas-trees" viewBox="0 0 1600 180" preserveAspectRatio="xMidYMax slice" xmlns="http://www.w3.org/2000/svg">` +
            `<path d="M 0 160 Q 200 150 400 158 Q 700 168 1000 152 Q 1300 142 1600 158 L 1600 180 L 0 180 Z" fill="#eaf2fb"/>` +
            pine(80, 170, 55) +
            pine(220, 165, 48) +
            pine(360, 170, 40) +
            pine(1240, 170, 42) +
            pine(1400, 165, 52) +
            pine(1540, 170, 50) +
            `</svg>`;
        bottom.appendChild(parser.parseFromString(treesSvg, 'image/svg+xml').documentElement);
        document.body.appendChild(bottom);

        // --- One sleigh glides smoothly left-to-right across the viewport ---
        if (prefersReducedMotion()) return;

        const swoop = document.createElement('div');
        swoop.className = 'zp-xmas-swoop';
        swoop.setAttribute('aria-hidden', 'true');

        const wrap = document.createElement('div');
        wrap.className = 'zp-swoop-santa zp-swoop-left';
        const img = document.createElement('img');
        img.className = 'zp-swoop-inner';
        img.src = '/zoho/santa-cartoon.png';
        img.alt = '';
        img.draggable = false;
        wrap.appendChild(img);

        const rider = document.createElement('div');
        rider.className = 'zp-swoop-rider';
        wrap.appendChild(rider);
        fillRider(rider);

        swoop.appendChild(wrap);
        document.body.appendChild(swoop);

        // At ~65% of the 5s glide, Santa throws the profile to the top-right corner.
        setTimeout(() => {
            if (!rider.parentNode) return; // nothing to throw (no profile image)
            const rect = rider.getBoundingClientRect();
            if (!rect.width) return; // not rendered yet

            // Santa's recoil as he releases the profile.
            img.classList.add('zp-swoop-jerk');
            setTimeout(() => img.classList.remove('zp-swoop-jerk'), 450);

            // Re-anchor rider in viewport coordinates so our transform animates from where it is now.
            rider.style.position = 'fixed';
            rider.style.left = rect.left + 'px';
            rider.style.top  = rect.top + 'px';
            rider.style.marginLeft = '0';
            rider.style.marginTop  = '0';

            // Target: top-right corner, matching the persistent .zp-profile-avatar slot (top:16, right:16, 42px).
            const targetX = (window.innerWidth - 16 - 42 / 2) - (rect.left + rect.width  / 2);
            const targetY = (16 + 42 / 2)                     - (rect.top  + rect.height / 2);
            rider.style.setProperty('--zp-throw-x', targetX + 'px');
            rider.style.setProperty('--zp-throw-y', targetY + 'px');

            document.body.appendChild(rider);
            rider.classList.add('zp-swoop-throw');

            // When the throw lands (~85% of 1.3s = 1100ms), reveal the persistent top-right avatar.
            setTimeout(() => {
                ensureAvatarInserted();
                const avatar = document.querySelector('.zp-profile-avatar');
                if (avatar) avatar.classList.add('zp-profile-fade-in');
            }, 1100);
        }, 3250);

        // Clean up a bit after the 5s glide + 1.3s throw.
        setTimeout(() => {
            if (swoop.parentNode) swoop.parentNode.removeChild(swoop);
            if (rider.parentNode) rider.parentNode.removeChild(rider);
        }, 5500);
    }

    // ---------- Continuous snowfall (thick, fairy-tale) ----------
    function ensureSnowfall() {
        if (document.querySelector('.zp-snowfield')) return;
        if (prefersReducedMotion()) return;

        const field = document.createElement('div');
        field.className = 'zp-snowfield';
        field.setAttribute('aria-hidden', 'true');
        document.body.appendChild(field);

        // Three layers for depth-of-field. Tune per-layer for a fairy-tale feel:
        //   back  — tiny, blurry, slow      (distance)
        //   mid   — medium, crisp           (main snow)
        //   front — big fluffy, slightly blurred, faster (close-up flakes)
        const LAYERS = [
            { size: [3,  6],  duration: [13, 18], drift: 40,  blur: 1.2, opacity: [0.55, 0.75] },
            { size: [6,  12], duration: [9,  14], drift: 90,  blur: 0,   opacity: [0.85, 1.0 ] },
            { size: [14, 24], duration: [6,  10], drift: 150, blur: 1.5, opacity: [0.9,  1.0 ] }
        ];

        const spawn = () => {
            if (document.hidden) return;
            // Weighted pick: more mid, fewer back/front.
            const r = Math.random();
            const layer = r < 0.35 ? LAYERS[0] : (r < 0.8 ? LAYERS[1] : LAYERS[2]);
            const flake = document.createElement('div');
            flake.className = 'zp-snowflake';
            flake.style.left = (Math.random() * 100) + 'vw';
            const size = layer.size[0] + Math.random() * (layer.size[1] - layer.size[0]);
            flake.style.width  = size + 'px';
            flake.style.height = size + 'px';
            const opacity = (layer.opacity[0] + Math.random() * (layer.opacity[1] - layer.opacity[0])).toFixed(2);
            flake.style.setProperty('--zp-snow-opacity', opacity);
            flake.style.setProperty('--zp-drift', ((Math.random() - 0.5) * 2 * layer.drift) + 'px');
            if (layer.blur) flake.style.filter = `blur(${layer.blur}px)`;
            const duration = layer.duration[0] + Math.random() * (layer.duration[1] - layer.duration[0]);
            flake.style.animationDuration = duration + 's';
            field.appendChild(flake);
            setTimeout(() => { if (flake.parentNode) flake.parentNode.removeChild(flake); }, (duration + 1) * 1000);
        };

        // Seed a dense opening sprinkle so it feels snowy immediately.
        for (let i = 0; i < 40; i++) {
            setTimeout(spawn, i * 50);
        }
        // Keep a thick drizzle going.
        setInterval(spawn, 180);
    }

    function isLoginPage() {
        const p = (window.location.pathname || '').toLowerCase();
        return p.endsWith('/zoho/login') || p.endsWith('/zohologin.html');
    }

    // ---------- Boot ----------
    function boot() {
        ensureLoaderInserted();
        ensureToggleInserted();
        // Top-right avatar is intentionally NOT inserted here.
        // It appears only after Santa throws it onto the page (see ensureXmasDecor).
        if (!isLoginPage()) {
            ensureXmasDecor();
            ensureSnowfall();
        }
        // Give the browser a tick to paint the fresh page, then dismiss.
        setTimeout(hideLoader, 320);
    }

    // Try to insert loader as early as possible (body might not exist yet if script in head).
    if (document.body) {
        ensureLoaderInserted();
    } else {
        document.addEventListener('DOMContentLoaded', ensureLoaderInserted, { once: true });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', boot, { once: true });
    } else {
        boot();
    }

    // Fallback: always hide loader once the full page (incl. assets) is up.
    window.addEventListener('load', () => setTimeout(hideLoader, 200));

    // When user navigates away via link, show overlay again for a snappy transition feel.
    document.addEventListener('click', (e) => {
        const a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
        if (!a) return;
        const href = a.getAttribute('href') || '';
        if (a.target === '_blank' || href.startsWith('#') || href.startsWith('javascript:') || a.hasAttribute('download')) return;
        // Only show for same-origin or relative navs.
        try {
            const url = new URL(href, window.location.href);
            if (url.origin !== window.location.origin) return;
        } catch (_e) { return; }
        window.zohoLoading.show();
    }, true);
})();
