/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

/*
 * <studio-dashboard>: a Studio dashboard in another web page (CWBA-156).
 *
 *   <script src="https://helix.example.com/pentaho/content/studio-dashboards/resources/web/sdk/studio-dashboard.js"></script>
 *   <studio-dashboard server="https://helix.example.com/pentaho" path="/public/Sales/Overview.xboard"
 *                     parameters='{"territory":["[Markets].[EMEA]"]}'></studio-dashboard>
 *
 * The page's origin must be listed in the dashboards plugin's settings.xml (embed-host-origins), and the
 * user signs in with their Pentaho session, so the page must be on the same site as the server for now.
 *
 * Methods: setParameters({name: [values]}), refresh().
 * Events: "ready" and "parameterschange" (detail.parameters), "widgetclick" (detail {widget, parameter, values}).
 * Values are written as in a dashboard's address: a member's unique name, d:2004-01-01, n:5, and so on.
 *
 * Messages are read only from this element's own frame and only from the server's origin, and are posted only to
 * the server's origin.
 *
 * A site on another domain (CWBA-715) adds mode="token", and copies this file to its own site (a page there can't
 * load it from the server without a session):
 *
 *   <studio-dashboard mode="token" server="https://helix.example.com/pentaho" path="/public/Sales/Overview.xboard"></studio-dashboard>
 *
 * The element shows a button. Its click opens a small window of the server where the user signs in and allows this
 * site to show the dashboard. The server then gives this page, and only this page's origin, a short-lived one-use
 * token with the nonce this page sent; the element checks the nonce, frames the server's embed view and hands the
 * token to that frame only. The view shows the dashboard as the server renders it for that user (a PDF with the
 * dashboard's default filter values) and renews its token while it's open, up to the server's limit. Filters,
 * setParameters() and refresh() are for same-site embedding only.
 * Events: "ready" (shown), "embedend" (the token ran out or was refused: the button comes back), "embeddenied".
 */
(function () {
  'use strict';
  if (typeof window === 'undefined' || !window.customElements || window.customElements.get('studio-dashboard')) return;

  var PREFIX = 'helix:';

  function viewUrl(server, path, parameters) {
    var base = String(server || '').replace(/\/+$/, '');
    var repoPath = String(path || '')
      .split('/')
      .filter(function (s) { return s.length > 0; })
      .map(encodeURIComponent)
      .join(':');
    var hash = new URLSearchParams();
    Object.keys(parameters || {}).forEach(function (name) {
      var values = parameters[name];
      if (!Array.isArray(values)) return;
      if (!values.length) hash.append('f.' + name, '');
      values.forEach(function (v) { if (typeof v === 'string') hash.append('f.' + name, v); });
    });
    var h = hash.toString();
    return base + '/api/repos/:' + repoPath + '/xboard.view' + (h ? '#' + h : '');
  }

  function originOf(server) {
    try {
      return new URL(server, window.location.href).origin;
    } catch (e) {
      return null;
    }
  }

  function parseParameters(text) {
    if (!text) return {};
    try {
      var p = JSON.parse(text);
      return p && typeof p === 'object' && !Array.isArray(p) ? p : {};
    } catch (e) {
      return {};
    }
  }

  class StudioDashboard extends HTMLElement {
    static get observedAttributes() { return ['server', 'path', 'parameters', 'mode']; }

    constructor() {
      super();
      this._frame = null;
      this._origin = null;
      this._ready = false;
      this._queue = [];
      this._onMessage = this._onMessage.bind(this);
      this._onLoad = this._onLoad.bind(this);
    }

    connectedCallback() {
      window.addEventListener('message', this._onMessage);
      this._render();
    }

    disconnectedCallback() {
      window.removeEventListener('message', this._onMessage);
      clearInterval(this._hello);
    }

    attributeChangedCallback() {
      if (this.isConnected) this._render();
    }

    /** Sets dashboard filters: {name: [values]}; an empty list means "All". */
    setParameters(parameters) {
      this._send('setParameters', { parameters: parameters });
    }

    /** Reloads every widget's data. */
    refresh() {
      this._send('refresh', {});
    }

    _render() {
      var server = this.getAttribute('server');
      var path = this.getAttribute('path');
      if (!server || !path) return;
      this._origin = originOf(server);
      if (this.getAttribute('mode') === 'token') {
        this._renderToken();
        return;
      }
      if (this._token) {
        this._token = false;
        this._frame = null;
        this.replaceChildren();
      }
      this._ready = false;
      clearInterval(this._hello);
      if (!this._frame) {
        var f = document.createElement('iframe');
        f.title = this.getAttribute('title') || 'Dashboard';
        f.style.border = '0';
        f.style.width = '100%';
        f.style.height = this.getAttribute('height') || '600px';
        f.referrerPolicy = 'strict-origin';
        f.addEventListener('load', this._onLoad);
        this._frame = f;
        // the address goes on before the frame is in the page, so it never loads a blank page first
        f.src = viewUrl(server, path, parseParameters(this.getAttribute('parameters')));
        this.appendChild(f);
        return;
      }
      this._frame.src = viewUrl(server, path, parseParameters(this.getAttribute('parameters')));
    }

    _onLoad() {
      // The dashboard starts listening once it has loaded its settings, a little after the page loads, so say hello
      // until it answers (at most for 30 s). Only to the server's origin; never to "*".
      var self = this;
      var tries = 0;
      clearInterval(this._hello);
      var hello = function () {
        if (self._ready || ++tries > 120 || !self._frame || !self._frame.contentWindow || !self._origin) {
          clearInterval(self._hello);
          return;
        }
        self._frame.contentWindow.postMessage({ type: PREFIX + 'hello' }, self._origin);
      };
      hello();
      this._hello = setInterval(hello, 250);
    }

    _send(type, body) {
      if (this._token) return; // same-site embedding only
      var msg = Object.assign({ type: PREFIX + type }, body);
      if (!this._ready) {
        this._queue.push(msg);
        return;
      }
      this._frame.contentWindow.postMessage(msg, this._origin);
    }

    // ---- another site (CWBA-715)

    _base() {
      return String(this.getAttribute('server') || '').replace(/\/+$/, '') + '/plugin/studio-dashboards/api/embed/';
    }

    _renderToken() {
      var self = this;
      this._token = true;
      this._ready = false;
      this._launch = null;
      this._popup = null;
      this._frame = null;
      var b = document.createElement('button');
      b.type = 'button';
      b.textContent = this.getAttribute('button-label') || 'Show the dashboard';
      // a window opened from a click isn't blocked
      b.addEventListener('click', function () { self._authorize(); });
      this.replaceChildren(b);
    }

    _authorize() {
      var bytes = new Uint8Array(18);
      window.crypto.getRandomValues(bytes);
      this._nonce = Array.prototype.map.call(bytes, function (x) { return ('0' + x.toString(16)).slice(-2); }).join('');
      var q = new URLSearchParams({ path: this.getAttribute('path'), origin: window.location.origin, nonce: this._nonce });
      this._popup = window.open(this._base() + 'authorize?' + q.toString(), 'helix-embed', 'popup,width=540,height=620');
    }

    _showView() {
      var f = document.createElement('iframe');
      f.title = this.getAttribute('title') || 'Dashboard';
      f.style.border = '0';
      f.style.width = '100%';
      f.style.height = this.getAttribute('height') || '600px';
      f.referrerPolicy = 'no-referrer';
      f.src = this._base() + 'view';
      this._frame = f;
      this.replaceChildren(f);
    }

    _onTokenMessage(e) {
      if (e.origin !== this._origin) return;
      var d = e.data;
      if (!d || typeof d !== 'object' || typeof d.type !== 'string') return;
      if (this._popup && e.source === this._popup) {
        // the answer to this page's own request only
        if (d.nonce !== this._nonce) return;
        this._popup = null;
        if (d.type === 'helix-embed-launch' && typeof d.token === 'string') {
          this._launch = d.token;
          this._showView();
        } else if (d.type === 'helix-embed-denied') {
          this.dispatchEvent(new CustomEvent('embeddenied'));
        }
        return;
      }
      if (!this._frame || e.source !== this._frame.contentWindow) return;
      if (d.type === 'helix-embed-ready' && this._launch) {
        // handed over once, to the server's view in this element's frame only; not kept
        this._frame.contentWindow.postMessage({ type: 'helix-embed-launch', token: this._launch, nonce: this._nonce }, this._origin);
        this._launch = null;
      } else if (d.type === 'helix-embed-started' && d.nonce === this._nonce && !this._ready) {
        this._ready = true;
        this.dispatchEvent(new CustomEvent('ready', { detail: { parameters: {} } }));
      } else if (d.type === 'helix-embed-ended' && d.nonce === this._nonce) {
        this.dispatchEvent(new CustomEvent('embedend'));
        this._renderToken();
      }
    }

    _onMessage(e) {
      if (this._token) {
        this._onTokenMessage(e);
        return;
      }
      if (!this._frame || e.source !== this._frame.contentWindow || e.origin !== this._origin) return;
      var d = e.data;
      if (!d || typeof d !== 'object' || typeof d.type !== 'string' || d.type.indexOf(PREFIX) !== 0) return;
      var type = d.type.slice(PREFIX.length);
      if (type === 'ready') {
        clearInterval(this._hello);
        if (this._ready) return;
        this._ready = true;
        var q = this._queue;
        this._queue = [];
        for (var i = 0; i < q.length; i++) this._frame.contentWindow.postMessage(q[i], this._origin);
        this.dispatchEvent(new CustomEvent('ready', { detail: { parameters: d.parameters || {} } }));
      } else if (type === 'parametersChanged') {
        this.dispatchEvent(new CustomEvent('parameterschange', { detail: { parameters: d.parameters || {} } }));
      } else if (type === 'widgetClick') {
        this.dispatchEvent(new CustomEvent('widgetclick', { detail: { widget: d.widget, parameter: d.parameter, values: d.values || [] } }));
      } else if (type === 'resize' && typeof d.height === 'number' && !this.hasAttribute('height')) {
        this._frame.style.height = Math.max(100, Math.min(d.height, 20000)) + 'px';
      }
    }
  }

  window.customElements.define('studio-dashboard', StudioDashboard);
  window.StudioDashboardEmbed = { viewUrl: viewUrl };
})();
