/**
 * Development only: a car screen on the PC for the Android Auto lists. The dev server adds it to
 * the page when PSY_CAR_SIM=1 (vite.config.mts); no build contains it. How to start: MOBILE.md.
 *
 * It stands in for the native side (`src-tauri/android/PsysonicMedia.kt`): asks the web view for
 * lists by node, waits 10 s, falls back to the saved copy, and plays the row that is tapped.
 * It does not replace a test in the car: no native player, no covers decoded, no real timing.
 */
const LIST_TIMEOUT_MS = 10_000;
const COPY_KEY = 'psy-car-sim-copy';
const COPY_LIMIT = 4_000_000;

const NETWORK_KEY = 'psy-car-sim-network';
/** Kept over "Restart web part": a start without a network is the case worth trying. */
const network = { delayMs: 0, down: false, ...JSON.parse(sessionStorage.getItem(NETWORK_KEY) ?? '{}') };

/** Requests to the music server; the dev server and Tauri's own calls stay as they are. */
function toServer(url) {
  const target = new URL(String(url), location.href);
  return /^https?:$/.test(target.protocol) && target.origin !== location.origin && target.hostname !== 'ipc.localhost';
}

const wait = ms => new Promise(resolve => setTimeout(resolve, ms));

const realFetch = window.fetch.bind(window);
window.fetch = async (input, init) => {
  if (toServer(input instanceof Request ? input.url : input)) {
    if (network.down) throw new TypeError('car simulator: no network');
    await wait(network.delayMs);
  }
  return realFetch(input, init);
};

const { open: realOpen, send: realSend } = XMLHttpRequest.prototype;
XMLHttpRequest.prototype.open = function open(method, url, ...rest) {
  this.psyToServer = toServer(url);
  return realOpen.call(this, method, url, ...rest);
};
XMLHttpRequest.prototype.send = function send(body) {
  if (!this.psyToServer) return realSend.call(this, body);
  if (network.down) {
    setTimeout(() => this.dispatchEvent(new ProgressEvent('error')), 0);
    return undefined;
  }
  if (network.delayMs === 0) return realSend.call(this, body);
  setTimeout(() => { if (this.readyState === 1) realSend.call(this, body); }, network.delayMs);
  return undefined;
};

const path = [{ node: 'tabs', title: 'Tabs' }];
const pending = new Map();
let nextId = 1;
let shown = null;
let ui = null;

function copiedList(node) {
  try {
    return JSON.parse(sessionStorage.getItem(COPY_KEY) ?? '{}').lists?.[node] ?? null;
  } catch {
    return null;
  }
}

function show(node, list, source, ms) {
  if (path[path.length - 1].node !== node) return;
  shown = { node, list, source, ms };
  render();
}

function ask(node) {
  const id = nextId++;
  const startedAt = performance.now();
  pending.set(id, { node, startedAt });
  shown = { node, list: null, source: 'asked', ms: 0 };
  render();
  window.__psyAutoList?.(id, node);
  setTimeout(() => {
    if (!pending.delete(id)) return;
    const copy = copiedList(node);
    show(node, copy ?? { sections: [] }, copy ? 'copy after 10 s' : 'EMPTY after 10 s', LIST_TIMEOUT_MS);
  }, LIST_TIMEOUT_MS);
}

const host = {
  carListsReady: () => ask(path[path.length - 1].node),
  carListResult: (id, json) => {
    const request = pending.get(id);
    if (!request) return;
    pending.delete(id);
    const list = JSON.parse(json);
    const copy = list.failed ? copiedList(request.node) : null;
    show(request.node, copy ?? list, copy ? 'copy' : list.failed ? 'failed' : 'app', performance.now() - request.startedAt);
  },
  carListsChanged: json => {
    const open = path[path.length - 1].node;
    if (JSON.parse(json).includes(open)) ask(open);
  },
  saveCarSnapshot: json => { if (json.length < COPY_LIMIT) sessionStorage.setItem(COPY_KEY, json); },
  clearCarCopy: () => sessionStorage.removeItem(COPY_KEY),
  setMetadata: json => { host.song = JSON.parse(json); render(); },
  setPlayback: (playing, seconds) => { host.state = `${playing ? 'playing' : 'paused'} ${Math.round(seconds)} s`; render(); },
  setCarState: json => { host.buttons = json; render(); },
  isCarConnected: () => true,
  currentOutput: () => '{}',
  takeCarPlayer: () => '',
};
// Native calls the simulator has no use for (radio, wake lock, …) do nothing.
window.PsysonicAndroidMedia = new Proxy(host, {
  get: (target, name) => target[name] ?? (() => ''),
});

function element(tag, text, onClick) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (onClick) node.addEventListener('click', onClick);
  return node;
}

function tap(row) {
  if (!row.browse) {
    window.__psyAutoPlay?.(row.node);
    return;
  }
  path.push({ node: row.node, title: row.title });
  ask(row.node);
}

function render() {
  if (!ui) return;
  const head = document.createElement('header');
  const back = element('button', '←', () => { path.pop(); ask(path[path.length - 1].node); });
  back.disabled = path.length === 1;
  head.append(back, element('b', path.map(step => step.title).join(' › ')));

  const controls = document.createElement('nav');
  const toggle = (label, on, change) => {
    const button = element('button', label, () => {
      change();
      sessionStorage.setItem(NETWORK_KEY, JSON.stringify(network));
      render();
    });
    button.setAttribute('aria-pressed', String(on));
    return button;
  };
  controls.append(
    toggle('Slow server (6 s)', network.delayMs > 0, () => { network.delayMs = network.delayMs ? 0 : 6000; }),
    toggle('No network', network.down, () => { network.down = !network.down; }),
    element('button', 'Ask again', () => ask(path[path.length - 1].node)),
    element('button', 'Restart web part', () => location.reload()),
  );

  const status = element('p', shown?.list
    ? `${shown.source}, ${Math.round(shown.ms)} ms`
    : 'waiting for the app');
  status.id = 'status';
  const list = document.createElement('main');
  for (const section of shown?.list?.sections ?? []) {
    if (section.header) list.append(element('h4', section.header));
    for (const row of section.items) {
      const item = element('button', row.title, () => tap(row));
      item.append(element('small', [row.subtitle, row.image ? 'cover' : 'no cover'].filter(Boolean).join(' · ')));
      list.append(item);
    }
  }
  const player = element('footer', host.song?.title ? `${host.song.title} – ${host.song.artist} (${host.state ?? ''})` : 'nothing plays');
  player.title = host.buttons ?? '';
  ui.replaceChildren(head, controls, status, list, player);
}

document.addEventListener('DOMContentLoaded', () => {
  // The mini player is a window of its own with the same page.
  if ((window.__TAURI_INTERNALS__?.metadata?.currentWindow?.label ?? 'main') !== 'main') return;
  const box = document.createElement('div');
  box.id = 'psy-car-simulator';
  const root = box.attachShadow({ mode: 'open' });
  const style = document.createElement('style');
  style.textContent = `
    section { position: fixed; inset: 0 0 0 auto; width: 380px; z-index: 2147483647; display: flex; flex-direction: column;
      gap: 6px; padding: 10px; box-sizing: border-box; background: #111; color: #eee; font: 13px system-ui; }
    main { flex: 1; overflow: auto; } main button { display: block; width: 100%; text-align: left; padding: 8px; }
    small { display: block; opacity: .65; } button { background: #262626; color: inherit; border: 1px solid #444; }
    button[aria-pressed=true] { background: #7a3b00; } p, h4 { margin: 4px 0; }`;
  ui = document.createElement('section');
  root.append(style, ui);
  document.body.append(box);
  render();
});
