/* OpenSlash — main.js : navigation, reveal motion, dialogs, contact form */
(function () {
  'use strict';

  var $ = function (sel, ctx) { return (ctx || document).querySelector(sel); };
  var $$ = function (sel, ctx) { return Array.prototype.slice.call((ctx || document).querySelectorAll(sel)); };
  var reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  /* ------------------------------------------------------------------ */
  /* Status notice bar: keep fixed header offset in sync with its height */
  /* ------------------------------------------------------------------ */
  var noticeBar = $('[data-notice-bar]');
  function syncNoticeHeight() {
    if (!noticeBar) return;
    document.documentElement.style.setProperty('--banner-h', noticeBar.offsetHeight + 'px');
  }
  syncNoticeHeight();
  window.addEventListener('resize', syncNoticeHeight);
  window.addEventListener('load', syncNoticeHeight);
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(syncNoticeHeight);

  /* ------------------------------------------------------------------ */
  /* Header: subtle border once scrolled                                 */
  /* ------------------------------------------------------------------ */
  var header = $('[data-header]');
  function onScroll() {
    if (header) header.classList.toggle('is-scrolled', window.scrollY > 8);
  }
  onScroll();
  window.addEventListener('scroll', onScroll, { passive: true });

  /* ------------------------------------------------------------------ */
  /* Mobile menu                                                         */
  /* ------------------------------------------------------------------ */
  var menuToggle = $('[data-menu-toggle]');
  var mobileMenu = $('[data-mobile-menu]');

  function setMenu(open) {
    if (!menuToggle || !mobileMenu) return;
    mobileMenu.classList.toggle('is-open', open);
    menuToggle.setAttribute('aria-expanded', String(open));
    menuToggle.setAttribute('aria-label', open ? 'Close menu' : 'Open menu');
    document.body.classList.toggle('menu-open', open);
  }

  if (menuToggle && mobileMenu) {
    menuToggle.addEventListener('click', function () {
      setMenu(menuToggle.getAttribute('aria-expanded') !== 'true');
    });
    $$('a', mobileMenu).forEach(function (link) {
      link.addEventListener('click', function () { setMenu(false); });
    });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape' && mobileMenu.classList.contains('is-open')) {
        setMenu(false);
        menuToggle.focus();
      }
    });
    window.addEventListener('resize', function () {
      if (window.innerWidth > 980 && mobileMenu.classList.contains('is-open')) setMenu(false);
    });
  }

  /* ------------------------------------------------------------------ */
  /* Scroll spy for the primary navigation                               */
  /* ------------------------------------------------------------------ */
  var navLinks = $$('[data-nav]');
  var spyIds = ['home', 'ring', 'intelligence', 'integrations'];
  var spySections = spyIds.map(function (id) { return document.getElementById(id); }).filter(Boolean);

  function setActiveNav(id) {
    navLinks.forEach(function (link) {
      var on = link.getAttribute('data-nav') === id;
      link.classList.toggle('is-active', on);
      if (on) link.setAttribute('aria-current', 'location');
      else link.removeAttribute('aria-current');
    });
  }

  if (navLinks.length) {
    if (!spySections.length) {
      // Contact page
      setActiveNav('contact');
      navLinks.forEach(function (link) {
        if (link.getAttribute('data-nav') === 'contact') link.setAttribute('aria-current', 'page');
      });
    } else if ('IntersectionObserver' in window) {
      var spy = new IntersectionObserver(
        function (entries) {
          entries.forEach(function (entry) {
            if (entry.isIntersecting) setActiveNav(entry.target.id);
          });
        },
        { rootMargin: '-42% 0px -54% 0px', threshold: 0 }
      );
      spySections.forEach(function (section) { spy.observe(section); });
    }
  }

  /* ------------------------------------------------------------------ */
  /* Scroll reveal                                                       */
  /* ------------------------------------------------------------------ */
  var revealEls = $$('[data-reveal]');
  if (reduceMotion || !('IntersectionObserver' in window)) {
    revealEls.forEach(function (el) { el.classList.add('is-in'); });
  } else {
    var revealObserver = new IntersectionObserver(
      function (entries) {
        entries.forEach(function (entry) {
          if (entry.isIntersecting) {
            entry.target.classList.add('is-in');
            revealObserver.unobserve(entry.target);
          }
        });
      },
      { rootMargin: '0px 0px -6% 0px', threshold: 0.06 }
    );
    revealEls.forEach(function (el) { revealObserver.observe(el); });
  }

  /* ------------------------------------------------------------------ */
  /* Legal dialogs                                                       */
  /* ------------------------------------------------------------------ */
  $$('[data-open-dialog]').forEach(function (btn) {
    btn.addEventListener('click', function () {
      var dialog = document.getElementById(btn.getAttribute('data-open-dialog'));
      if (dialog && typeof dialog.showModal === 'function') {
        dialog.showModal();
        document.body.classList.add('dialog-open');
      }
    });
  });
  $$('.legal-dialog').forEach(function (dialog) {
    $$('[data-close-dialog]', dialog).forEach(function (btn) {
      btn.addEventListener('click', function () { dialog.close(); });
    });
    dialog.addEventListener('click', function (e) {
      if (e.target === dialog) dialog.close();
    });
    dialog.addEventListener('close', function () {
      if (!$('.legal-dialog[open]')) document.body.classList.remove('dialog-open');
    });
  });

  /* Placeholder social links: don't jump to top */
  $$('a[data-placeholder]').forEach(function (link) {
    link.addEventListener('click', function (e) { e.preventDefault(); });
  });

  /* ------------------------------------------------------------------ */
  /* Contact form                                                        */
  /* ------------------------------------------------------------------ */
  var form = $('[data-contact-form]');
  if (form) {
    var card = form.closest('.form-card');
    var statusEl = $('[data-form-status]', card);
    var submitBtn = $('[data-submit]', form);
    var emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
    var getField = function (name) { return form.elements.namedItem(name); };

    /* Preselect enquiry type from ?type=investment|partnership|integration|general */
    var typeParam = (new URLSearchParams(window.location.search).get('type') || '').toLowerCase();
    var typeMap = {
      investment: 'et-investment',
      investor: 'et-investment',
      partnership: 'et-partnership',
      partner: 'et-partnership',
      integration: 'et-integration',
      'technology-integration': 'et-integration',
      general: 'et-general'
    };
    if (typeMap[typeParam]) {
      var preset = document.getElementById(typeMap[typeParam]);
      if (preset) preset.checked = true;
    }

    function hideStatus() {
      statusEl.classList.remove('is-error');
      statusEl.textContent = '';
    }
    function showError(message) {
      statusEl.textContent = message;
      statusEl.classList.add('is-error');
    }
    function setFieldError(name, message) {
      var input = getField(name);
      var wrap = input && input.closest('.field');
      if (!wrap) return;
      wrap.classList.toggle('is-invalid', !!message);
      var err = $('[data-error-for]', wrap);
      if (err && message) err.textContent = message;
    }

    form.addEventListener('input', function (e) {
      var wrap = e.target.closest ? e.target.closest('.field') : null;
      if (wrap && wrap.classList.contains('is-invalid')) wrap.classList.remove('is-invalid');
      hideStatus();
    });

    function validate() {
      var firstInvalid = null;
      var name = getField('name').value.trim();
      var email = getField('email').value.trim();
      var message = getField('message').value.trim();

      var nameOk = name.length >= 2;
      setFieldError('name', nameOk ? '' : 'Please enter your name.');
      if (!nameOk) firstInvalid = firstInvalid || getField('name');

      var emailOk = emailPattern.test(email);
      setFieldError('email', emailOk ? '' : 'Please enter a valid email address, like name@company.com.');
      if (!emailOk) firstInvalid = firstInvalid || getField('email');

      var messageOk = message.length >= 10;
      setFieldError('message', messageOk ? '' : 'Please include a short message (at least 10 characters).');
      if (!messageOk) firstInvalid = firstInvalid || getField('message');

      if (firstInvalid) {
        firstInvalid.focus();
        return false;
      }
      return true;
    }

    function markSent() {
      card.classList.add('is-sent');
      hideStatus();
      var success = $('[data-form-success]', card);
      if (success) {
        success.setAttribute('tabindex', '-1');
        success.focus({ preventScroll: true });
      }
      card.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'center' });
    }

    form.addEventListener('submit', function (e) {
      e.preventDefault();
      hideStatus();

      // Honeypot: silently accept bot submissions without storing them
      if (getField('website') && getField('website').value) {
        markSent();
        return;
      }
      if (!validate()) return;

      var typeInput = form.querySelector('input[name="enquiryType"]:checked');
      var data = {
        name: getField('name').value.trim().slice(0, 120),
        email: getField('email').value.trim().slice(0, 160),
        company: getField('company').value.trim().slice(0, 160),
        enquiryType: typeInput ? typeInput.value : 'General Enquiry',
        message: getField('message').value.trim().slice(0, 3000)
      };

      var original = submitBtn.innerHTML;
      submitBtn.disabled = true;
      submitBtn.textContent = 'Sending…';

      var successText = $('[data-success-text]', card);
      var defaultSuccessText = successText ? successText.textContent : '';
      var mode = 'stored';
      var send;

      if (window.freepi && window.freepi.db && typeof window.freepi.db.collection === 'function') {
        // Published on FreePi Sites: store in the private enquiries inbox
        send = window.freepi.db.collection('enquiries').add(data);
      } else if (location.protocol === 'file:' || /^(localhost|127\.0\.0\.1)$/.test(location.hostname)) {
        // Local preview without a database: exercise the success state, store nothing
        send = new Promise(function (resolve) {
          window.setTimeout(function () {
            console.info('[OpenSlash] Local preview — enquiry was not stored.', data);
            resolve();
          }, 500);
        });
      } else {
        // Static hosting (e.g. Vercel): no database is attached, so open a ready-to-send
        // email draft addressed to the OpenSlash inbox
        mode = 'mailto';
        var subject = '[' + data.enquiryType + '] Website enquiry from ' + data.name;
        var body = [
          'Name: ' + data.name,
          'Email: ' + data.email,
          'Company: ' + (data.company || '—'),
          'Enquiry type: ' + data.enquiryType,
          '',
          data.message
        ].join('\r\n');
        var mailto = 'mailto:Vishalsaraswatindia@gmail.com?subject=' + encodeURIComponent(subject) + '&body=' + encodeURIComponent(body);
        send = new Promise(function (resolve) {
          window.setTimeout(function () {
            try {
              window.location.href = mailto;
            } catch (err) {
              /* ignore — the success panel still offers direct email */
            }
            resolve();
          }, 300);
        });
      }

      Promise.resolve(send)
        .then(function () {
          if (window.openslashTrack) window.openslashTrack('contact_submit', { enquiry_type: data.enquiryType, mode: mode });
          if (successText) {
            if (mode === 'mailto') {
              successText.innerHTML = 'Your email app should now open with your message ready to send. If nothing opened, email us directly at <a href="mailto:Vishalsaraswatindia@gmail.com" style="color:var(--accent-strong);font-weight:600">Vishalsaraswatindia@gmail.com</a>.';
            } else {
              successText.textContent = defaultSuccessText;
            }
          }
          if (mode === 'mailto') {
            var successTitle = $('.form-success h3', card);
            if (successTitle) successTitle.textContent = 'One last step — send the email draft.';
          }
          markSent();
        })
        .catch(function () {
          showError('Something went wrong while sending your message. Please try again, or email us directly at Vishalsaraswatindia@gmail.com.');
        })
        .then(function () {
          submitBtn.disabled = false;
          submitBtn.innerHTML = original;
        });
    });

    var resetBtn = $('[data-form-reset]', card);
    if (resetBtn) {
      resetBtn.addEventListener('click', function () {
        form.reset();
        $$('.field', form).forEach(function (f) { f.classList.remove('is-invalid'); });
        hideStatus();
        card.classList.remove('is-sent');
        var successTitle = $('.form-success h3', card);
        if (successTitle) successTitle.textContent = 'Thank you — message received.';
        var successText = $('[data-success-text]', card);
        if (successText) successText.textContent = 'We’ve received your enquiry and will reply to the email address you provided as soon as we can.';
        var nameInput = getField('name');
        if (nameInput) nameInput.focus();
      });
    }
  }
})();
