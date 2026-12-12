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

    // ---------- Profile avatar ----------
    function ensureAvatarInserted() {
        if (document.querySelector('.zp-profile-avatar')) return;
        const el = document.createElement('div');
        el.className = 'zp-profile-avatar zp-profile-loading';
        el.setAttribute('title', 'Signed-in user');
        document.body.appendChild(el);

        fetch('/api/v1/zoho/current-user', { credentials: 'same-origin' })
            .then(r => r.ok ? r.json() : null)
            .then(info => {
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
            })
            .catch(() => {
                el.classList.remove('zp-profile-loading');
                el.classList.add('zp-profile-anon');
                el.textContent = '?';
            });
    }

    // ---------- Boot ----------
    function boot() {
        ensureLoaderInserted();
        ensureToggleInserted();
        ensureAvatarInserted();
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
