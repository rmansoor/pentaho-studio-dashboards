/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

/*
 * Studio Dashboards in another site (CWBA-715): the page in the host site's frame.
 *
 * It runs only inside a frame, takes the launch token only from its parent frame (a message whose source is
 * window.parent), and remembers the parent's origin as the browser reports it. It exchanges the token for a view
 * token without cookies, renews it before it expires, and shows the dashboard as the server renders it. Tokens are
 * kept in memory only, never in a URL or in storage.
 *
 * CWBA-820: when the server offers it, the page is interactive: it asks for the dashboard's layout (widgets, titles,
 * text and the parameters a reader may change, never queries or paths), draws each data widget's rows as a table,
 * lets the reader change parameters (the values come from the server, as the user sees them) and drill down an
 * analysis by clicking a row label. Every value and drill step is checked again on the server. The PDF stays one
 * click away.
 *
 * CWBA-837: a chart widget comes with its chart, drawn on the server from the same rows with the shared chart code,
 * and is shown as an image (an SVG in an <img> runs nothing); its rows stay one click away for reading and drilling.
 * A filter that depends on others asks for its values with theirs, and the server narrows the list.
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
    filters: 'Filters',
    apply: 'Apply',
    search: 'Search',
    all: 'All',
    back: 'Back',
    drillInto: 'Show the next level for ',
    noData: 'No data.',
    tooMany: 'Too many requests. Try again shortly.',
    widgetFailed: 'This couldn’t be shown.',
    pdf: 'PDF',
    more: 'More values exist; search to narrow the list.',
    page: 'Page',
    chart: 'Chart: ',
    showData: 'Show the data',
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

    function post(path, token, body) {
      var headers = { 'X-Helix-Embed': token, 'X-Helix-Embed-Parent': state.parent };
      var init = { method: 'POST', credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer', headers: headers };
      if (body !== undefined) {
        headers['Content-Type'] = 'application/json';
        init.body = JSON.stringify(body);
      }
      return fetchFn(path, init);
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

    // ---- the interactive view (CWBA-820)

    var live = null; // { layout, params: {name: [{u, c}]}, drill: {widgetId: [steps]}, cells: {widgetId: element} }

    function el(tag, cls, text) {
      var e = doc.createElement(tag);
      if (cls) e.className = cls;
      if (text !== undefined && text !== null) e.textContent = String(text);
      return e;
    }

    function start() {
      if (state.ended || !state.token) return;
      main.setAttribute('aria-busy', 'true');
      post('layout', state.token)
        .then(function (r) {
          if (r.status === 401) return end();
          if (!r.ok) return load(); // a server without the interactive view: the PDF
          return r.json().then(function (layout) {
            if (!layout || !Array.isArray(layout.pages)) return load();
            live = { layout: layout, params: {}, drill: {}, cells: {}, page: 0, fillers: {}, charts: {} };
            (layout.parameters || []).forEach(function (p) {
              live.params[p.name] = (p.defaults || []).slice();
            });
            drawLive();
          });
        })
        .catch(function () {
          load();
        });
    }

    function asked() {
      // only what the reader changed: the server keeps the saved defaults for the rest
      var out = {};
      (live.layout.parameters || []).forEach(function (p) {
        if (p.fixed) return;
        var now = live.params[p.name] || [];
        if (JSON.stringify(now) !== JSON.stringify(p.defaults || [])) out[p.name] = now;
      });
      return out;
    }

    function drawLive() {
      var layout = live.layout;
      var bar = el('div', 'bar');
      var when = el('span', 'when', TEXT.updated + new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }));
      var again = el('button', null, TEXT.refresh);
      again.type = 'button';
      again.addEventListener('click', function () {
        loadWidgets();
      });
      var pdf = el('button', null, TEXT.pdf);
      pdf.type = 'button';
      pdf.addEventListener('click', function () {
        openPdf();
      });
      bar.append(when, again, pdf);
      var parts = [bar];
      var changeable = (layout.parameters || []).filter(function (p) {
        return !p.fixed;
      });
      if (changeable.length) parts.push(filterBar(changeable));
      if (layout.pages.length > 1) {
        var tabs = el('div', 'tabs');
        tabs.setAttribute('role', 'tablist');
        layout.pages.forEach(function (pg, i) {
          var t = el('button', 'tab', pg.title || TEXT.page + ' ' + (i + 1));
          t.type = 'button';
          t.setAttribute('role', 'tab');
          t.setAttribute('aria-selected', i === live.page ? 'true' : 'false');
          t.addEventListener('click', function () {
            live.page = i;
            drawLive();
          });
          tabs.append(t);
        });
        parts.push(tabs);
      }
      var grid = el('div', 'grid');
      live.cells = {};
      (layout.pages[live.page] || { widgets: [] }).widgets.forEach(function (w) {
        var cell = el('section', 'widget widget-' + w.type);
        if (w.title) cell.append(el('h2', 'title', w.title));
        var body = el('div', 'body');
        cell.append(body);
        if (w.type === 'text') body.append(el('p', 'text', w.text || ''));
        else if (w.type !== 'section') live.cells[w.id] = { widget: w, body: body };
        grid.append(cell);
      });
      parts.push(grid);
      main.setAttribute('aria-busy', 'false');
      main.replaceChildren.apply(main, parts);
      loadWidgets();
    }

    function filterBar(params) {
      var form = el('form', 'filters');
      form.setAttribute('aria-label', TEXT.filters);
      params.forEach(function (p) {
        var box = el('div', 'filter');
        var id = 'p-' + p.name.replace(/[^A-Za-z0-9_-]/g, '_');
        var label = el('label', null, p.label || p.name);
        label.htmlFor = id;
        box.append(label);
        var now = live.params[p.name] || [];
        if (p.type === 'date' || p.type === 'dateRange' || p.type === 'number' || p.type === 'scenario') {
          var inputs = [];
          var count = p.type === 'dateRange' ? 2 : 1;
          for (var i = 0; i < count; i++) {
            var input = el('input');
            if (i === 0) input.id = id;
            if (p.range && input.type !== 'date') {
              input.min = String(p.range.min);
              input.max = String(p.range.max);
            }
            else input.setAttribute('aria-label', (p.label || p.name) + ' 2');
            input.type = p.type === 'number' || p.type === 'scenario' ? 'number' : 'date';
            input.value = now[i] ? String(now[i].u).replace(/^n:/, '') : '';
            inputs.push(input);
            box.append(input);
          }
          var read = function () {
            live.params[p.name] = inputs
              .map(function (x) {
                return x.value;
              })
              .filter(function (v) {
                return v !== '';
              })
              .map(function (v) {
                return { u: v, c: v };
              });
          };
          inputs.forEach(function (x) {
            x.addEventListener('change', read);
          });
        } else if (p.type === 'members') {
          var search = el('input');
          search.type = 'search';
          search.placeholder = TEXT.search;
          search.setAttribute('aria-label', TEXT.search + ' ' + (p.label || p.name));
          var select = el('select');
          select.id = id;
          select.multiple = true;
          var note = el('p', 'more');
          var fill = function () {
            var ask = { param: p.name, search: search.value || '' };
            var deps = p.dependsOn || [];
            if (deps.length) {
              ask.parents = {};
              deps.forEach(function (d) {
                ask.parents[d] = live.params[d] || [];
              });
            }
            post('values', state.token, ask)
              .then(function (r) {
                if (r.status === 401) return end();
                if (!r.ok) return;
                return r.json().then(function (j) {
                  var chosen = {};
                  (live.params[p.name] || []).forEach(function (v) {
                    chosen[v.u] = true;
                  });
                  select.replaceChildren();
                  // a choice the narrowed list no longer offers is dropped (pruneSelection in cascade.ts)
                  var offered = {};
                  (j.values || []).forEach(function (v) {
                    offered[v.u] = true;
                  });
                  if (!search.value) {
                    live.params[p.name] = (live.params[p.name] || []).filter(function (v) {
                      return offered[v.u];
                    });
                  }
                  (j.values || []).forEach(function (v) {
                    var o = el('option', null, v.c);
                    o.value = v.u;
                    o.selected = !!chosen[v.u];
                    select.append(o);
                  });
                  note.textContent = j.more ? TEXT.more : '';
                });
              })
              .catch(function () {});
          };
          search.addEventListener('change', fill);
          live.fillers[p.name] = fill;
          select.addEventListener('change', function () {
            live.params[p.name] = Array.prototype.filter
              .call(select.options, function (o) {
                return o.selected;
              })
              .map(function (o) {
                return { u: o.value, c: o.textContent };
              });
            // the filters that depend on this one ask again for their values
            params.forEach(function (q) {
              if ((q.dependsOn || []).indexOf(p.name) >= 0 && live.fillers[q.name]) live.fillers[q.name]();
            });
          });
          box.append(search, select, note);
          fill();
        }
        form.append(box);
      });
      var apply = el('button', 'apply', TEXT.apply);
      apply.type = 'submit';
      form.append(apply);
      form.addEventListener('submit', function (e) {
        e.preventDefault();
        live.drill = {};
        loadWidgets();
      });
      return form;
    }

    function loadWidgets() {
      Object.keys(live.cells).forEach(loadWidget);
    }

    function loadWidget(id) {
      var cell = live.cells[id];
      if (!cell || state.ended) return;
      var body = { widget: id, params: asked() };
      if (live.drill[id] && live.drill[id].length) body.drill = live.drill[id];
      cell.body.setAttribute('aria-busy', 'true');
      post('widget', state.token, body)
        .then(function (r) {
          cell.body.setAttribute('aria-busy', 'false');
          if (r.status === 401) return end();
          if (r.status === 429) return note(cell, TEXT.tooMany);
          if (!r.ok) return note(cell, TEXT.widgetFailed);
          return r.json().then(function (j) {
            drawWidget(id, cell, j);
          });
        })
        .catch(function () {
          note(cell, TEXT.widgetFailed);
        });
    }

    function note(cell, text) {
      var old = cell.body.querySelector('.note');
      if (old) old.remove();
      var p = el('p', 'note', text);
      p.setAttribute('role', 'status');
      cell.body.prepend(p);
    }

    function drawWidget(id, cell, answer) {
      var t = answer.table || {};
      var parts = [];
      var steps = live.drill[id] || [];
      if (steps.length) {
        var crumbs = el('div', 'crumbs');
        var back = el('button', null, TEXT.back);
        back.type = 'button';
        back.addEventListener('click', function () {
          live.drill[id] = steps.slice(0, -1);
          loadWidget(id);
        });
        crumbs.append(back, el('span', null, steps.map(function (s) {
          return s.member.c;
        }).join(' › ')));
        parts.push(crumbs);
      }
      var rows = t.rows || [];
      if (!rows.length) {
        parts.push(el('p', 'none', TEXT.noData));
        cell.body.replaceChildren.apply(cell.body, parts);
        return;
      }
      if (cell.widget.type === 'kpi') {
        var first = rows[0].cells || [];
        parts.push(el('p', 'kpi', first[first.length - 1]));
        cell.body.replaceChildren.apply(cell.body, parts);
        return;
      }
      // the label columns a reader can drill: one per level on the rows, in order
      var levels = answer.levels || [];
      var labels = t.labelColumns || 0;
      var table = el('table');
      var head = el('tr');
      (t.headers || []).forEach(function (h, i) {
        var th = el('th', i < labels ? null : 'num', h);
        th.scope = 'col';
        head.append(th);
      });
      var thead = el('thead');
      thead.append(head);
      table.append(thead);
      var tbody = el('tbody');
      rows.forEach(function (row) {
        var tr = el('tr', row.kind === 'DATA' ? null : 'sum');
        (row.cells || []).forEach(function (text, i) {
          var td = el('td', i < labels ? null : 'num');
          var level = i < labels ? levels[i] : null;
          if (cell.widget.drill && level && level.drill && row.kind === 'DATA' && text && steps.length < 4) {
            var b = el('button', 'drill', text);
            b.type = 'button';
            b.setAttribute('aria-label', TEXT.drillInto + text);
            b.addEventListener('click', function () {
              live.drill[id] = steps.concat([{ from: { level: level.level }, member: { c: text } }]);
              loadWidget(id);
            });
            td.append(b);
          } else {
            td.textContent = text;
          }
          tr.append(td);
        });
        tbody.append(tr);
      });
      table.append(tbody);
      var scroll = el('div', 'scroll');
      scroll.append(table);
      if (live.charts[id]) win.URL.revokeObjectURL(live.charts[id]);
      delete live.charts[id];
      if (typeof answer.chart === 'string' && answer.chart.indexOf('<svg') === 0) {
        live.charts[id] = win.URL.createObjectURL(new Blob([answer.chart], { type: 'image/svg+xml' }));
        var img = el('img', 'chart');
        img.src = live.charts[id];
        img.alt = TEXT.chart + (cell.widget.title || '');
        parts.push(img);
        var data = el('details', 'data');
        data.append(el('summary', null, TEXT.showData), scroll);
        parts.push(data);
      } else {
        parts.push(scroll);
      }
      if (t.truncated || t.notice) parts.push(el('p', 'more', t.notice || ''));
      cell.body.replaceChildren.apply(cell.body, parts);
    }

    function openPdf() {
      post('dashboard', state.token, { params: asked() })
        .then(function (r) {
          if (r.status === 401) return end();
          if (!r.ok) return;
          return r.blob().then(function (blob) {
            if (state.url) win.URL.revokeObjectURL(state.url);
            state.url = win.URL.createObjectURL(blob);
            win.open(state.url, '_blank', 'noopener');
          });
        })
        .catch(function () {});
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
          start();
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
