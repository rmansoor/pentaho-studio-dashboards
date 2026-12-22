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
    static get observedAttributes() { return ['server', 'path', 'parameters']; }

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
      var msg = Object.assign({ type: PREFIX + type }, body);
      if (!this._ready) {
        this._queue.push(msg);
        return;
      }
      this._frame.contentWindow.postMessage(msg, this._origin);
    }

    _onMessage(e) {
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
