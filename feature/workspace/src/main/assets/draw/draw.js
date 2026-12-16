/* Turns a drawing into static markup. Model text is data here: nothing it wrote is ever run. */
(function () {
  'use strict';

  const SERIES = {
    dark: ['#338ced', '#e76624', '#00a888', '#d28e05', '#e24d8b', '#0aac23', '#9887ef', '#eb6263'],
    light: ['#257de0', '#f47230', '#00b894', '#f2a600', '#ee7fac', '#008a17', '#6a4ce2', '#ec4647'],
  };
  const FONT = 'system-ui, sans-serif';
  const DAY = /^\d{4}-\d\d-\d\d$/;
  const MAX_NOTES = 4;

  function walk(node, visit) {
    if (Array.isArray(node)) return node.forEach((n) => walk(n, visit));
    if (node === null || typeof node !== 'object') return;
    visit(node);
    Object.values(node).forEach((n) => walk(n, visit));
  }

  function config(look) {
    const series = SERIES[look.dark ? 'dark' : 'light'];
    // Near zero recedes into the surface, so the ramps run the other way on a dark one.
    const shades = look.dark ? ['#0e3d7e', '#257de0', '#cce3fd'] : ['#cce3fd', '#257de0', '#0e3d7e'];
    const steps = look.dark ? ['#1757ac', '#cce3fd'] : ['#84b9f3', '#0e3d7e'];
    const text = { labelColor: look.muted, titleColor: look.muted, labelFontSize: 11, titleFontSize: 11, titleFontWeight: 'normal' };
    return {
      background: null,
      font: FONT,
      padding: 4,
      view: { stroke: null, continuousWidth: 220, continuousHeight: 160 },
      axis: { ...text, gridColor: look.grid, gridOpacity: 0.35, domainColor: look.grid, tickColor: look.grid, labelOverlap: true, labelLimit: 120 },
      axisX: { grid: false },
      axisY: { domain: false, ticks: false, tickCount: 5 },
      legend: { ...text, labelColor: look.ink, title: null, orient: 'top', direction: 'horizontal', columns: 3, symbolType: 'circle', labelLimit: 140 },
      header: { ...text, labelColor: look.ink },
      title: { color: look.ink, subtitleColor: look.muted, fontSize: 13, anchor: 'start' },
      range: { category: series, ordinal: steps, ramp: shades, heatmap: shades, diverging: [series[0], look.dark ? '#383838' : '#efefef', series[7]] },
      mark: { color: series[0] },
      line: { strokeWidth: 2, strokeCap: 'round', strokeJoin: 'round' },
      area: { fillOpacity: 0.28, line: false },
      bar: { cornerRadiusEnd: 3, continuousBandSize: 10 },
      point: { filled: true, size: 45, opacity: 0.8 },
      circle: { size: 45, opacity: 0.8 },
      rule: { color: look.muted },
      text: { color: look.ink, fontSize: 11 },
      arc: { stroke: look.bg, strokeWidth: 2 },
      boxplot: { size: 18, median: { color: look.ink }, rule: { color: look.muted } },
    };
  }

  /** Every name a spec may use: the columns of its data and whatever its transforms make. */
  function checkFields(spec, data) {
    const known = new Set(Object.values(data).flatMap((rows) => Object.keys(rows[0] || {})));
    const used = new Set();
    let open = false;
    walk(spec, (n) => {
      if (n.pivot || n.lookup) open = true;
      [].concat(n.as || []).forEach((a) => known.add(a));
      if (n.fold && !n.as) { known.add('key'); known.add('value'); }
      if (n.density && !n.as) { known.add('value'); known.add('density'); }
      const channels = Object.values(n.encoding || {});
      channels.flat().forEach((c) => { if (c && typeof c.field === 'string') used.add(c.field); });
    });
    const missing = [...used].filter((f) => !known.has(f) && !/[.[\\]/.test(f));
    if (!open && missing.length) throw new Error('no column ' + missing.join(', ') + '; there is ' + [...known].join(', '));
  }

  /** A layer of constants, such as a target band, would be drawn again for every row. */
  function once(spec) {
    walk(spec.layer || [], (n) => {
      if (!n.mark || n.data || n.transform) return;
      let bound = false;
      walk([n.encoding || {}, spec.encoding || {}], (c) => { if (c.field || c.aggregate) bound = true; });
      if (!bound) n.data = { values: [{}] };
    });
  }

  /** Composite marks forget the time unit and label a weekday with the year it was folded into. */
  function unitLabels(spec, h24) {
    const formats = { day: '%a', date: '%d', month: '%b', monthdate: '%d %b', hours: h24 ? '%H:00' : '%I %p', yearmonth: '%b %Y', yearmonthdate: '%d %b' };
    walk(spec, (n) => {
      if (!n.encoding) return;
      [n.encoding.x, n.encoding.y].forEach((c) => {
        if (!c || !formats[c.timeUnit] || c.axis === null || (c.axis && (c.axis.format || c.axis.labelExpr))) return;
        c.axis = { ...c.axis, format: formats[c.timeUnit], formatType: 'time' };
      });
    });
  }

  function clock24(vg) {
    const times = new Set();
    const hours = { year: '%Y', quarter: '%b', month: '%b', week: '%d %b', date: '%d %b', day: '%d %b', hours: '%H:%M', minutes: '%H:%M', seconds: '%H:%M:%S' };
    walk(vg, (n) => { if (Array.isArray(n.scales)) n.scales.forEach((s) => { if (s.type === 'time') times.add(s.name); }); });
    walk(vg, (n) => { if (Array.isArray(n.axes)) n.axes.forEach((a) => { if (times.has(a.scale) && !a.format && a.labels !== false) a.format = hours; }); });
  }

  /** A bare day is read as UTC, which west of Greenwich is the day before. */
  function localDays(spec, data) {
    const temporal = new Set();
    walk(spec, (n) => { if (n.type === 'temporal' && typeof n.field === 'string') temporal.add(n.field); });
    Object.values(data).flat().forEach((row) => temporal.forEach((f) => {
      if (typeof row[f] === 'string' && DAY.test(row[f])) row[f] += ' 00:00';
    }));
  }

  /** Two drawings on one page would otherwise share the ids of their clips and gradients. */
  function ownIds(svg, prefix) {
    const ids = new Set([...svg.matchAll(/\sid="([^"]+)"/g)].map((m) => m[1]));
    return svg.replace(/(\sid="|url\(#|url\("#|href="#)([^")]+)/g, (all, head, id) => (ids.has(id) ? head + prefix + id : all));
  }

  function fluid(svg) {
    const root = new DOMParser().parseFromString(svg, 'image/svg+xml').documentElement;
    if (root.nodeName !== 'svg') throw new Error('nothing was drawn');
    const box = (root.getAttribute('viewBox') || '').split(/[ ,]+/).map(Number);
    const width = box[2] || parseFloat(root.getAttribute('width')) || 300;
    root.removeAttribute('width');
    root.removeAttribute('height');
    root.setAttribute('style', 'display:block;margin:0 auto;width:100%;height:auto;max-width:' + Math.ceil(width) + 'px');
    return new XMLSerializer().serializeToString(root);
  }

  async function chart(part, look, width, id, notes) {
    const { vega, vegaLite } = window;
    const spec = part.spec;
    walk(spec, (n) => {
      if (!n.data) return;
      const name = n.data.name;
      if (!name || !(name in part.data)) throw new Error('data must be one of the queries: ' + Object.keys(part.data).join(', '));
      n.data = { name };
    });
    once(spec);
    checkFields(spec, part.data);
    localDays(spec, part.data);
    unitLabels(spec, look.h24);
    const faceted = ['facet', 'row', 'column'].some((c) => spec.encoding && spec.encoding[c]);
    const single = (spec.mark || spec.layer) && !faceted;
    const full = { ...spec, $schema: 'https://vega.github.io/schema/vega-lite/v6.json', datasets: part.data, config: config(look) };
    if (!full.data) full.data = { name: 'main' };
    delete full.background;
    delete full.usermeta;
    if (single) {
      full.width = width;
      full.height = Math.min(Math.max(typeof spec.height === 'number' ? spec.height : 200, 120), 520);
      full.autosize = { type: 'fit', contains: 'padding' };
    }
    const log = { level() { return this; }, error(...a) { throw new Error(a.join(' ')); }, info() { return this; }, debug() { return this; },
      warn(...a) { notes.push(a.join(' ').slice(0, 200)); return this; } };
    const compiled = vegaLite.compile(full, { logger: log }).spec;
    if (look.h24) clock24(compiled);
    const shut =() => Promise.reject(new Error('nothing can be loaded from outside'));
    const view = new vega.View(vega.parse(compiled, null, { ast: true }), {
      expr: window.vegaInterpreter.expressionInterpreter, renderer: 'none', logger: log,
      loader: { load: shut, sanitize: shut, http: shut, file: shut },
    });
    try {
      return fluid(ownIds(await view.toSVG(), id));
    } finally {
      view.finalize();
    }
  }

  async function diagram(part, look, id) {
    const mermaid = window.mermaid;
    const series = SERIES[look.dark ? 'dark' : 'light'];
    const vars = {
      darkMode: look.dark, background: look.bg, fontFamily: FONT, fontSize: '14px', textColor: look.ink, lineColor: look.muted,
      primaryColor: look.raised, primaryTextColor: look.ink, primaryBorderColor: look.accent,
      secondaryColor: look.raised, tertiaryColor: look.bg, noteBkgColor: look.raised, noteTextColor: look.ink, titleColor: look.ink,
    };
    for (let i = 0; i < 12; i++) {
      vars['pie' + (i + 1)] = series[i % 8];
      vars['cScale' + i] = look.raised;
      vars['cScaleLabel' + i] = look.ink;
      vars['cScaleInv' + i] = series[i % 8];
      vars['cScalePeer' + i] = series[i % 8];
    }
    Object.assign(vars, {
      edgeLabelBackground: look.bg, pieOpacity: '1', pieStrokeColor: look.bg, pieOuterStrokeColor: look.bg, pieSectionTextColor: look.dark ? '#ffffff' : '#191919',
      pieTitleTextSize: '15px', pieSectionTextSize: '13px', pieLegendTextSize: '13px', git0: look.raised, gitBranchLabel0: look.ink,
    });
    mermaid.initialize({
      startOnLoad: false, securityLevel: 'strict', suppressErrorRendering: true, theme: 'base', themeVariables: vars,
      themeCSS: '*{filter:none !important}[class*="section-edge"]{stroke:' + look.muted + ' !important}' +
        '[class*="mindmap-node"] text,[class*="mindmap-node"] tspan{text-anchor:start !important}',
      htmlLabels: false, flowchart: { htmlLabels: false }, maxTextSize: 20000, maxEdges: 300,
    });
    let code = part.code.replace(/%%\{[\s\S]*?\}%%/g, '').replace(/^\s*---[\s\S]*?\n---\s*\n/, '').trim();
    // A timeline splits on colons, so a clock time there needs one that only looks like it.
    if (code.startsWith('timeline')) code = code.replace(/\b(\d{1,2}):(\d\d)\b/g, '$1∶$2');
    await mermaid.parse(code);
    return fluid((await mermaid.render(id, code)).svg);
  }

  function el(tag, text) {
    const e = document.createElement(tag);
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function inline(into, text) {
    text.split(/(\*\*[^*]+\*\*|`[^`]+`|\*[^*\s][^*]*\*)/).forEach((s) => {
      if (/^\*\*.+\*\*$/.test(s)) into.append(el('b', s.slice(2, -2)));
      else if (/^`.+`$/.test(s)) into.append(el('code', s.slice(1, -1)));
      else if (/^\*.+\*$/.test(s)) into.append(el('i', s.slice(1, -1)));
      else if (s) into.append(s);
    });
    return into;
  }

  function table(columns, rows) {
    const t = el('table');
    const head = el('tr');
    const numeric = columns.map((_, i) => rows.length > 0 && rows.every((r) => r[i] === null || typeof r[i] === 'number' || /^-?\d+([.,]\d+)?%?$/.test(r[i])));
    const cell = (tag, v, i) => {
      const c = inline(el(tag), v === null || v === undefined ? '–' : String(v));
      if (numeric[i]) c.className = 'n';
      return c;
    };
    columns.forEach((c, i) => head.append(cell('th', c, i)));
    t.append(head);
    rows.forEach((r) => { const tr = el('tr'); columns.forEach((_, i) => tr.append(cell('td', r[i], i))); t.append(tr); });
    const box = el('div');
    box.className = 'wide';
    box.append(t);
    return box;
  }

  function prose(text) {
    const out = el('section');
    const lines = text.split('\n');
    const cells = (l) => l.trim().replace(/^\||\|$/g, '').split('|').map((c) => c.trim());
    let i = 0;
    while (i < lines.length) {
      const line = lines[i].trim();
      const heading = /^(#{1,4})\s+(.*)$/.exec(line);
      const item = /^([-*•]|\d+[.)])\s+/;
      if (!line || /^(-{3,}|\*{3,})$/.test(line)) {
        i++;
      } else if (heading) {
        out.append(inline(el('h' + Math.min(heading[1].length + 1, 4)), heading[2]));
        i++;
      } else if (line.startsWith('|') && /^\s*\|?[\s:|-]+\|?\s*$/.test(lines[i + 1] || '')) {
        const rows = [];
        const columns = cells(line);
        for (i += 2; i < lines.length && lines[i].trim().startsWith('|'); i++) rows.push(cells(lines[i]));
        out.append(table(columns, rows));
      } else if (item.test(line)) {
        const list = el(/^\d/.test(line) ? 'ol' : 'ul');
        for (; i < lines.length && item.test(lines[i].trim()); i++) list.append(inline(el('li'), lines[i].trim().replace(item, '')));
        out.append(list);
      } else {
        const words = [];
        for (; i < lines.length && lines[i].trim() && !/^(#{1,4}\s|\|)/.test(lines[i].trim()) && !item.test(lines[i].trim()); i++) words.push(lines[i].trim());
        if (!words.length) words.push(lines[i++].trim());
        out.append(inline(el('p'), words.join(' ')));
      }
    }
    return out.outerHTML;
  }

  async function render(job) {
    const notes = [];
    const html = [];
    for (let i = 0; i < job.parts.length; i++) {
      const p = job.parts[i];
      const id = 'd' + i + '-';
      try {
        if (p.kind === 'chart') html.push('<figure>' + (await chart(p, job.look, job.width, id, notes)) + '</figure>');
        else if (p.kind === 'diagram') html.push('<figure>' + (await diagram(p, job.look, id)) + '</figure>');
        else if (p.kind === 'table') html.push(table(p.columns, p.rows).outerHTML);
        else html.push(prose(p.text));
      } catch (e) {
        const what = job.parts.length > 1 ? p.kind + ' ' + (i + 1) + ': ' : '';
        return { ok: false, error: what + String((e && e.message) || e).slice(0, 400) };
      }
    }
    const l = job.look;
    const style = 'body{margin:0;background:' + l.bg + ';color:' + l.ink + ';font:15px/1.45 ' + FONT + '}figure{margin:0 0 12px}' +
      'p,ul,ol{margin:0 0 10px}ul,ol{padding-left:20px}h2,h3,h4{margin:14px 0 6px;line-height:1.25}h2{font-size:19px}h3{font-size:16px}h4{font-size:15px}' +
      'section:first-child>:first-child{margin-top:0}.wide{overflow-x:auto;margin:0 0 12px}table{border-collapse:collapse;font-size:13px;min-width:60%}' +
      'th,td{text-align:left;padding:5px 10px 5px 0;border-bottom:1px solid ' + l.grid + '}th{color:' + l.muted + ';font-weight:500}' +
      '.n{text-align:right;font-variant-numeric:tabular-nums}figure,tr{break-inside:avoid}h2,h3,h4{break-after:avoid}footer{color:' + l.muted + ';font-size:11px;margin-top:16px}';
    document.head.querySelectorAll('style').forEach((s) => s.remove());
    const sheet = el('style', style);
    document.head.append(sheet);
    document.body.innerHTML = '';
    const page = el('main');
    page.style.width = job.width + 'px';
    page.innerHTML = html.join('');
    document.body.append(page);
    const height = Math.ceil(page.getBoundingClientRect().height);
    document.body.innerHTML = '';
    return { ok: true, html: html.join(''), style, height, notes: [...new Set(notes)].slice(0, MAX_NOTES) };
  }

  // One given up on may still finish; it must not be taken for the one that came after it.
  let newest = 0;
  let last = Promise.resolve();
  window.drawn = null;
  window.draw = function (job) {
    const mine = ++newest;
    window.drawn = null;
    last = last.then(() => (mine === newest ? render(job) : null)).catch((e) => ({ ok: false, error: String(e) }))
      .then((r) => { if (mine === newest) window.drawn = r; });
  };
})();
