'use strict';

// サーバーが HTML に埋め込んだ合言葉。API を呼ぶときに X-Token ヘッダーで送る
const TOKEN = document.querySelector('meta[name="app-token"]').content;
const TYPES = ['SELECT', 'INSERT', 'UPDATE', 'DELETE'];
const $ = (id) => document.getElementById(id);

const ui = {
  generation: 0,        // 読み込んだ結果の世代。読み込み直すと増える
  hits: [],             // 検索結果（サーバーの順）
  total: 0,
  selectedIdx: null,    // 選んだ文の番号（サーバー側の一覧での位置）
  detail: null,         // 選んだ文の詳細
  view: 'sql',          // sql | raw
  listView: 'statements', // statements | tables | columns | impact
  marks: [],            // 詳細に表示した一致の要素（範囲ごとの先頭）
  markPos: -1,
  searchSeq: 0,
  detailSeq: 0,
  tablesSeq: 0,
  crud: null,           // テーブル（CRUD）の表のデータ
  crudSort: { key: 'total', desc: true },
  columnsSeq: 0,
  colview: null,        // 列の使われ方の表のデータ
  colSort: { key: 'total', desc: true },
  schema: null,         // 読み込んだ文に出てくるテーブルと列（条件を組み立てるときの候補）
  appState: null,
};
const OPS = [['c', 'C', 'insert'], ['r', 'R', 'select'], ['u', 'U', 'update'], ['d', 'D', 'delete']];
const LIST_VIEWS = ['statements', 'tables', 'columns', 'impact'];
// 列を書いた句: [サーバーの名前, 表示する名前, 絞り込みの条件の名前]
const CLAUSES = [
  ['SELECT', 'SELECT', 'selcol'], ['JOIN', 'JOIN', 'join'], ['WHERE', 'WHERE', 'where'],
  ['GROUP', 'GROUP BY', 'group'], ['HAVING', 'HAVING', 'having'], ['ORDER', 'ORDER BY', 'order'],
  ['SET', 'SET', 'set'], ['VALUE', '値', 'value'], ['OTHER', 'その他', null],
];
const CLAUSE_LABEL = Object.fromEntries(CLAUSES.map(([k, label]) => [k, label]));

/** 「WHERE に」「値に」のように、英字で終わる語のあとにだけ空白を入れて助詞を付ける */
function withParticle(word, particle) {
  return word + (/[A-Za-z]$/.test(word) ? ' ' : '') + particle;
}

// ---------------------------------------------------------------- API

async function api(path, params = {}, method = 'GET') {
  const body = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null) body.append(k, String(v));
  }
  let url = '/api/' + path;
  const opts = { method, headers: { 'X-Token': TOKEN } };
  if (method === 'GET') {
    const qs = body.toString();
    if (qs) url += '?' + qs;
  } else {
    opts.body = body;
  }
  let res;
  try {
    res = await fetch(url, opts);
  } catch (e) {
    const err = new Error('アプリに接続できません。アプリが終了していないかを確かめてください。');
    err.status = 0;
    throw err;
  }
  const type = res.headers.get('Content-Type') || '';
  const data = type.includes('json') ? await res.json() : await res.text();
  if (!res.ok) {
    const err = new Error((data && data.error) || ('HTTP ' + res.status));
    err.status = res.status;
    throw err;
  }
  return data;
}

function searchParams() {
  const types = TYPES.filter((t) => typeChip(t).getAttribute('aria-pressed') === 'true');
  return {
    q: $('q').value,
    mode: currentMode(),
    case: $('opt-case').checked ? 1 : 0,
    word: $('opt-word').checked ? 1 : 0,
    ids: $('opt-ids').checked ? 1 : 0,
    types: types.join(','),
    sort: $('sort').value,
  };
}

// 名前の中の数字を数として比べる（tbl_2 を tbl_10 より前にする）
const nameCollator = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
function byName(a, b) {
  return nameCollator.compare(a.name, b.name);
}

// ---------------------------------------------------------------- 表示の部品

function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else e.setAttribute(k, v);
  }
  for (const c of children) {
    if (c !== null && c !== undefined) e.append(c);
  }
  return e;
}

let toastTimer = null;
function toast(message, isError = false) {
  const t = $('toast');
  t.textContent = message;
  t.classList.toggle('error', isError);
  t.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('show'), isError ? 6000 : 1800);
}

function setStatus(text) {
  $('status').textContent = text;
}

/** 文字列の一部に <mark> を付けて要素に入れる。ranges は [開始, 終了] の配列 */
function appendHighlighted(parent, text, ranges) {
  let pos = 0;
  for (const [s, e] of ranges || []) {
    if (s > pos) parent.append(text.slice(pos, s));
    parent.append(el('mark', { text: text.slice(s, e) }));
    pos = e;
  }
  if (pos < text.length) parent.append(text.slice(pos));
}

/** テーブル名と操作（例: users と "CU"）の小さな札。クリックすると table: の条件を足す */
function tableChip(t, clickable) {
  const ops = el('span', { class: 'ops' }, ...[...t.ops].map((o) => el('span', { class: 'op op-' + o, text: o })));
  const attrs = { class: 'tchip', title: `${t.name}（${opsTitle(t.ops)}）` };
  if (clickable) {
    attrs.role = 'button';
    attrs.tabindex = '0';
    attrs.title += '\nクリックすると、このテーブルを使う文に絞り込みます';
    attrs.onclick = (e) => { e.stopPropagation(); addFilter('table', t.name); };
    attrs.onkeydown = (e) => { if (e.key === 'Enter') { e.preventDefault(); addFilter('table', t.name); } };
  }
  return el('span', attrs, el('span', { class: 'tname', text: t.name }), ops);
}

function opsTitle(ops) {
  const names = { C: '作る', R: '読む', U: '更新する', D: '削除する' };
  return [...ops].map((o) => names[o]).join('・');
}

/** 検索欄に「名前:値」の絞り込みの条件を足して検索する。negate なら先頭に - を付ける */
function addFilter(kind, value, negate = false) {
  const v = /\s/.test(value) ? `"${value}"` : value;
  const token = `${negate ? '-' : ''}${kind}:${v}`;
  const q = $('q').value.trim();
  const terms = q ? q.split(/\s+/) : [];
  if (!terms.includes(token)) terms.push(token);
  $('q').value = terms.join(' ');
  if (currentMode() === 'regex') {
    setMode('all');
    toast('絞り込みの条件は正規表現の検索では使えないので、「すべての語」に切り替えました');
  }
  setListView('statements');
  runSearch();
}

async function copyText(text, label) {
  try {
    await navigator.clipboard.writeText(text);
    toast(label + 'をコピーしました');
  } catch (e) {
    toast('コピーできませんでした: ' + e.message, true);
  }
}

// ---------------------------------------------------------------- 読み込み

async function refreshState() {
  const s = await api('state');
  ui.appState = s;
  const list = $('recent-folders');
  list.replaceChildren(...(s.recentFolders || []).map((f) => el('option', { value: f })));
  const count = s.warnings || 0;
  $('warnings-btn').hidden = count === 0;
  $('warnings-count').textContent = count;
  if (s.generation) {
    const files = `mapper XML ${s.mapperFiles} ファイル` + (s.javaFiles ? `・Java ${s.javaFiles} ファイル` : '');
    $('loaded-at').textContent = `${files}・文 ${s.statements} 件 ／ ${s.loadedAt} に読み込み`;
  }
  return s;
}

async function startLoad(folder) {
  folder = (folder || '').trim();
  if (!folder) {
    toast('フォルダを指定してください。', true);
    $('folder').focus();
    return;
  }
  try {
    await api('load', { folder }, 'POST');
  } catch (e) {
    toast(e.message, true);
    return;
  }
  showLoading(true, '読み込みを始めています');
  await waitForLoad();
}

async function waitForLoad() {
  for (;;) {
    let s;
    try {
      s = await refreshState();
    } catch (e) {
      showLoading(false);
      toast(e.message, true);
      return;
    }
    if (!s.loading) {
      showLoading(false);
      if (s.error) {
        toast(s.error, true);
        return;
      }
      $('folder').value = s.root;
      ui.generation = s.generation;
      ui.selectedIdx = null;
      await runSearch();
      if (s.warnings) toast(`読み込みました。警告が ${s.warnings} 件あります（右上の「警告」で確認できます）`);
      return;
    }
    $('loading-text').textContent = s.progress || '読み込み中…';
    await new Promise((r) => setTimeout(r, 250));
  }
}

function showLoading(show, text) {
  $('loading').hidden = !show;
  $('load').disabled = show;
  $('browse').disabled = show;
  if (text) $('loading-text').textContent = text;
}

async function browseFolder() {
  try {
    const r = await api('choose-folder', { current: $('folder').value }, 'POST');
    if (r.folder) {
      $('folder').value = r.folder;
      await startLoad(r.folder);
    }
  } catch (e) {
    toast(e.message, true);
  }
}

// ---------------------------------------------------------------- 検索

let searchTimer = null;
function scheduleSearch(delay = 150) {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(runSearch, delay);
}

async function runSearch() {
  clearTimeout(searchTimer);
  saveHash();
  if (!ui.generation) {
    renderEmpty();
    return;
  }
  const seq = ++ui.searchSeq;
  let r;
  try {
    r = await api('search', searchParams());
  } catch (e) {
    if (seq === ui.searchSeq) toast(e.message, true);
    return;
  }
  if (seq !== ui.searchSeq) return; // あとから送った検索の結果を優先する
  if (r.generation !== ui.generation) {
    // ほかのタブで読み込み直したときは、状態を取り直す
    const s = await refreshState();
    ui.generation = s.generation || 0;
    $('folder').value = s.root || $('folder').value;
    return runSearch();
  }
  const err = $('search-error');
  if (r.error) {
    err.textContent = r.error;
    err.hidden = false;
    ui.hits = [];
    $('results').replaceChildren();
    $('results').hidden = true;
    $('crud').hidden = true;
    $('colview').hidden = true;
    $('impact').hidden = true;
    $('results-empty').replaceChildren(el('div', { text: '検索の条件を直すと、結果を表示します。' }));
    $('results-empty').hidden = false;
    $('result-summary').textContent = '';
    setStatus(r.error);
    for (const t of TYPES) typeChip(t).querySelector('.count').textContent = '';
    ui.selectedIdx = null;
    showDetail(null);
    return;
  }
  err.hidden = true;
  ui.hits = r.hits;
  ui.total = r.total;
  for (const t of TYPES) {
    typeChip(t).querySelector('.count').textContent = r.typeCounts ? r.typeCounts[t] : '';
  }
  renderResults(r);
  loadFiles();
  if (ui.listView === 'tables') loadTables();
  if (ui.listView === 'columns') loadColumns();
  if (ui.listView === 'impact') loadImpact();
}

// ---------------------------------------------------------------- テーブル（CRUD）の表

function setListView(view) {
  ui.listView = view;
  localStorage.setItem('listView', view);
  for (const b of $('list-view').querySelectorAll('button')) {
    b.setAttribute('aria-selected', String(b.dataset.list === view));
  }
  const statements = view === 'statements';
  $('crud').hidden = view !== 'tables' || !ui.generation;
  $('colview').hidden = view !== 'columns' || !ui.generation;
  $('impact').hidden = view !== 'impact' || !ui.generation;
  $('sort-label').hidden = !statements;
  $('export-btn').title = EXPORT_TITLE[view];
  if (!statements) {
    $('results').hidden = true;
    $('results-empty').hidden = true;
  } else if (ui.generation) {
    $('results').hidden = ui.hits.length === 0;
    $('results-empty').hidden = ui.hits.length > 0;
  }
}

async function loadTables() {
  if (!ui.generation) return;
  const seq = ++ui.tablesSeq;
  let r;
  try {
    r = await api('tables', searchParams());
  } catch (e) {
    if (seq === ui.tablesSeq) toast(e.message, true);
    return;
  }
  if (seq !== ui.tablesSeq || r.error) return;
  ui.crud = r;
  renderTables();
}

function renderTables() {
  const r = ui.crud;
  if (!r) return;
  $('crud').hidden = ui.listView !== 'tables';
  const summary = $('crud-summary');
  summary.replaceChildren(`一致した文 ${r.statements} 件が使うテーブル: ${r.tableCount} 個`
    + (r.truncated ? `（多い順に ${r.rows.length} 個を表示）` : ''));
  if (r.unparsed) {
    summary.append(el('br'), `うち ${r.unparsed} 件の文は構文解析できませんでした。これらの文のテーブルは、FROM などの直後の名前から推定しています。`,
      el('button', { type: 'button', class: 'linkish', text: 'その文を見る', onclick: () => addFilter('parse', 'ng') }));
  }
  const f = $('crud-filter').value.trim().toLowerCase();
  const { key, desc } = ui.crudSort;
  const rows = r.rows.filter((row) => !f || row.name.toLowerCase().includes(f));
  rows.sort((a, b) => {
    const x = key === 'name' ? byName(a, b) : a[key] - b[key];
    return (desc ? -x : x) || byName(a, b);
  });
  for (const th of document.querySelectorAll('#crud th')) {
    th.setAttribute('aria-sort', th.dataset.sort === key ? (desc ? 'descending' : 'ascending') : 'none');
  }
  const cell = (row, k, label, kind) => {
    const n = row[k];
    if (!n) return el('td', { class: 'num zero', text: '' });
    return el('td', { class: 'num' }, el('button', {
      type: 'button', class: 'count op-' + label, text: String(n),
      title: `${row.name} を${opsTitle(label)}文 ${n} 件に絞り込む（${kind}:${row.name}）`,
      onclick: () => addFilter(kind, row.name),
    }));
  };
  $('crud-body').replaceChildren(...rows.map((row) => el('tr', {},
    el('td', { class: 'name' }, el('button', {
      type: 'button', class: 'tname-btn mono', text: row.name, title: `${row.name} を使う文に絞り込む（table:${row.name}）`,
      onclick: () => addFilter('table', row.name),
    })),
    ...OPS.map(([k, label, kind]) => cell(row, k, label, kind)),
    el('td', { class: 'num total', text: String(row.total) }))));
  if (!rows.length) {
    $('crud-body').replaceChildren(el('tr', {}, el('td', { colspan: '6', class: 'none', text: 'テーブルはありません。' })));
  }
}

// ---------------------------------------------------------------- 列の使われ方の表

let columnsTimer = null;
async function loadColumns() {
  if (!ui.generation) return;
  clearTimeout(columnsTimer);
  const seq = ++ui.columnsSeq;
  ensureSchema();
  let r;
  try {
    r = await api('columns', { ...searchParams(), table: $('colview-table').value.trim() });
  } catch (e) {
    if (seq === ui.columnsSeq) toast(e.message, true);
    return;
  }
  if (seq !== ui.columnsSeq || r.error) return;
  ui.colview = r;
  renderColumns();
}

/** 「?.列」はテーブルが決まらない列。絞り込みの条件では、列の名前だけで探す */
function columnFilterValue(name) {
  return name.startsWith('?.') ? name.slice(2) : name;
}

function renderColumns() {
  const r = ui.colview;
  if (!r) return;
  $('colview').hidden = ui.listView !== 'columns';
  const table = $('colview-table').value.trim();
  const summary = $('colview-summary');
  summary.replaceChildren(`一致した文 ${r.statements} 件が使う${table ? ` ${table} の` : ''}列: ${r.columnCount} 個`
    + (r.truncated ? `（多い順に ${r.rows.length} 個を表示）` : ''));
  if (r.unparsed) {
    summary.append(el('br'), `うち ${r.unparsed} 件の文は構文解析できなかったので、列を数えていません。`,
      el('button', { type: 'button', class: 'linkish', text: 'その文を見る', onclick: () => addFilter('parse', 'ng') }));
  }
  if (r.rows.some((row) => row.name.startsWith('?.'))) {
    summary.append(el('br'), '「?.列」は、FROM と JOIN にテーブルなどを 2 つ以上書いた SELECT で、テーブルを付けずに書いた列です。');
  }
  const f = $('colview-filter').value.trim().toLowerCase();
  const { key, desc } = ui.colSort;
  const rows = r.rows.filter((row) => !f || row.name.toLowerCase().includes(f));
  rows.sort((a, b) => {
    const x = key === 'name' ? byName(a, b) : a[key] - b[key];
    return (desc ? -x : x) || byName(a, b);
  });
  for (const th of document.querySelectorAll('#colview th')) {
    th.setAttribute('aria-sort', th.dataset.sort === key ? (desc ? 'descending' : 'ascending') : 'none');
  }
  const shown = CLAUSES.filter(([k]) => k !== 'OTHER');
  const cell = (row, clause, label, kind) => {
    const n = row[clause.toLowerCase()];
    if (!n) return el('td', { class: 'num zero', text: '' });
    const value = columnFilterValue(row.name);
    return el('td', { class: 'num' }, el('button', {
      type: 'button', class: 'count clause', text: String(n),
      title: `${withParticle(label, 'に')} ${row.name} を書いた文 ${n} 件に絞り込む（${kind}:${value}）`,
      onclick: () => addFilter(kind, value),
    }));
  };
  $('colview-body').replaceChildren(...rows.map((row) => el('tr', {},
    el('td', { class: 'name' }, el('button', {
      type: 'button', class: 'tname-btn mono', text: row.name,
      title: `${row.name} を使う文に絞り込む（col:${columnFilterValue(row.name)}）`,
      onclick: () => addFilter('col', columnFilterValue(row.name)),
    })),
    ...shown.map(([k, label, kind]) => cell(row, k, label, kind)),
    el('td', { class: 'num total', text: String(row.total) }))));
  if (!rows.length) {
    $('colview-body').replaceChildren(el('tr', {}, el('td', { colspan: String(shown.length + 2), class: 'none', text: '列はありません。' })));
  }
}

// ---------------------------------------------------------------- 影響範囲

// 経路の上の端の種類。入口の種類（サーバーの CallGraph.EntryKind）のあとに、入口でないものを並べる
const IMPACT_GROUPS = [
  ['HTTP', 'API'], ['SCHEDULED', '定期実行'], ['LISTENER', 'イベント'], ['MAIN', 'main'], ['TEST', 'テスト'],
  ['NO_CALLER', '呼び出し元が見つからないメソッド'], ['DEPTH', '深さの上限でたどるのをやめたメソッド'],
];
let impactSeq = 0;

async function loadImpact() {
  if (!ui.generation) return;
  const seq = ++impactSeq;
  const body = $('impact-body');
  if (!ui.impact || ui.impact.generation !== ui.generation) {
    // はじめて調べるときは、Java のソースをすべて解析するので時間がかかる
    body.replaceChildren(el('div', { class: 'impact-loading' }, el('div', { class: 'spinner' }),
      el('div', { text: '呼び出し元をたどっています…' }),
      el('div', { class: 'note', text: 'はじめて調べるときは、Java のソースをすべて解析するので、時間がかかります。' })));
  } else {
    $('impact-summary').textContent = '呼び出し元をたどっています…';
  }
  // Markdown に書く検索の条件。結果を待つあいだに検索欄を書き換えても、調べたときの条件を書く
  const query = { q: $('q').value.trim(), types: searchParams().types };
  let r;
  try {
    r = await api('impact', { ...searchParams(), gen: ui.generation });
  } catch (e) {
    if (seq !== impactSeq) return;
    if (e.status === 409) {
      const s = await refreshState();
      ui.generation = s.generation || 0;
      return runSearch();
    }
    ui.impact = null;
    $('impact-summary').textContent = '';
    body.replaceChildren(el('div', { class: 'code-msg', text: e.message }));
    return;
  }
  if (seq !== impactSeq) return;
  r.statementByIdx = new Map(r.statements.map((s) => [s.idx, s]));
  ui.impact = r;
  ui.impactQuery = query;
  renderImpact();
}

/** 経路の上の端を、種類ごとにまとめる。テストを含めないときは、テストの入口を除く */
function impactGroups(r) {
  const withTests = $('impact-tests').checked;
  const groups = new Map(IMPACT_GROUPS.map(([k]) => [k, []]));
  for (const t of r.tops) {
    const m = r.methods[t.method];
    const kind = t.kind === 'ENTRY' ? m.entry.kind : t.kind;
    if (kind === 'TEST' && !withTests) continue;
    groups.get(kind).push(t);
  }
  return groups;
}

/**
 * Java のコードに呼び出し元が見つからない文。呼び出し元があって経路が無い文（メソッドの外からの呼び出しだけの文や、
 * 上限でたどるのをやめた文）は入れない
 */
function impactStatementsWithoutCallers(r) {
  return r.statements.filter((s) => !s.callers.length);
}

function impactLimitNote(r) {
  return `呼び出しが多いので、途中でたどるのをやめた経路があります（深さ ${r.maxDepth} 段、1 つの文からたどるメソッド `
    + `${r.maxMethods.toLocaleString()} 個、経路 ${r.maxRoutes.toLocaleString()} 本まで）。`;
}

function renderImpact() {
  const r = ui.impact;
  if (!r) return;
  $('impact').hidden = ui.listView !== 'impact';
  const groups = impactGroups(r);
  const tests = r.tops.filter((t) => t.kind === 'ENTRY' && r.methods[t.method].entry.kind === 'TEST').length;
  const counts = IMPACT_GROUPS.filter(([k]) => k !== 'NO_CALLER' && k !== 'DEPTH' && groups.get(k).length)
    .map(([k, label]) => `${label} ${groups.get(k).length}`);
  const entries = counts.length ? counts.join('、') : 'なし';
  const summary = $('impact-summary');
  summary.replaceChildren(`一致した文 ${r.statementCount} 件から呼び出し元をさかのぼりました。入口: ${entries}`
    + `。たどったメソッド: ${Object.keys(r.methods).length} 個`);
  if (tests && !$('impact-tests').checked) summary.append(el('br'), `テストの入口 ${tests} 個は表示していません。`);
  if (r.statementsTruncated) {
    summary.append(el('br'), `文が多いので、ファイルの順に先頭の ${r.statements.length} 件だけを調べました。`);
  }
  if (r.truncated) summary.append(el('br'), impactLimitNote(r));

  const body = [];
  for (const [kind, label] of IMPACT_GROUPS) {
    const tops = groups.get(kind);
    if (!tops.length) continue;
    body.push(el('h3', { class: 'imp-h', text: `${label}（${tops.length}）` }));
    body.push(el('div', { class: 'imp-tops' }, ...tops.map((t) => impactTop(r, t))));
  }
  const orphans = impactStatementsWithoutCallers(r);
  if (orphans.length) {
    body.push(el('h3', { class: 'imp-h', text: `呼び出し元が見つからない文（${orphans.length}）` }));
    body.push(el('ul', { class: 'imp-orphans' }, ...orphans.map((s) => el('li', {}, impactStatementButton(s)))));
  }
  body.push(el('h3', { class: 'imp-h', text: `文から呼び出し元へ（${r.statements.length}）` }));
  body.push(el('p', { class: 'note', text: '文を開くと、文を呼び出しているメソッドを表示します。メソッドを開くと、その呼び出し元を表示します。' }));
  body.push(el('div', { class: 'imp-tree' }, ...r.statements.map((s) => impactStatementTree(r, s))));
  if (!r.statements.length) body.push(el('p', { class: 'none', text: '検索に一致した文がありません。' }));
  $('impact-body').replaceChildren(...body);
}

/**
 * caller から callee への呼び出しで、実際に動くメソッドの候補の数。インターフェースや親クラスの型からの呼び出しで、
 * 実装が 2 個以上あれば、callee を呼ぶとは限らない
 */
function impactAlternatives(r, caller, callee) {
  let n = 0;
  for (const c of (r.methods[callee] && r.methods[callee].callers) || []) {
    if (c.method === caller) n = Math.max(n, c.alternatives || 0);
  }
  return n;
}

const IMPACT_MULTI_TIP = 'インターフェースや親クラスの型からの呼び出しです。実装が複数あるので、実際にこのメソッドを呼ぶとは限りません。';

function impactMultiBadge(n) {
  return n >= 2 ? el('span', { class: 'imp-multi', text: `実装 ${n} 個`, 'data-tip': IMPACT_MULTI_TIP }) : null;
}

/**
 * 「A → B → 文」の形の経路の文字列。実装が複数ある呼び出しは「→（実装 2 個）」と書く。
 * via（resultMap のネストした select でこの文を実行する文）があれば「A → B → via（resultMap） → 文」と書く
 */
function impactRouteText(r, path, statement, via) {
  let text = '';
  path.forEach((id, i) => {
    if (i > 0) {
      const n = impactAlternatives(r, path[i - 1], id);
      text += n >= 2 ? ` →（実装 ${n} 個） ` : ' → ';
    }
    text += r.methods[id].name;
  });
  if (via) text += ` → ${via}（resultMap）`;
  return `${text} → ${statement}`;
}

/** 経路の上の端の 1 行。開くと、そこから文までの経路を表示する */
function impactTop(r, t) {
  const m = r.methods[t.method];
  const statements = new Set(t.routes.map((route) => route.idx));
  const head = m.entry
    ? [el('span', { class: 'imp-kind', text: m.entry.kindLabel }), el('span', { class: 'imp-label mono', text: m.entry.label })]
    : [];
  return el('details', { class: 'imp-top' },
    el('summary', {},
      ...head,
      impactMethodButton(m),
      el('span', { class: 'imp-count', text: `文 ${statements.size} 件` })),
    el('ul', { class: 'imp-routes' }, ...t.routes.map((route) => {
      const s = r.statementByIdx.get(route.idx);
      const parts = [];
      route.path.forEach((id, i) => {
        if (i > 0) {
          parts.push(el('span', { class: 'imp-arrow', text: '→' }));
          const multi = impactMultiBadge(impactAlternatives(r, route.path[i - 1], id));
          if (multi) parts.push(multi);
        }
        parts.push(impactMethodButton(r.methods[id]));
      });
      if (route.via) parts.push(el('span', { class: 'imp-arrow', text: '→' }), impactViaBadge(route.via));
      parts.push(el('span', { class: 'imp-arrow', text: '→' }), impactStatementButton(s));
      return el('li', {}, ...parts);
    })));
}

const IMPACT_VIA_TIP = 'コードが呼ぶのはこの文です。この文の resultMap に書いたネストした select'
  + '（<association select="..."> など）で、右の文も実行します。';

/** resultMap のネストした select で文を実行する文の印 */
function impactViaBadge(via) {
  return el('span', { class: 'imp-via mono', text: `${shortStatementId(via)}（resultMap）`, 'data-tip': `${via}\n${IMPACT_VIA_TIP}` });
}

function impactMethodButton(m, line) {
  return el('button', {
    type: 'button', class: 'imp-method mono', text: m.name,
    'data-tip': `${m.type}\n${m.file}:${line || m.line}\n押すと、このファイルを開きます（設定でエディタのコマンドを指定していれば、この行を開きます）。`,
    onclick: (e) => { e.preventDefault(); e.stopPropagation(); openMethod(m.id, line); },
  });
}

/** 文の名前を、namespace の最後の部分と id にする（com.example.UserMapper.findById → UserMapper.findById） */
function shortStatementId(fullId) {
  const parts = fullId.split('.');
  return parts.length > 2 ? parts.slice(-2).join('.') : fullId;
}

function impactStatementButton(s) {
  return el('button', {
    type: 'button', class: 'imp-stmt',
    'data-tip': `${s.fullId}\n${s.file}:${s.line}\n押すと、この文を右に表示します。`,
    onclick: (e) => { e.preventDefault(); e.stopPropagation(); select(s.idx); },
  }, el('span', { class: 'badge t-' + s.type, text: s.type }), el('span', { class: 'mono', text: ' ' + shortStatementId(s.fullId) }));
}

/** 文から呼び出し元をさかのぼる木。開いたときに、1 段ずつ作る */
function impactStatementTree(r, s) {
  const node = el('details', { class: 'imp-node' },
    el('summary', {}, impactStatementButton(s),
      el('span', { class: 'imp-count', text: s.callers.length ? `呼び出し元 ${s.callers.length}` : '呼び出し元なし' })));
  node.addEventListener('toggle', () => {
    if (!node.open || node.dataset.filled) return;
    node.dataset.filled = '1';
    const list = el('ul', { class: 'imp-children' });
    for (const c of s.callers) {
      if (c.method < 0) {
        list.append(el('li', { class: 'imp-leaf', text: `${c.file}:${c.line}（メソッドの外）` }));
      } else {
        list.append(el('li', {}, impactMethodTree(r, c.method, c.line, new Set()), c.via ? impactViaBadge(c.via) : null));
      }
    }
    if (!s.callers.length) list.append(el('li', { class: 'imp-leaf', text: 'Java のコードに呼び出し元が見つかりません。' }));
    node.append(list);
  });
  return node;
}

/** alternatives は、このメソッドを呼ぶ側から見た、実際に動くメソッドの候補の数 */
function impactMethodTree(r, id, line, ancestors, alternatives) {
  const m = r.methods[id];
  const callers = m.callers || [];
  const badge = m.entry ? el('span', { class: 'imp-kind', text: m.entry.kindLabel, 'data-tip': m.entry.label }) : null;
  const multi = impactMultiBadge(alternatives || 0);
  const where = el('span', { class: 'imp-where mono', text: `${m.file.split(/[\\/]/).pop()}:${line}` });
  if (!callers.length || ancestors.has(id)) {
    return el('div', { class: 'imp-leafnode' }, impactMethodButton(m, line), badge, multi, where,
      el('span', { class: 'imp-count', text: ancestors.has(id) ? '（くり返し）' : m.entry ? '' : '呼び出し元なし' }));
  }
  const node = el('details', { class: 'imp-node' },
    el('summary', {}, impactMethodButton(m, line), badge, multi, where,
      el('span', { class: 'imp-count', text: `呼び出し元 ${callers.length}` })));
  node.addEventListener('toggle', () => {
    if (!node.open || node.dataset.filled) return;
    node.dataset.filled = '1';
    const next = new Set(ancestors).add(id);
    node.append(el('ul', { class: 'imp-children' }, ...callers.map((c) => el('li', {},
      r.methods[c.method] ? impactMethodTree(r, c.method, c.line, next, c.alternatives)
        : el('span', { class: 'imp-leaf', text: '（上限に来たので、たどっていません）' })))));
  });
  return node;
}

async function openMethod(id, line) {
  try {
    await api('open', { method: id, line: line || '', gen: ui.generation }, 'POST');
    toast('ファイルを開きました');
  } catch (e) {
    toast(e.status === 409 ? '読み込み直したので、影響範囲を調べ直してください。' : e.message, true);
  }
}

/** 影響範囲を Markdown にする。Issue やレビューのコメントに貼る */
function impactMarkdown(r) {
  const q = ui.impactQuery || {};
  const lines = ['# 影響範囲', ''];
  lines.push(`- 検索: \`${q.q || '（すべて）'}\`${q.types && q.types.split(',').length < 4 ? `（種類: ${q.types}）` : ''}`);
  lines.push(`- 一致した文: ${r.statementCount} 件${r.statementsTruncated ? `（先頭の ${r.statements.length} 件を調べた）` : ''}`);
  const groups = impactGroups(r);
  const stmt = (idx) => r.statementByIdx.get(idx);
  let multi = false;
  for (const [kind, label] of IMPACT_GROUPS) {
    const tops = groups.get(kind);
    if (!tops.length) continue;
    lines.push('', `## ${label}`, '');
    for (const t of tops) {
      const m = r.methods[t.method];
      lines.push(`- ${m.entry ? `\`${m.entry.label}\` ` : ''}${m.name}（${normPath(m.file)}:${m.line}）`);
      for (const route of t.routes) {
        const s = stmt(route.idx);
        const path = impactRouteText(r, route.path, s.fullId, route.via);
        if (path.includes('→（実装')) multi = true;
        lines.push(`  - ${s.type} \`${s.fullId}\`: ${path}`);
      }
    }
  }
  const orphans = impactStatementsWithoutCallers(r);
  if (orphans.length) {
    lines.push('', '## 呼び出し元が見つからない文', '');
    for (const s of orphans) lines.push(`- ${s.type} \`${s.fullId}\`（${normPath(s.file)}:${s.line}）`);
  }
  if (multi) lines.push('', `※「→（実装 N 個）」は、${IMPACT_MULTI_TIP}`);
  if (r.truncated) lines.push('', `※ ${impactLimitNote(r)}`);
  return lines.join('\n') + '\n';
}

// ---------------------------------------------------------------- 条件を組み立てる

/** テーブルと列の候補を取り、入力欄の候補の一覧に入れる */
async function ensureSchema() {
  if (!ui.generation || (ui.schema && ui.schema.generation === ui.generation)) return;
  let r;
  try {
    r = await api('schema');
  } catch (e) {
    return;
  }
  ui.schema = r;
  $('schema-tables').replaceChildren(...r.tables.map((t) => el('option', { value: t.name })));
  fillColumnList();
}

/** 列の候補を、「条件を組み立てる」で入れたテーブルの列にする。テーブルが空なら、すべての列 */
function fillColumnList() {
  if (!ui.schema) return;
  const table = $('b-table').value.trim().toLowerCase();
  const names = new Set();
  for (const t of ui.schema.tables) {
    const n = t.name.toLowerCase();
    if (!table || n === table || n.endsWith('.' + table)) t.columns.forEach((c) => names.add(c));
  }
  $('schema-columns').replaceChildren(...[...names].sort().slice(0, 3000).map((c) => el('option', { value: c })));
}

function builderTarget() {
  const b = $('b-target').querySelector('[aria-checked="true"]');
  return b ? b.dataset.target : 'col';
}

function setBuilderTarget(target) {
  for (const b of $('b-target').querySelectorAll('button')) {
    b.setAttribute('aria-checked', String(b.dataset.target === target));
  }
  $('b-col-field').hidden = target !== 'col';
  $('b-clauses').hidden = target !== 'col';
  $('b-ops').hidden = target !== 'table';
  updateBuilder();
}

/** 選んだ内容から、検索欄に足す条件を作る。作れなければ null */
function builderCondition() {
  const table = $('b-table').value.trim();
  const negate = $('b-negate').checked;
  if (builderTarget() === 'table') {
    if (!table) return null;
    const op = document.querySelector('input[name="b-op"]:checked').value;
    return { kind: op, value: table, negate };
  }
  const col = $('b-col').value.trim();
  if (!table && !col) return null;
  const value = table ? `${table}.${col || '*'}` : col;
  const kinds = [...$('b-clauses').querySelectorAll('input:checked')].map((i) => i.value);
  let kind = 'col';
  if (kinds.length === 1) kind = kinds[0];
  else if (kinds.length === 3 && ['where', 'join', 'having'].every((k) => kinds.includes(k))) kind = 'cond';
  else if (kinds.length > 1) kind = 'col@' + kinds.join(',');
  return { kind, value, negate };
}

const CLAUSE_NAMES = { where: 'WHERE', join: 'JOIN', having: 'HAVING', selcol: 'SELECT', group: 'GROUP BY', order: 'ORDER BY', set: 'SET', value: '書き込む値' };
const OP_NAMES = { table: '使っている', select: '読む', insert: 'に行を作る', update: 'を更新する', delete: 'から行を削除する' };

/** 選んだ内容を、探す文の説明にする */
function builderSummary() {
  const table = $('b-table').value.trim();
  const neg = $('b-negate').checked;
  if (builderTarget() === 'table') {
    if (!table) return '';
    const op = document.querySelector('input[name="b-op"]:checked').value;
    const verb = op === 'table' ? 'テーブルを使っている' : op === 'select' ? 'テーブルを読む' : `テーブル${OP_NAMES[op]}`;
    return `${table} ${verb}文${neg ? 'を除いた、残りの文' : ''}を探します。`;
  }
  const col = $('b-col').value.trim();
  if (!table && !col) return '';
  const target = table ? `${table} テーブルの${col ? ` ${col} 列` : 'どれかの列'}` : `${col} 列`;
  const kinds = [...$('b-clauses').querySelectorAll('input:checked')].map((i) => CLAUSE_NAMES[i.value]);
  const where = kinds.length === 0 ? '' : kinds.length === 1 ? withParticle(kinds[0], 'で') : `${kinds.join('・')} のどれかで`;
  const space = /^[A-Za-z]/.test(where) ? ' ' : '';
  return `${target}を${space}${where}使っている文${neg ? 'を除いた、残りの文' : ''}を探します。`;
}

/** 読み込んだ文に出てこないテーブルや列を入れたときの知らせ。なければ空 */
function builderSchemaHint() {
  if (!ui.schema) return '';
  const table = $('b-table').value.trim().toLowerCase();
  const col = builderTarget() === 'col' ? $('b-col').value.trim().toLowerCase() : '';
  const tables = ui.schema.tables.filter((t) => {
    const n = t.name.toLowerCase();
    return !table || n === table || n.endsWith('.' + table);
  });
  if (table && tables.length === 0) return `読み込んだ文に、テーブル ${$('b-table').value.trim()} は出てきません。`;
  if (col && !tables.some((t) => t.columns.some((c) => c.toLowerCase() === col))) {
    return table
      ? `読み込んだ文に、テーブル ${$('b-table').value.trim()} の列 ${$('b-col').value.trim()} は出てきません。`
      : `読み込んだ文に、列 ${$('b-col').value.trim()} は出てきません。`;
  }
  return '';
}

/** 条件を検索欄に書く形にする */
function builderToken(c) {
  return `${c.negate ? '-' : ''}${c.kind}:${/\s/.test(c.value) ? `"${c.value}"` : c.value}`;
}

let builderCountTimer = null;
let builderCountSeq = 0;

function updateBuilder() {
  $('b-summary').textContent = builderSummary();
  const c = builderCondition();
  $('b-out').textContent = c ? builderToken(c) : '';
  $('b-add').disabled = !c;
  $('b-hint').textContent = !c
    ? (builderTarget() === 'table' ? 'テーブルの名前を入れてください。' : 'テーブルか列の名前を入れてください。')
    : builderSchemaHint();
  clearTimeout(builderCountTimer);
  const seq = ++builderCountSeq;
  if (!c || !ui.generation) {
    $('b-count').textContent = '';
    return;
  }
  $('b-count').textContent = '当てはまる文を数えています…';
  builderCountTimer = setTimeout(() => countBuilder(c, seq), 250);
}

/** 組み立てた条件に当てはまる文の数と、今の検索欄と合わせたときの数を表示する */
async function countBuilder(c, seq) {
  const token = builderToken(c);
  const q = $('q').value.trim();
  const base = { ...searchParams(), mode: currentMode() === 'regex' ? 'all' : currentMode(), limit: 0 };
  try {
    const alone = await api('search', { ...base, q: token });
    const both = q && !q.split(/\s+/).includes(token) ? await api('search', { ...base, q: `${q} ${token}` }) : null;
    if (seq !== builderCountSeq) return;
    if (alone.error || (both && both.error)) {
      $('b-count').textContent = '';
      return;
    }
    let text = `当てはまる文: ${alone.total} 件`;
    if (both) text += ` ／ 今の検索欄の「${q}」と合わせると ${both.total} 件`;
    $('b-count').textContent = text;
    $('b-count').classList.toggle('zero', (both || alone).total === 0);
  } catch (e) {
    if (seq === builderCountSeq) $('b-count').textContent = '';
  }
}

function openBuilder() {
  ensureSchema().then(() => { fillColumnList(); updateBuilder(); });
  if (!$('b-target').querySelector('[aria-checked="true"]')) setBuilderTarget('col');
  updateBuilder();
  $('builder-dialog').showModal();
  $('b-table').focus();
}

function renderResults(r) {
  const list = $('results');
  // サーバーが並べ替えの指定（sort）どおりに並べてから上限で切って返す
  const hits = ui.hits;
  if (hits.length === 0) {
    $('results-empty').replaceChildren(noHitsHelp());
  }
  $('result-summary').textContent = `${r.total} 件 / 全 ${r.all} 件`;
  setStatus($('q').value.trim() ? `「${$('q').value.trim()}」に一致する文: ${r.total} 件` : `すべての文: ${r.total} 件`);

  const items = hits.map((h) => {
    const snippet = el('div', { class: 'snippet' });
    appendHighlighted(snippet, h.snippet, h.ranges);
    // 一覧の幅が狭くても文の id が読めるように、id を先に書き、namespace はクラス名だけにする
    const full = (h.namespace ? h.namespace + '.' : '') + h.id;
    const shortNs = h.namespace ? h.namespace.slice(h.namespace.lastIndexOf('.') + 1) : '';
    const fileName = h.file.split(/[\\/]/).pop();
    return el('li', { 'data-idx': h.idx, class: h.idx === ui.selectedIdx ? 'selected' : '', onclick: () => select(h.idx) },
      el('div', { class: 'r1' },
        el('span', { class: 'badge t-' + h.type, text: h.type }),
        el('span', { class: 'rid', title: full },
          el('b', { text: h.id }),
          shortNs ? el('span', { class: 'ns', text: shortNs }) : null),
        el('span', { class: 'loc', title: h.file + ':' + h.line, text: fileName + ':' + h.line })),
      snippet,
      resultTags(h));
  });
  if (r.truncated) {
    items.push(el('li', { class: 'more', text: `ほかに ${r.total - hits.length} 件あります。検索語を足して絞り込むか、CSV に出力してください。` }));
  }
  list.replaceChildren(...items);
  setListView(ui.listView);

  const stillThere = hits.some((h) => h.idx === ui.selectedIdx);
  if (stillThere) {
    loadDetail(ui.selectedIdx); // 検索語が変わったので、色を付け直す
    scrollSelectedIntoView();
  } else if (hits.length > 0) {
    select(hits[0].idx);
  } else {
    ui.selectedIdx = null;
    showDetail(null);
  }
}

const FILTER_KINDS = new Set(['table', 'select', 'insert', 'update', 'delete', 'col', 'column', 'source', 'db', 'parse', 'called', 'file',
  'where', 'join', 'cond', 'group', 'groupby', 'having', 'order', 'orderby', 'set', 'value', 'selcol']);

/**
 * 検索欄の入力のうち、含むことを求める検索語（- で始まる語と、絞り込みの条件を除く）。
 * 区切り方は SearchQuery#tokenize と同じで、"..." の中の空白では区切らない
 */
function includeTerms(q) {
  const terms = [];
  let cur = '';
  let quoted = false;
  for (const c of q) {
    if (c === '"') quoted = !quoted;
    if (/\s/.test(c) && !quoted) {
      if (cur) terms.push(cur);
      cur = '';
    } else {
      cur += c;
    }
  }
  if (cur) terms.push(cur);
  return terms.filter((t) => {
    if (t.startsWith('-') && t.length > 1) return false;
    const colon = t.indexOf(':');
    if (colon > 0 && colon < t.length - 1) {
      const kind = t.slice(0, colon).toLowerCase();
      const at = kind.indexOf('@');
      if (at >= 0 ? ['col', 'column'].includes(kind.slice(0, at)) : FILTER_KINDS.has(kind)) return false;
    }
    return t.replace(/^"|"$/g, '').trim() !== '';
  });
}

/** 一致する文が無いときの表示。絞り込みを緩める操作があれば、その操作のボタンも出す */
function noHitsHelp() {
  const box = el('div', {}, el('h3', { text: '条件に一致する文はありません' }));
  const off = TYPES.filter((t) => typeChip(t).getAttribute('aria-pressed') !== 'true');
  if (off.length) {
    box.append(el('p', {}, `文の種類 ${off.join('・')} を除いて探しています。`,
      el('button', {
        type: 'button', class: 'linkish', text: 'すべての種類で探す',
        onclick: () => { TYPES.forEach((t) => typeChip(t).setAttribute('aria-pressed', 'true')); runSearch(); },
      })));
  }
  const terms = includeTerms($('q').value);
  if (currentMode() === 'all' && terms.length > 1) {
    box.append(el('p', {}, '空白で区切った語をすべて含む文を探しています。',
      el('button', {
        type: 'button', class: 'linkish', text: 'どれかの語を含む文を探す',
        onclick: () => { setMode('any'); runSearch(); },
      })));
  }
  const on = [['opt-word', '「単語単位」'], ['opt-case', '「大文字・小文字を区別」']]
    .filter(([id]) => $(id).checked).map(([, label]) => label);
  if (on.length) {
    box.append(el('p', {}, `${on.join('と')}をオンにしています。`,
      el('button', {
        type: 'button', class: 'linkish', text: 'オフにして探す',
        onclick: () => { $('opt-word').checked = false; $('opt-case').checked = false; runSearch(); },
      })));
  }
  return box;
}

/** 一覧の 3 行目: 書いた場所、databaseId、テーブルと操作 */
function resultTags(h) {
  const row = el('div', { class: 'r3' });
  if (h.source !== 'XML') row.append(el('span', { class: 'tag src-' + h.source, text: h.sourceLabel }));
  if (h.databaseId) row.append(el('span', { class: 'tag db', text: h.databaseId, title: 'databaseId' }));
  if (h.heuristic) {
    row.append(el('span', { class: 'tag guess', text: '推定', title: '構文解析できなかったので、テーブルを FROM などの直後の名前から推定しています' }));
  }
  for (const t of h.tables) row.append(tableChip(t, false));
  return row.childNodes.length ? row : null;
}

function renderEmpty() {
  $('results').replaceChildren();
  $('results').hidden = true;
  $('result-summary').textContent = '';
  const recent = (ui.appState && ui.appState.recentFolders) || [];
  const box = el('div', {},
    el('h3', { text: 'はじめに' }),
    el('ol', {},
      el('li', { text: '上の欄に、mapper XML や mapper の Java のソースがあるフォルダのパスを入れるか、「参照…」で選ぶ' }),
      el('li', { text: '「読み込み」を押す。フォルダの下にある mapper XML と、アノテーションで SQL を書いた Java のソースをすべて読み込む' }),
      el('li', { text: '検索欄に SQL の語を入れる。「テーブル（CRUD）」でテーブルごとの操作の数を、「列の使われ方」で列を WHERE や JOIN などのどこで使うかを見られる' })));
  if (recent.length) {
    box.append(el('h3', { text: '最近読み込んだフォルダ' }),
      el('ul', { class: 'recent-list' }, ...recent.map((f) =>
        el('li', {}, el('button', { type: 'button', title: f, text: f, onclick: () => { $('folder').value = f; startLoad(f); } })))));
  }
  $('results-empty').replaceChildren(box);
  $('results-empty').hidden = false;
  $('crud').hidden = true;
  $('colview').hidden = true;
  $('impact').hidden = true;
  showDetail(null);
}

function select(idx) {
  ui.selectedIdx = idx;
  for (const li of $('results').children) {
    li.classList.toggle('selected', Number(li.dataset.idx) === idx);
  }
  scrollSelectedIntoView();
  loadDetail(idx);
}

function scrollSelectedIntoView() {
  const li = $('results').querySelector('li.selected');
  if (!li) return;
  const list = $('results');
  const top = li.getBoundingClientRect().top - list.getBoundingClientRect().top + list.scrollTop;
  if (top < list.scrollTop) list.scrollTop = top;
  else if (top + li.offsetHeight > list.scrollTop + list.clientHeight) {
    list.scrollTop = top + li.offsetHeight - list.clientHeight;
  }
}

function moveSelection(delta) {
  const items = [...$('results').querySelectorAll('li[data-idx]')];
  if (!items.length) return;
  let i = items.findIndex((li) => Number(li.dataset.idx) === ui.selectedIdx);
  i = Math.max(0, Math.min(items.length - 1, (i < 0 ? 0 : i + delta)));
  select(Number(items[i].dataset.idx));
}

// ---------------------------------------------------------------- 詳細

async function loadDetail(idx) {
  const seq = ++ui.detailSeq;
  let d;
  try {
    d = await api('statement', { idx, gen: ui.generation, ...searchParams() });
  } catch (e) {
    if (e.status === 409) {
      const s = await refreshState();
      ui.generation = s.generation || 0;
      return runSearch();
    }
    toast(e.message, true);
    return;
  }
  if (seq !== ui.detailSeq) return;
  ui.detail = d;
  showDetail(d);
}

function showDetail(d) {
  $('detail-empty').hidden = !!d;
  $('detail-body').hidden = !d;
  markCurrentFile();
  if (!d) return;
  const badge = $('d-type');
  badge.textContent = d.type;
  badge.className = 'badge t-' + d.type;
  $('d-id').textContent = d.fullId;
  $('d-source').textContent = d.sourceLabel;
  $('d-source').className = 'tag src-' + d.source;
  $('d-db').hidden = !d.databaseId;
  $('d-db').textContent = d.databaseId ? 'databaseId: ' + d.databaseId : '';
  $('d-file').textContent = `${d.relativePath} : ${d.startLine}〜${d.endLine} 行`;
  $('d-file').title = d.file;
  $('raw-tab').textContent = d.rawLang === 'java' ? '元の Java' : '元の XML';
  renderAnalysis(d);
  renderCode(true);
}

/** 構文解析の結果（解析できたか、テーブルと操作、列）と、展開での注意を表示する */
function renderAnalysis(d) {
  const a = d.analysis;
  const box = $('d-analysis');
  let status;
  if (a.parsed && !a.failed) {
    status = el('div', { class: 'parse ok' }, a.variants > 1
      ? `構文解析: OK（choose の分岐ごとに ${a.variants} 通りの SQL を解析）` : '構文解析: OK');
  } else if (a.parsed) {
    status = el('div', { class: 'parse warn' },
      `構文解析: ${a.variants} 通りの SQL のうち ${a.failed} 通りは解析できませんでした（${a.error}）`);
  } else if (a.heuristic) {
    status = el('div', { class: 'parse ng' },
      `構文解析できませんでした（${a.error}）。テーブルは FROM などの直後の名前から推定しています。`);
  } else {
    status = el('div', { class: 'parse ng' }, a.error);
  }
  const tables = el('div', { class: 'tchips' }, el('span', { class: 'label', text: 'テーブル' }));
  if (a.tables.length) a.tables.forEach((t) => tables.append(tableChip(t, true)));
  else tables.append(el('span', { class: 'muted', text: 'なし' }));
  const parts = [status, tables];
  if (a.columns.length) {
    parts.push(el('details', { class: 'cols' },
      el('summary', { text: `参照する列（${a.columns.length}）` }),
      el('div', { class: 'col-list mono' }, ...a.columns.map((c) => {
        const where = c.clauses.map((k) => CLAUSE_LABEL[k] || k).join('・');
        const go = () => addFilter('col', columnFilterValue(c.name));
        return el('span', {
          class: 'col', role: 'button', tabindex: '0',
          title: `${withParticle(where, 'に')}書いた列\nクリックすると、この列を使う文に絞り込みます`,
          onclick: go,
          onkeydown: (e) => { if (e.key === 'Enter') { e.preventDefault(); go(); } },
        }, c.name, el('span', { class: 'clauses', text: where }));
      }))));
  }
  parts.push(renderCallers(d));
  if (d.notes.length) {
    parts.push(el('ul', { class: 'notes' }, ...d.notes.map((n) => el('li', { text: n }))));
  }
  box.replaceChildren(...parts);
}

function currentText() {
  const d = ui.detail;
  if (!d) return null;
  // ファイルを取れなかったときに、前に表示したほかのファイルをコピーしないようにする
  if (ui.view === 'file') return ui.fileData && ui.fileData.path === normPath(d.relativePath) ? ui.fileData.content : null;
  if (ui.view === 'raw') return d.raw;
  return $('opt-annotate').checked ? d.annotated : d.plain;
}

function renderCode(scrollToFirst) {
  const d = ui.detail;
  if (!d) return;
  for (const b of document.querySelectorAll('.tabs button')) {
    b.setAttribute('aria-selected', String(b.dataset.view === ui.view));
  }
  $('annotate-label').hidden = ui.view !== 'sql';
  $('copy-btn').textContent = ui.view === 'sql' ? 'SQL をコピー' : 'ソースをコピー';
  if (ui.view === 'file') {
    renderFileCode(scrollToFirst);
    return;
  }
  const t = currentText();
  let tokens;
  if (ui.view === 'sql') tokens = tokenizeSql(t.text, 0, t.text.length);
  else tokens = d.rawLang === 'java' ? tokenizeJava(t.text) : tokenizeXml(t.text);
  const firstLine = ui.view === 'raw' ? d.startLine : 1;
  const code = $('code');
  code.classList.toggle('wrap', $('opt-wrap').checked);
  code.replaceChildren(buildCodeLines(t.text, tokens, t.ranges, firstLine));
  if (ui.view === 'raw') renumberProviderLines(code);
  ui.marks = [...code.querySelectorAll('mark[data-first]')];
  ui.markPos = -1;
  $('match-nav').hidden = ui.marks.length === 0;
  code.scrollLeft = 0;
  if (ui.marks.length && scrollToFirst) {
    gotoMark(0);
  } else {
    code.scrollTop = 0;
    updateMatchPos();
  }
}

/** 文のファイルの中身を取る。同じファイルと同じ検索なら、前に取ったものを使う。取れなければ null */
async function ensureFile(path) {
  const params = searchParams();
  const key = [ui.generation, path, params.q, params.mode, params.case, params.word, params.ids, params.types].join('\u0001');
  if (ui.fileData && ui.fileKey === key) return ui.fileData;
  try {
    const r = await api('file', { ...params, path, gen: ui.generation });
    ui.fileData = r;
    ui.fileKey = key;
    return r;
  } catch (e) {
    if (e.status !== 409) toast(e.message, true);
    return null;
  }
}

/** 選んだ文のファイルの全体を表示する。ファイルの中の文ごとに、頭に文の名前の行を入れる */
async function renderFileCode(scrollToFirst) {
  const d = ui.detail;
  const code = $('code');
  const data = await ensureFile(normPath(d.relativePath));
  if (ui.detail !== d || ui.view !== 'file') return;
  ui.marks = [];
  if (!data) {
    code.replaceChildren(el('div', { class: 'code-msg', text: 'ファイルを表示できません。' }));
    $('match-nav').hidden = true;
    return;
  }
  const t = data.content;
  const tokens = data.lang === 'java' ? tokenizeJava(t.text) : tokenizeXml(t.text);
  code.classList.toggle('wrap', $('opt-wrap').checked);
  code.replaceChildren(buildCodeLines(t.text, tokens, t.ranges, 1));
  const lines = code.querySelectorAll('.line');
  let current = null;
  for (const s of data.statements) {
    const isCurrent = s.idx === ui.selectedIdx;
    for (let n = s.startLine; n <= Math.min(s.endLine, lines.length); n++) {
      lines[n - 1].classList.add(isCurrent ? 'stmt-current' : 'stmt');
    }
    const first = lines[s.startLine - 1];
    if (!first) continue;
    const label = el('button', {
      type: 'button', class: 'lens-btn',
      'data-tip': isCurrent ? '右上に表示している文です。'
        : `押すと、この文を選びます。${s.match ? '' : '\nこの文は、今の検索に一致しません。'}`,
      onclick: () => select(s.idx),
    }, el('span', { class: 'badge t-' + s.type, text: s.type }), el('span', { class: 'mono', text: ' ' + s.id }),
    s.match ? null : el('span', { class: 'lens-note', text: '（検索に一致しない文）' }));
    const lens = el('div', { class: 'line lens' + (isCurrent ? ' current' : '') },
      el('span', { class: 'ln' }), el('span', { class: 'lc' }, label));
    first.before(lens);
    if (isCurrent) current = lens;
  }
  ui.marks = [...code.querySelectorAll('mark[data-first]')];
  ui.markPos = -1;
  $('match-nav').hidden = ui.marks.length === 0;
  code.scrollLeft = 0;
  updateMatchPos();
  if (scrollToFirst !== false && current) {
    code.scrollTop = current.offsetTop - code.offsetTop - 8;
  } else if (!current) {
    code.scrollTop = 0;
  }
}

/** パスの区切りを / にそろえる */
function normPath(path) {
  return path.replace(/\\/g, '/');
}

// ---------------------------------------------------------------- ファイルの一覧

let filesSeq = 0;

/** 文のあるファイルの一覧と、ファイルごとの検索に一致した文の数を取り直す */
async function loadFiles() {
  // 隠しているときは取らない。表示したときに取り直す
  if ($('files-pane').hidden) return;
  if (!ui.generation) {
    ui.files = [];
    renderFileTree();
    return;
  }
  const seq = ++filesSeq;
  let r;
  try {
    r = await api('files', searchParams());
  } catch (e) {
    return;
  }
  if (seq !== filesSeq) return;
  ui.files = r.files;
  renderFileTree();
}

function newFolder(name, path) {
  return { name, path, dirs: new Map(), files: [], total: 0, hits: 0 };
}

/** パスの一覧を、フォルダの木にする。フォルダには、中のファイルの文の数を足した数を持たせる */
function buildFileTree(files) {
  const root = newFolder('', '');
  for (const f of files) {
    const parts = f.path.split('/');
    let node = root;
    for (const p of parts.slice(0, -1)) {
      if (!node.dirs.has(p)) node.dirs.set(p, newFolder(p, node.path ? `${node.path}/${p}` : p));
      node = node.dirs.get(p);
      node.total += f.total;
      node.hits += f.hits;
    }
    node.files.push({ ...f, name: parts[parts.length - 1] });
  }
  return root;
}

/** ファイルが無く、中のフォルダが 1 つだけのフォルダは、com/example のように 1 行にまとめる */
function compactFolder(dir) {
  while (dir.files.length === 0 && dir.dirs.size === 1) {
    const [child] = dir.dirs.values();
    dir = { ...child, name: `${dir.name}/${child.name}` };
  }
  return dir;
}

function fileCountText(n) {
  return n.hits === n.total ? `文 ${n.total} 件` : `検索に一致した文 ${n.hits} 件 / 文 ${n.total} 件`;
}

function renderFileTree() {
  const tree = $('file-tree');
  const filter = $('files-filter').value.trim().toLowerCase();
  const hitsOnly = $('files-hits-only').checked;
  const files = ui.files.filter((f) => (!filter || f.path.toLowerCase().includes(filter)) && (!hitsOnly || f.hits > 0));
  const rows = [];
  const filterBtn = (path, what) => el('button', {
    type: 'button', class: 'ft-filter',
    'data-tip': `${what}の文だけを、一覧に出します。`, 'data-tip-ex': `file:${path}`,
    onclick: (e) => { e.stopPropagation(); addFilter('file', path); },
  }, '絞り込む');
  // CSP で style 属性は使えないので、字下げの深さはスクリプトから入れる
  const indent = (row, depth) => {
    row.style.setProperty('--depth', String(depth));
    return row;
  };
  const walk = (dir, depth) => {
    const dirs = [...dir.dirs.values()].map(compactFolder).sort((a, b) => nameCollator.compare(a.name, b.name));
    for (const d of dirs) {
      // ファイル名で絞り込んでいるときは、見つかったファイルが見えるように、すべて開く
      // （そのあいだは開閉できない。閉じても見た目が変わらず、絞り込みをやめたときに閉じてしまうので）
      const open = !!filter || !ui.closedFolders.has(d.path);
      const toggle = () => {
        if (filter) return;
        if (ui.closedFolders.has(d.path)) ui.closedFolders.delete(d.path);
        else ui.closedFolders.add(d.path);
        localStorage.setItem('closedFolders', JSON.stringify([...ui.closedFolders]));
        renderFileTree();
      };
      rows.push(indent(el('li', {
        class: 'ft-row folder' + (d.hits ? '' : ' none'), role: 'treeitem', tabindex: '-1',
        'aria-expanded': String(open), 'data-key': 'd:' + d.path,
        'data-tip': `${d.path}\n${fileCountText(d)}`,
        onclick: toggle,
      }, el('span', { class: 'ft-caret', text: open ? '▾' : '▸' }),
      el('span', { class: 'ft-name', text: d.name }),
      filterBtn(d.path, 'このフォルダの下のファイル'),
      el('span', { class: 'ft-count', text: String(d.hits) })), depth));
      if (open) walk(d, depth + 1);
    }
    const sorted = [...dir.files].sort((a, b) => nameCollator.compare(a.name, b.name));
    for (const f of sorted) {
      const ext = f.name.slice(f.name.lastIndexOf('.') + 1).toLowerCase();
      rows.push(indent(el('li', {
        class: 'ft-row file' + (f.hits ? '' : ' none'), role: 'treeitem', tabindex: '-1',
        'data-path': f.path, 'data-key': 'f:' + f.path,
        'data-tip': `${f.path}\n${fileCountText(f)}\n押すと、ファイルの全体を右に表示します。`,
        onclick: () => showFile(f.path),
      }, el('span', { class: 'ft-icon ft-' + ext, text: ext === 'xml' ? 'X' : 'J' }),
      el('span', { class: 'ft-name', text: f.name }),
      filterBtn(f.path, 'このファイル'),
      el('span', { class: 'ft-count', text: String(f.hits) })), depth));
    }
  };
  walk(buildFileTree(files), 0);
  if (rows.length === 0) {
    rows.push(el('li', { class: 'ft-empty', text: !ui.generation
      ? 'フォルダを読み込むと、文のあるファイルを表示します。'
      : (filter || hitsOnly ? '条件に合うファイルがありません。' : '文のあるファイルがありません。') }));
  }
  // 描き直す前にフォーカスのあった行に、描き直したあともフォーカスを置く
  const focusedKey = tree.contains(document.activeElement) && document.activeElement.dataset
    ? document.activeElement.dataset.key : null;
  tree.replaceChildren(...rows);
  const hitFiles = ui.files.filter((f) => f.hits > 0).length;
  $('files-summary').textContent = ui.generation ? `${hitFiles} / ${ui.files.length}` : '';
  $('files-summary').dataset.tip = ui.generation ? `検索に一致した文のあるファイル ${hitFiles} 個 / 文のあるファイル ${ui.files.length} 個` : '';
  markCurrentFile();
  const focused = focusedKey && [...tree.querySelectorAll('.ft-row')].find((li) => li.dataset.key === focusedKey);
  if (focused) {
    setTreeFocus(focused);
    focused.focus();
  }
}

/** 右に表示している文のファイルに、一覧で印を付ける */
function markCurrentFile() {
  const path = ui.detail ? normPath(ui.detail.relativePath) : null;
  const tree = $('file-tree');
  for (const li of tree.querySelectorAll('.ft-row.file')) {
    li.classList.toggle('current', li.dataset.path === path);
  }
  // Tab で一覧に入ったときは、表示しているファイルの行（無ければ先頭の行）に止まる
  if (!tree.querySelector('.ft-row[tabindex="0"]') || !tree.contains(document.activeElement)) {
    const row = tree.querySelector('.ft-row.current') || tree.querySelector('.ft-row');
    if (row) setTreeFocus(row);
  }
}

/** ファイルの一覧で、Tab で止まる行を 1 つにする */
function setTreeFocus(row) {
  for (const li of $('file-tree').querySelectorAll('.ft-row[tabindex="0"]')) li.tabIndex = -1;
  row.tabIndex = 0;
}

/** ファイルの一覧のキー操作。↑ ↓ で行を移り、→ ← でフォルダを開け閉めし、Enter で開く */
function fileTreeKeydown(e) {
  const row = e.target;
  if (!row.classList || !row.classList.contains('ft-row')) return;
  const rows = [...$('file-tree').querySelectorAll('.ft-row')];
  const i = rows.indexOf(row);
  const folder = row.classList.contains('folder');
  const open = row.getAttribute('aria-expanded') === 'true';
  let next = null;
  switch (e.key) {
    case 'ArrowDown': next = rows[i + 1]; break;
    case 'ArrowUp': next = rows[i - 1]; break;
    case 'Home': next = rows[0]; break;
    case 'End': next = rows[rows.length - 1]; break;
    case 'ArrowRight':
      if (folder && !open) row.click();
      else if (folder) next = rows[i + 1];
      break;
    case 'ArrowLeft':
      if (folder && open) row.click();
      break;
    case 'Enter':
    case ' ':
      row.click();
      break;
    default:
      return;
  }
  e.preventDefault();
  if (next) {
    setTreeFocus(next);
    next.focus();
  }
}

/** ファイルの全体を右に表示する。ファイルの中の、検索に一致した最初の文（無ければ最初の文）を選ぶ */
async function showFile(path) {
  const data = await ensureFile(path);
  if (!data || !data.statements.length) return;
  const s = data.statements.find((x) => x.match) || data.statements[0];
  ui.view = 'file';
  select(s.idx);
}

function initFilesPane() {
  ui.files = [];
  try {
    ui.closedFolders = new Set(JSON.parse(localStorage.getItem('closedFolders') || '[]'));
  } catch (e) {
    ui.closedFolders = new Set();
  }
  const setShown = (shown) => {
    $('files-pane').hidden = !shown;
    $('files-splitter').hidden = !shown;
    $('files-toggle').setAttribute('aria-pressed', String(shown));
    localStorage.setItem('filesShown', shown ? '1' : '0');
  };
  setShown(localStorage.getItem('filesShown') !== '0');
  $('files-toggle').addEventListener('click', () => {
    setShown($('files-pane').hidden);
    loadFiles();
  });
  $('files-filter').addEventListener('input', renderFileTree);
  $('file-tree').addEventListener('keydown', fileTreeKeydown);
  $('files-hits-only').addEventListener('change', renderFileTree);
  $('files-collapse').addEventListener('click', () => {
    const all = new Set();
    const walk = (dir) => {
      for (const d of dir.dirs.values()) {
        all.add(compactFolder(d).path);
        walk(d);
      }
    };
    walk(buildFileTree(ui.files));
    ui.closedFolders = all;
    localStorage.setItem('closedFolders', JSON.stringify([...all]));
    renderFileTree();
  });
  // 幅を変える
  const splitter = $('files-splitter');
  const saved = localStorage.getItem('filesWidth');
  if (saved) document.documentElement.style.setProperty('--files-w', saved);
  splitter.addEventListener('pointerdown', (ev) => {
    splitter.setPointerCapture(ev.pointerId);
    splitter.classList.add('dragging');
    const left = $('main').getBoundingClientRect().left;
    const move = (e) => {
      const px = Math.max(150, Math.min(520, e.clientX - left));
      document.documentElement.style.setProperty('--files-w', px + 'px');
    };
    const up = () => {
      splitter.classList.remove('dragging');
      splitter.removeEventListener('pointermove', move);
      localStorage.setItem('filesWidth', getComputedStyle(document.documentElement).getPropertyValue('--files-w').trim());
    };
    splitter.addEventListener('pointermove', move);
    splitter.addEventListener('pointerup', up, { once: true });
  });
  renderFileTree();
}

// ---------------------------------------------------------------- ツールチップ（マウスを乗せたときだけ出す）

const tipEl = el('div', { id: 'tip', class: 'tip', role: 'tooltip', hidden: '' });
let tipTarget = null;
let tipTimer = null;

/** 説明の文。title は、ブラウザの標準のツールチップと二重に出ないように、data-tip に移す */
function tipText(target) {
  if (target.hasAttribute('title')) {
    const t = target.getAttribute('title');
    target.removeAttribute('title');
    // 画面を描き直すときに title を入れ直すことがあるので、空になったら前の説明も消す
    if (t) {
      target.dataset.tip = t;
      // 読み上げでは、これまでどおり説明として読む
      target.setAttribute('aria-description', t);
    } else {
      delete target.dataset.tip;
      target.removeAttribute('aria-description');
    }
  }
  return target.dataset.tip;
}

function showTip(target) {
  const text = tipText(target);
  if (!text || !target.isConnected) return;
  const parts = [];
  if (target.dataset.tipTitle) parts.push(el('strong', { class: 'tip-title', text: target.dataset.tipTitle }));
  parts.push(el('div', { class: 'tip-text', text }));
  if (target.dataset.tipEx) {
    parts.push(el('div', { class: 'tip-ex' }, el('span', { class: 'tip-ex-label', text: '例' }),
      el('code', { text: target.dataset.tipEx })));
  }
  tipEl.replaceChildren(...parts);
  // モーダルのダイアログは一番手前に出るので、ダイアログの中の要素の説明は、ダイアログの中に置く
  const host = target.closest('dialog[open]') || document.body;
  if (tipEl.parentNode !== host) host.append(tipEl);
  tipEl.hidden = false;
  // 前の位置のままだと、右端に寄って幅が縮んだ状態で測るので、左上に戻してから測る
  tipEl.style.left = '0px';
  tipEl.style.top = '0px';
  const r = target.getBoundingClientRect();
  const gap = 6;
  const margin = 8;
  const w = tipEl.offsetWidth;
  const h = tipEl.offsetHeight;
  const left = Math.max(margin, Math.min(r.left, window.innerWidth - w - margin));
  let top = r.bottom + gap;
  // 下に入りきらなければ、上に出す
  if (top + h > window.innerHeight - margin && r.top - gap - h > margin) top = r.top - gap - h;
  tipEl.style.left = `${left}px`;
  tipEl.style.top = `${top}px`;
}

function hideTip() {
  clearTimeout(tipTimer);
  tipTarget = null;
  tipEl.hidden = true;
}

function initTips() {
  document.body.append(tipEl);
  // マウスのときだけ出す。タッチやペンでは出さない
  document.addEventListener('pointerover', (e) => {
    if (e.pointerType !== 'mouse') return;
    const t = e.target.closest('[data-tip], [title]');
    if (t === tipTarget) return;
    hideTip();
    if (!t || !tipText(t)) return;
    tipTarget = t;
    tipTimer = setTimeout(() => { if (tipTarget === t) showTip(t); }, 450);
  });
  document.addEventListener('pointerout', (e) => {
    if (tipTarget && !(e.relatedTarget && tipTarget.contains(e.relatedTarget))) hideTip();
  });
  document.addEventListener('pointerdown', hideTip, true);
  document.addEventListener('scroll', hideTip, true);
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape') hideTip(); }, true);
  window.addEventListener('blur', hideTip);
}

/**
 * Provider の文では、mapper のメソッドのあとに Provider のメソッドのソースを続けて表示する。
 * 区切りの行（// ---- Provider: パス:行 ----）から先は、Provider のファイルの行番号にする。
 */
function renumberProviderLines(code) {
  let next = null;
  for (const line of code.querySelectorAll('.line')) {
    const m = /^\/\/ ---- Provider: .*:(\d+) ----$/.exec(line.querySelector('.lc').textContent);
    if (m) {
      next = Number(m[1]);
      line.querySelector('.ln').textContent = '';
      line.classList.add('sep');
    } else if (next !== null) {
      line.querySelector('.ln').textContent = String(next++);
    }
  }
}

function gotoMark(pos) {
  if (!ui.marks.length) return;
  pos = (pos + ui.marks.length) % ui.marks.length;
  const code = $('code');
  code.querySelectorAll('mark.current').forEach((m) => m.classList.remove('current'));
  const range = ui.marks[pos].dataset.range;
  code.querySelectorAll(`mark[data-range="${range}"]`).forEach((m) => m.classList.add('current'));
  // scrollIntoView はページ全体も動かすことがあるので、コードの枠の中だけを動かす
  const box = code.getBoundingClientRect();
  const r = ui.marks[pos].getBoundingClientRect();
  code.scrollTop += r.top - box.top - box.height / 2 + r.height / 2;
  // 横は、一致が行の頭から見える範囲にあれば行の頭を見せ、無ければ一致の少し手前まで動かす。
  // 行番号の欄は横に動かないので、その幅を除いて考える
  const ln = code.querySelector('.ln');
  const gutter = ln ? ln.offsetWidth : 0;
  const left = r.left - box.left + code.scrollLeft;
  if (left + r.width <= code.clientWidth - 24) code.scrollLeft = 0;
  else code.scrollLeft = Math.max(0, left - gutter - 80);
  ui.markPos = pos;
  updateMatchPos();
}

function updateMatchPos() {
  $('match-pos').textContent = ui.marks.length
    ? `一致 ${ui.markPos >= 0 ? ui.markPos + 1 : '-'} / ${ui.marks.length}` : '';
}

/**
 * 字句（tokens）と一致の範囲（ranges）を重ねて、行ごとの要素を作る。
 * tokens は {s, e, c}（c は CSS のクラス）の配列で、文字列の全体を隙間なく覆う。
 */
function buildCodeLines(text, tokens, ranges, firstLine) {
  const frag = document.createDocumentFragment();
  let lineNo = firstLine;
  let lc = null;
  const newLine = () => {
    lc = el('span', { class: 'lc' });
    frag.append(el('div', { class: 'line' }, el('span', { class: 'ln', text: String(lineNo++) }), lc));
  };
  newLine();
  let ri = 0;
  const started = new Set();
  const emit = (s, e, cls, rangeIdx) => {
    // 行の区切りで分けて出す
    let pos = s;
    while (pos < e) {
      const nl = text.indexOf('\n', pos);
      const end = nl >= 0 && nl < e ? nl : e;
      if (end > pos) {
        let node = cls ? el('span', { class: cls, text: text.slice(pos, end) }) : document.createTextNode(text.slice(pos, end));
        if (rangeIdx !== null) {
          const m = el('mark', { 'data-range': rangeIdx });
          if (!started.has(rangeIdx)) {
            started.add(rangeIdx);
            m.setAttribute('data-first', '');
          }
          m.append(node);
          node = m;
        }
        lc.append(node);
      }
      if (end < e) {
        newLine();
        pos = end + 1;
      } else {
        pos = end;
      }
    }
  };
  for (const t of tokens) {
    let pos = t.s;
    while (pos < t.e) {
      while (ri < ranges.length && ranges[ri][1] <= pos) ri++;
      let end = t.e;
      let rangeIdx = null;
      if (ri < ranges.length) {
        const [rs, re] = ranges[ri];
        if (rs <= pos) {
          rangeIdx = ri;
          end = Math.min(end, re);
        } else {
          end = Math.min(end, rs);
        }
      }
      emit(pos, end, t.c, rangeIdx);
      pos = end;
    }
  }
  return frag;
}

// ---------------------------------------------------------------- 色付け

const SQL_KEYWORDS = new Set((
  'SELECT FROM WHERE AND OR NOT IN IS NULL LIKE ESCAPE BETWEEN EXISTS JOIN INNER LEFT RIGHT FULL OUTER CROSS NATURAL ' +
  'ON USING AS GROUP BY ORDER HAVING LIMIT OFFSET FETCH FIRST NEXT ROW ROWS ONLY UNION ALL DISTINCT INSERT INTO ' +
  'VALUES UPDATE SET DELETE MERGE MATCHED THEN WHEN ELSE END CASE WITH RECURSIVE ASC DESC NULLS LAST CREATE TABLE ' +
  'ALTER DROP INDEX VIEW TRUNCATE RETURNING OVER PARTITION COUNT SUM AVG MIN MAX COALESCE NVL CAST INTERVAL TRUE ' +
  'FALSE FOR LOCK SHARE NOWAIT SKIP LOCKED DUAL ROWNUM CONNECT PRIOR START MINUS INTERSECT EXCEPT LATERAL ANY SOME ' +
  'DEFAULT CONFLICT DO NOTHING DUPLICATE KEY IGNORE REPLACE TOP').split(' '));

const SQL_RE = /(\/\*[\s\S]*?(?:\*\/|$))|(--[^\n]*)|('(?:[^']|'')*'?)|(#\{[^}]*\}?)|(\$\{[^}]*\}?)|(&[#\w]+;)|(\d+(?:\.\d+)?)(?![\p{L}\p{N}_])|([\p{L}_][\p{L}\p{N}_$]*)|(\s+)|([\s\S])/uy;
const ANNOTATION_RE = /^\/\*(?:IF |END (?:IF|INCLUDE|CHOOSE|FOREACH)\*\/|INCLUDE |CHOOSE\*\/|WHEN |OTHERWISE\*\/|FOREACH|BIND |SELECTKEY)/;

/** SQL を字句に分ける。text の start から end までを対象にする */
function tokenizeSql(text, start, end) {
  const tokens = [];
  const push = (s, e, c) => {
    const last = tokens[tokens.length - 1];
    if (last && last.c === c && last.e === s && c === '') last.e = e;
    else tokens.push({ s, e, c });
  };
  SQL_RE.lastIndex = start;
  while (SQL_RE.lastIndex < end) {
    const s = SQL_RE.lastIndex;
    const m = SQL_RE.exec(text);
    if (!m) break;
    let e = SQL_RE.lastIndex;
    if (e > end) {
      e = end;
      SQL_RE.lastIndex = end;
    }
    let c = '';
    if (m[1]) c = ANNOTATION_RE.test(m[1]) ? 'a' : (m[1].startsWith('/*include ') ? 'aw' : 'c');
    else if (m[2]) c = 'c';
    else if (m[3]) c = 's';
    else if (m[4]) c = 'p';
    else if (m[5]) c = 'v';
    else if (m[6]) c = 'xd';
    else if (m[7]) c = 'n';
    else if (m[8]) c = SQL_KEYWORDS.has(m[8].toUpperCase()) ? 'k' : '';
    push(s, e, c);
  }
  return tokens;
}

/** mapper XML を字句に分ける。タグの外の文字は SQL として色を付ける */
function tokenizeXml(text) {
  const tokens = [];
  let pos = 0;
  const n = text.length;
  const sql = (s, e) => { if (e > s) tokens.push(...tokenizeSql(text, s, e)); };
  while (pos < n) {
    const lt = text.indexOf('<', pos);
    if (lt < 0) { sql(pos, n); break; }
    sql(pos, lt);
    if (text.startsWith('<!--', lt)) {
      const e = text.indexOf('-->', lt);
      const end = e < 0 ? n : e + 3;
      tokens.push({ s: lt, e: end, c: 'xc' });
      pos = end;
    } else if (text.startsWith('<![CDATA[', lt)) {
      tokens.push({ s: lt, e: lt + 9, c: 'xd' });
      const e = text.indexOf(']]>', lt + 9);
      const end = e < 0 ? n : e;
      sql(lt + 9, end);
      if (e >= 0) tokens.push({ s: e, e: e + 3, c: 'xd' });
      pos = e < 0 ? n : e + 3;
    } else {
      pos = tokenizeTag(text, lt, tokens);
    }
  }
  return tokens;
}

const JAVA_KEYWORDS = new Set((
  'abstract assert boolean break byte case catch char class const continue default do double else enum extends ' +
  'final finally float for goto if implements import instanceof int interface long native new package private ' +
  'protected public return short static strictfp super switch synchronized this throw throws transient try void ' +
  'volatile while var record yield sealed permits non-sealed true false null').split(' '));

const JAVA_RE = /(\/\*[\s\S]*?(?:\*\/|$))|(\/\/[^\n]*)|("""[\s\S]*?(?:"""|$))|("(?:[^"\\\n]|\\.)*"?)|('(?:[^'\\\n]|\\.)*'?)|(@[\p{L}_][\p{L}\p{N}_.]*)|(\d[\d_]*(?:\.\d+)?[lLfFdD]?)(?![\p{L}\p{N}_])|([\p{L}_$][\p{L}\p{N}_$]*)|(\s+)|([\s\S])/uy;

/** Java のソースを字句に分ける。文字列の中の SQL には色を付けない（文字列の色にする） */
function tokenizeJava(text) {
  const tokens = [];
  JAVA_RE.lastIndex = 0;
  while (JAVA_RE.lastIndex < text.length) {
    const s = JAVA_RE.lastIndex;
    const m = JAVA_RE.exec(text);
    if (!m) break;
    const e = JAVA_RE.lastIndex;
    let c = '';
    if (m[1] || m[2]) c = 'c';
    else if (m[3] || m[4] || m[5]) c = 's';
    else if (m[6]) c = 'an';
    else if (m[7]) c = 'n';
    else if (m[8]) c = JAVA_KEYWORDS.has(m[8]) ? 'k' : (/^[A-Z][A-Z0-9_]+$/.test(m[8]) && m[8].length > 1 ? 'cn' : '');
    const last = tokens[tokens.length - 1];
    if (last && last.c === c && last.e === s && c === '') last.e = e;
    else tokens.push({ s, e, c });
  }
  return tokens;
}

function tokenizeTag(text, lt, tokens) {
  const n = text.length;
  let pos = lt + 1;
  if (text[pos] === '/' || text[pos] === '?' || text[pos] === '!') pos++;
  while (pos < n && /[\w:.-]/.test(text[pos])) pos++;
  tokens.push({ s: lt, e: pos, c: 'xt' });
  while (pos < n) {
    const ch = text[pos];
    if (ch === '>') { tokens.push({ s: pos, e: pos + 1, c: 'xt' }); return pos + 1; }
    if ((ch === '/' || ch === '?') && text[pos + 1] === '>') { tokens.push({ s: pos, e: pos + 2, c: 'xt' }); return pos + 2; }
    if (ch === '"' || ch === "'") {
      const close = text.indexOf(ch, pos + 1);
      const end = close < 0 ? n : close + 1;
      tokens.push({ s: pos, e: end, c: 'xv' });
      pos = end;
    } else if (/[\w:.-]/.test(ch)) {
      const s = pos;
      while (pos < n && /[\w:.-]/.test(text[pos])) pos++;
      tokens.push({ s, e: pos, c: 'xa' });
    } else {
      tokens.push({ s: pos, e: pos + 1, c: '' });
      pos++;
    }
  }
  return pos;
}

// ---------------------------------------------------------------- 操作

/** 文を呼び出している Java のコードの一覧。押すと、そのファイルを開く（エディタを設定していれば、その行を開く） */
function renderCallers(d) {
  if (!d.callers.length) {
    return el('div', {
      class: 'muted callers-none',
      text: '呼び出し元: Java のコードには見つかりません',
      title: 'mapper の型の変数からの呼び出しと、SqlSession に文の id を文字列で渡す呼び出しを探しています。'
        + 'リフレクションや、id を組み立てて渡す呼び出しは見つけられません',
    });
  }
  return el('details', { class: 'cols callers', open: '' },
    el('summary', { text: `呼び出し元（${d.callers.length}）` }),
    el('ul', { class: 'caller-list' }, ...d.callers.map((c, i) => {
      const go = () => openCaller(i);
      return el('li', {
        role: 'button', tabindex: '0', title: `${c.relativePath}:${c.line}\nクリックすると、このファイルを開きます（設定でエディタのコマンドを指定していれば、この行を開きます）`,
        onclick: go,
        onkeydown: (e) => { if (e.key === 'Enter') { e.preventDefault(); go(); } },
      }, el('span', { class: 'where mono', text: `${c.relativePath.split(/[\\/]/).pop()}:${c.line}` }),
      el('span', { class: 'method', text: c.method }),
      c.via ? impactViaBadge(c.via) : null,
      el('code', { class: 'call', text: c.code }));
    })));
}

async function openCaller(i) {
  if (ui.selectedIdx === null) return;
  try {
    await api('open', { idx: ui.selectedIdx, gen: ui.generation, caller: i }, 'POST');
    toast('ファイルを開きました');
  } catch (e) {
    toast(e.message, true);
  }
}

async function openFile() {
  if (ui.selectedIdx === null) return;
  try {
    await api('open', { idx: ui.selectedIdx, gen: ui.generation }, 'POST');
    toast('ファイルを開きました');
  } catch (e) {
    toast(e.message, true);
  }
}

async function revealFile() {
  if (ui.selectedIdx === null) return;
  try {
    await api('reveal', { idx: ui.selectedIdx, gen: ui.generation }, 'POST');
  } catch (e) {
    toast(e.message, true);
  }
}

const EXPORT_TITLE = {
  statements: '検索に一致した文を CSV ファイルに出力します',
  tables: '表示しているテーブル（CRUD）の表を、絞り込みと並び順のまま CSV ファイルに出力します',
  columns: '表示している列の使われ方の表を、絞り込みと並び順のまま CSV ファイルに出力します',
  impact: '検索に一致した文の影響範囲を、入口から文までの呼び出しの経路ごとに 1 行で CSV ファイルに出力します',
};

/** 表示している一覧（文、テーブルの CRUD 表、列の使われ方の表）に合わせて、CSV に出力する条件を作る */
function exportParams() {
  const p = { ...searchParams(), kind: ui.listView };
  if (ui.listView === 'tables') {
    Object.assign(p, { filter: $('crud-filter').value.trim(), rowSort: ui.crudSort.key, desc: ui.crudSort.desc ? 1 : 0 });
  } else if (ui.listView === 'columns') {
    Object.assign(p, {
      table: $('colview-table').value.trim(), filter: $('colview-filter').value.trim(),
      rowSort: ui.colSort.key, desc: ui.colSort.desc ? 1 : 0,
    });
  }
  return p;
}

async function exportCsv() {
  if (!ui.generation) {
    toast('フォルダを読み込んでから出力してください。', true);
    return;
  }
  try {
    const text = await api('export', exportParams());
    const blob = new Blob([text], { type: 'text/csv;charset=utf-8' });
    const suffix = { statements: '', tables: '-crud', columns: '-columns', impact: '-impact' }[ui.listView] || '';
    const a = el('a', { href: URL.createObjectURL(blob), download: `mybatis-sql-search${suffix}-${timestamp()}.csv` });
    document.body.append(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(a.href), 10000);
  } catch (e) {
    toast(e.message, true);
  }
}

function timestamp() {
  const d = new Date();
  const p = (x) => String(x).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}`;
}

async function showWarnings() {
  let r;
  try {
    r = await api('warnings');
  } catch (e) {
    toast(e.message, true);
    return;
  }
  const dlg = $('warnings-dialog');
  const render = () => {
    const f = $('warnings-filter').value.trim().toLowerCase();
    const items = r.warnings.filter((w) => !f || w.toLowerCase().includes(f));
    $('warnings-list').replaceChildren(...items.map((w) => el('li', { text: w })));
  };
  $('warnings-filter').value = '';
  $('warnings-filter').oninput = render;
  $('warnings-copy').onclick = () => copyText(r.warnings.join('\n'), '警告');
  render();
  dlg.showModal();
}

function showSettings() {
  $('editor-command').value = (ui.appState && ui.appState.editorCommand) || '';
  $('settings-dialog').showModal();
  $('editor-command').focus();
}

async function saveSettings(ev) {
  ev.preventDefault();
  try {
    ui.appState = await api('settings', { editorCommand: $('editor-command').value }, 'POST');
    $('settings-dialog').close();
    toast('設定を保存しました');
  } catch (e) {
    toast(e.message, true);
  }
}

async function quit() {
  if (!confirm('アプリを終了しますか？\n（このタブを閉じるだけなら、アプリはタスクトレイで動き続けます）')) return;
  try {
    await api('shutdown', {}, 'POST');
  } catch (e) {
    // 終了の途中で接続が切れることがある
  }
  document.body.replaceChildren(el('div', { class: 'ended', text: 'アプリを終了しました。このタブは閉じてかまいません。' }));
}

// ---------------------------------------------------------------- 検索条件の保存（URL の # 以降）

function currentMode() {
  const b = $('mode').querySelector('[aria-checked="true"]');
  return b ? b.dataset.mode : 'all';
}

function setMode(mode) {
  for (const b of $('mode').querySelectorAll('button')) {
    b.setAttribute('aria-checked', String(b.dataset.mode === mode));
  }
}

function typeChip(type) {
  return $('types').querySelector(`[data-type="${type}"]`);
}

function saveHash() {
  const p = searchParams();
  const h = new URLSearchParams();
  if (p.q) h.set('q', p.q);
  if (p.mode !== 'all') h.set('mode', p.mode);
  for (const k of ['case', 'word', 'ids']) if (p[k]) h.set(k, '1');
  if (p.types !== TYPES.join(',')) h.set('types', p.types);
  const hash = h.toString();
  history.replaceState(null, '', location.pathname + (hash ? '#' + hash : ''));
}

function restoreHash() {
  const h = new URLSearchParams(location.hash.slice(1));
  $('q').value = h.get('q') || '';
  setMode(h.get('mode') || 'all');
  $('opt-case').checked = h.get('case') === '1';
  $('opt-word').checked = h.get('word') === '1';
  $('opt-ids').checked = h.get('ids') === '1';
  const types = h.has('types') ? h.get('types').split(',') : TYPES;
  for (const t of TYPES) typeChip(t).setAttribute('aria-pressed', String(types.includes(t)));
}

// ---------------------------------------------------------------- 一覧と詳細の幅

function initSplitter() {
  const splitter = $('splitter');
  const saved = localStorage.getItem('resultsWidth');
  if (saved) document.documentElement.style.setProperty('--results-w', saved);
  splitter.addEventListener('pointerdown', (ev) => {
    splitter.setPointerCapture(ev.pointerId);
    splitter.classList.add('dragging');
    const main = $('main').getBoundingClientRect();
    const move = (e) => {
      const pct = Math.max(20, Math.min(75, ((e.clientX - main.left) / main.width) * 100));
      document.documentElement.style.setProperty('--results-w', pct.toFixed(1) + '%');
    };
    const up = () => {
      splitter.classList.remove('dragging');
      splitter.removeEventListener('pointermove', move);
      localStorage.setItem('resultsWidth', getComputedStyle(document.documentElement).getPropertyValue('--results-w').trim());
    };
    splitter.addEventListener('pointermove', move);
    splitter.addEventListener('pointerup', up, { once: true });
  });
}

// ---------------------------------------------------------------- 初期化

function bindEvents() {
  $('folder-form').addEventListener('submit', (e) => { e.preventDefault(); startLoad($('folder').value); });
  $('browse').addEventListener('click', browseFolder);
  $('warnings-btn').addEventListener('click', showWarnings);
  $('settings-btn').addEventListener('click', showSettings);
  $('help-btn').addEventListener('click', () => $('help-dialog').showModal());
  $('quit-btn').addEventListener('click', quit);
  $('export-btn').addEventListener('click', exportCsv);
  $('settings-form').addEventListener('submit', saveSettings);
  for (const b of document.querySelectorAll('[data-preset]')) {
    b.addEventListener('click', () => { $('editor-command').value = b.dataset.preset; $('editor-command').focus(); });
  }
  for (const b of document.querySelectorAll('dialog [data-close]')) {
    b.addEventListener('click', () => b.closest('dialog').close());
  }

  $('q').addEventListener('input', () => scheduleSearch());
  $('q').addEventListener('keydown', (e) => {
    if (e.key === 'ArrowDown') { e.preventDefault(); moveSelection(1); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); moveSelection(-1); }
    else if (e.key === 'Enter') { e.preventDefault(); runSearch(); }
    else if (e.key === 'Escape' && $('q').value) { e.preventDefault(); $('q').value = ''; runSearch(); }
  });
  for (const b of $('mode').querySelectorAll('button')) {
    b.addEventListener('click', () => { setMode(b.dataset.mode); runSearch(); });
  }
  for (const id of ['opt-case', 'opt-word', 'opt-ids']) $(id).addEventListener('change', runSearch);
  for (const t of TYPES) {
    typeChip(t).addEventListener('click', (e) => {
      const chip = typeChip(t);
      if (e.ctrlKey) {
        // Ctrl を押しながらクリックすると、その種類だけにする
        for (const u of TYPES) typeChip(u).setAttribute('aria-pressed', String(u === t));
      } else {
        chip.setAttribute('aria-pressed', String(chip.getAttribute('aria-pressed') !== 'true'));
      }
      runSearch();
    });
  }
  $('sort').addEventListener('change', () => {
    localStorage.setItem('sort', $('sort').value);
    if (ui.generation) runSearch();
  });

  $('results').addEventListener('keydown', (e) => {
    if (e.key === 'ArrowDown') { e.preventDefault(); moveSelection(1); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); moveSelection(-1); }
    else if (e.key === 'Enter') { e.preventDefault(); openFile(); }
  });
  $('results').addEventListener('dblclick', (e) => { if (e.target.closest('li[data-idx]')) openFile(); });

  for (const b of document.querySelectorAll('.tabs button')) {
    b.addEventListener('click', () => { ui.view = b.dataset.view; renderCode(true); });
  }
  $('opt-annotate').addEventListener('change', () => {
    localStorage.setItem('annotate', $('opt-annotate').checked ? '1' : '0');
    renderCode(true);
  });
  $('opt-wrap').addEventListener('change', () => {
    localStorage.setItem('wrap', $('opt-wrap').checked ? '1' : '0');
    $('code').classList.toggle('wrap', $('opt-wrap').checked);
  });
  $('match-prev').addEventListener('click', () => gotoMark(ui.markPos - 1));
  $('match-next').addEventListener('click', () => gotoMark(ui.markPos + 1));
  $('open-btn').addEventListener('click', openFile);
  $('reveal-btn').addEventListener('click', revealFile);
  $('copy-btn').addEventListener('click', () => {
    const t = currentText();
    if (t) copyText(t.text, ui.view === 'sql' ? 'SQL ' : 'ソース');
  });

  for (const b of $('list-view').querySelectorAll('button')) {
    b.addEventListener('click', () => {
      setListView(b.dataset.list);
      if (b.dataset.list === 'tables') loadTables();
      if (b.dataset.list === 'columns') loadColumns();
      if (b.dataset.list === 'impact') loadImpact();
    });
  }
  $('impact-copy').addEventListener('click', () => {
    if (ui.impact) copyText(impactMarkdown(ui.impact), '影響範囲の Markdown ');
  });
  $('impact-tests').addEventListener('change', () => {
    localStorage.setItem('impactTests', $('impact-tests').checked ? '1' : '0');
    renderImpact();
  });
  $('crud-filter').addEventListener('input', renderTables);
  for (const th of document.querySelectorAll('#crud th')) {
    th.addEventListener('click', () => {
      const key = th.dataset.sort;
      ui.crudSort = { key, desc: ui.crudSort.key === key ? !ui.crudSort.desc : key !== 'name' };
      renderTables();
    });
  }
  $('colview-filter').addEventListener('input', renderColumns);
  $('colview-table').addEventListener('input', () => {
    clearTimeout(columnsTimer);
    columnsTimer = setTimeout(loadColumns, 200);
  });
  for (const th of document.querySelectorAll('#colview th')) {
    th.addEventListener('click', () => {
      const key = th.dataset.sort;
      ui.colSort = { key, desc: ui.colSort.key === key ? !ui.colSort.desc : key !== 'name' };
      renderColumns();
    });
  }

  $('builder-btn').addEventListener('click', openBuilder);
  for (const b of $('b-target').querySelectorAll('button')) {
    b.addEventListener('click', () => setBuilderTarget(b.dataset.target));
  }
  $('b-table').addEventListener('input', () => { fillColumnList(); updateBuilder(); });
  $('builder-form').addEventListener('input', updateBuilder);
  $('builder-form').addEventListener('change', updateBuilder);
  $('b-cond').addEventListener('click', () => {
    for (const i of $('b-clauses').querySelectorAll('input')) i.checked = ['where', 'join', 'having'].includes(i.value);
    updateBuilder();
  });
  $('b-clear').addEventListener('click', () => {
    for (const i of $('b-clauses').querySelectorAll('input')) i.checked = false;
    updateBuilder();
  });
  $('builder-form').addEventListener('submit', (e) => {
    const c = builderCondition();
    if (!c) {
      e.preventDefault();
      return;
    }
    addFilter(c.kind, c.value, c.negate);
  });
  $('copy-id').addEventListener('click', () => { if (ui.detail) copyText(ui.detail.fullId, 'namespace.id '); });

  document.addEventListener('keydown', (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
      e.preventDefault();
      $('q').focus();
      $('q').select();
    } else if (e.key === 'F3') {
      e.preventDefault();
      gotoMark(ui.markPos + (e.shiftKey ? -1 : 1));
    }
  });
}

async function init() {
  restoreHash();
  $('sort').value = localStorage.getItem('sort') || 'file';
  $('opt-annotate').checked = localStorage.getItem('annotate') !== '0';
  // 長い SQL の行を横にたどらなくてよいように、はじめは折り返す
  $('opt-wrap').checked = localStorage.getItem('wrap') !== '0';
  const savedView = localStorage.getItem('listView');
  ui.listView = LIST_VIEWS.includes(savedView) ? savedView : 'statements';
  for (const b of $('list-view').querySelectorAll('button')) {
    b.setAttribute('aria-selected', String(b.dataset.list === ui.listView));
  }
  $('sort-label').hidden = ui.listView !== 'statements';
  $('impact-tests').checked = localStorage.getItem('impactTests') === '1';
  bindEvents();
  initSplitter();
  initFilesPane();
  initTips();

  let s;
  try {
    s = await refreshState();
  } catch (e) {
    toast(e.message, true);
    return;
  }
  // 起動するときにフォルダを渡すと、?load= に入る
  const load = new URLSearchParams(location.search).get('load');
  if (load) {
    history.replaceState(null, '', location.pathname + location.hash);
    $('folder').value = load;
    if (!s.loading) {
      await startLoad(load);
      return;
    }
  }
  if (s.loading) {
    $('folder').value = s.loadingFolder || '';
    showLoading(true, s.progress);
    await waitForLoad();
    return;
  }
  $('folder').value = s.root || (s.recentFolders && s.recentFolders[0]) || '';
  ui.generation = s.generation || 0;
  if (ui.generation) {
    await runSearch();
  } else {
    renderEmpty();
  }
  $('q').focus();
}

init();
