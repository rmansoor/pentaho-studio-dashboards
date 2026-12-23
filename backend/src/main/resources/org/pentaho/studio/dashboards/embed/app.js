/*
 * Studio Dashboards in another site (CWBA-715): the page in the host site's frame.
 *
 * It runs only inside a frame, takes the launch token only from its parent frame (a message whose source is
 * window.parent), and remembers the parent's origin as the browser reports it. It exchanges the token for a view
 * token without cookies, renews it before it expires, and shows the dashboard as the server renders it. Tokens are
 * kept in memory only, never in a URL or in storage.
 *
 * Messages to the parent, always to the site the token was issued for:
 *   {type:'helix-embed-ready'}            (to any parent: it carries nothing; the host answers with the launch token)
 *   {type:'helix-embed-started', nonce}   the token was accepted
 *   {type:'helix-embed-ended', nonce}     the token was refused or ran out: ask the user again
 */
(function (root) {
  'use strict';

  var TEXT = {
    loading: 'Loading…',
    topLevel: 'This page shows a dashboard inside another site. Open it from that site.',
    waiting: 'Waiting for the site…',
    ended: 'This embedded dashboard has expired or isn’t allowed here. Open it again from the site.',
    failed: 'The dashboard couldn’t be shown. Try again in a minute.',
    busy: 'The dashboard was just updated. Try again in a minute.',
    refresh: 'Refresh',
    updated: 'Updated ',
    open: 'Open the dashboard (PDF)',
    frame: 'Dashboard',
  };

  function start(win, doc, fetchFn) {
    var main = doc.getElementById('helix-embed');
    var state = { parent: null, nonce: null, token: null, origin: null, renew: null, url: null, ended: false };

    function setStatus(text) {
      main.setAttribute('aria-busy', 'false');
      var p = doc.createElement('p');
      p.className = 'status';
      p.setAttribute('role', 'status');
      p.textContent = text;
      main.replaceChildren(p);
    }

    function tell(type) {
      // to the token's site; before the server named it, to the parent's own origin as the browser gave it
      var to = state.origin || state.parent;
      if (to) win.parent.postMessage({ type: type, nonce: state.nonce }, to);
    }

    function end() {
      state.ended = true;
      state.token = null;
      if (state.renew) win.clearTimeout(state.renew);
      if (state.url) win.URL.revokeObjectURL(state.url);
      setStatus(TEXT.ended);
      tell('helix-embed-ended');
    }

    function post(path, token) {
      return fetchFn(path, {
        method: 'POST',
        credentials: 'omit',
        cache: 'no-store',
        referrerPolicy: 'no-referrer',
        headers: { 'X-Helix-Embed': token, 'X-Helix-Embed-Parent': state.parent },
      });
    }

    function accept(r) {
      if (!r.ok) return Promise.reject(r.status);
      return r.json().then(function (j) {
        if (typeof j.token !== 'string' || j.origin !== state.parent) return Promise.reject(401);
        state.token = j.token;
        state.origin = j.origin;
        if (j.title) doc.title = j.title;
        var seconds = Math.max(15, (Number(j.expiresIn) || 60) - 60);
        if (state.renew) win.clearTimeout(state.renew);
        state.renew = win.setTimeout(renew, seconds * 1000);
        return j;
      });
    }

    function renew() {
      if (state.ended || !state.token) return;
      post('refresh', state.token).then(accept).catch(function (status) {
        if (status === 401) end();
        else state.renew = win.setTimeout(renew, 30000);
      });
    }

    function show(blob) {
      if (state.url) win.URL.revokeObjectURL(state.url);
      state.url = win.URL.createObjectURL(blob);
      var bar = doc.createElement('div');
      bar.className = 'bar';
      var when = doc.createElement('span');
      when.className = 'when';
      when.textContent = TEXT.updated + new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
      var again = doc.createElement('button');
      again.type = 'button';
      again.textContent = TEXT.refresh;
      again.addEventListener('click', function () {
        again.disabled = true;
        load();
      });
      bar.append(when, again);
      var view = doc.createElement('object');
      view.type = 'application/pdf';
      view.data = state.url;
      view.className = 'pdf';
      view.setAttribute('aria-label', doc.title || TEXT.frame);
      var link = doc.createElement('a');
      link.href = state.url;
      link.target = '_blank';
      link.rel = 'noopener';
      link.textContent = TEXT.open;
      view.append(link);
      main.setAttribute('aria-busy', 'false');
      main.replaceChildren(bar, view);
    }

    function load() {
      if (state.ended || !state.token) return;
      main.setAttribute('aria-busy', 'true');
      post('dashboard', state.token)
        .then(function (r) {
          if (r.status === 401) return end();
          if (r.status === 429) return main.querySelector('.pdf') ? null : setStatus(TEXT.busy);
          if (!r.ok) return setStatus(TEXT.failed);
          return r.blob().then(show);
        })
        .catch(function () {
          setStatus(TEXT.failed);
        });
    }

    if (!main) return;
    if (win.parent === win) {
      setStatus(TEXT.topLevel);
      return;
    }
    setStatus(TEXT.waiting);
    win.addEventListener('message', function (e) {
      // only the frame we're in may hand us a token, and only once
      if (e.source !== win.parent || state.parent) return;
      var d = e.data;
      if (!d || typeof d !== 'object' || d.type !== 'helix-embed-launch' || typeof d.token !== 'string') return;
      state.parent = String(e.origin).toLowerCase();
      state.nonce = typeof d.nonce === 'string' ? d.nonce : null;
      setStatus(TEXT.loading);
      post('session', d.token)
        .then(accept)
        .then(function () {
          tell('helix-embed-started');
          load();
        })
        .catch(function (status) {
          if (status === 401 || status === 403) end();
          else setStatus(TEXT.failed);
        });
    });
    win.parent.postMessage({ type: 'helix-embed-ready' }, '*');
  }

  root.HelixEmbedView = { start: start, text: TEXT };
  if (!root.__HELIX_EMBED_NO_AUTOSTART__ && root.document) start(root, root.document, root.fetch.bind(root));
})(typeof window !== 'undefined' ? window : this);
