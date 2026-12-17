/* OpenSlash — analytics.js
 * Lightweight, privacy-friendly event hook.
 *
 * Events are pushed to window.dataLayer and dispatched through window.openslashTrack(name, params).
 * To enable Google Analytics 4 on a host that permits third-party scripts, define
 *   window.OPENSLASH_ANALYTICS = { ga4Id: 'G-XXXXXXXXXX' }
 * before this file loads. (Third-party scripts are blocked inside the FreePi Sites sandbox,
 * where events simply collect in the local dataLayer for future forwarding.)
 */
(function () {
  'use strict';
  var cfg = window.OPENSLASH_ANALYTICS || {};
  window.dataLayer = window.dataLayer || [];

  window.openslashTrack = function (event, params) {
    var payload = Object.assign({ event: event }, params || {});
    try {
      window.dataLayer.push(payload);
      if (cfg.ga4Id && typeof window.gtag === 'function') {
        window.gtag('event', event, Object.assign({ send_to: cfg.ga4Id }, params || {}));
      }
    } catch (err) {
      /* analytics must never break the site */
    }
  };

  if (cfg.ga4Id) {
    var script = document.createElement('script');
    script.async = true;
    script.src = 'https://www.googletagmanager.com/gtag/js?id=' + encodeURIComponent(cfg.ga4Id);
    document.head.appendChild(script);
    window.gtag = function () { window.dataLayer.push(arguments); };
    window.gtag('js', new Date());
    window.gtag('config', cfg.ga4Id, { anonymize_ip: true });
  }

  /* Declarative click tracking: <a data-track="cta_header"> */
  document.addEventListener('click', function (e) {
    var el = e.target && e.target.closest ? e.target.closest('[data-track]') : null;
    if (!el) return;
    window.openslashTrack(el.getAttribute('data-track'), {
      label: (el.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 60)
    });
  });

  window.openslashTrack('page_view', {
    page: window.location.pathname.split('/').pop() || 'index.html',
    title: document.title
  });
})();
