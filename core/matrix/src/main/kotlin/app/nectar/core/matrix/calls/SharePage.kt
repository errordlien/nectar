package app.nectar.core.matrix.calls

/**
 * The page's part in drawing on shared screens and controlling them
 * ([ScreenSharing] has the rules). Goes in after [CallPage.BRIDGE] and, on
 * Android, [CallPage.SCREEN_SHARE].
 *
 * It leans on three things of Element Call's: the tile of a shared screen has
 * a `data-id` of `<user>:<device>:<n>:screen-share`, its video has
 * `data-source="screenShare"`, and LiveKit's data channel is called
 * `_reliable`. When an update changes one of those, the screen still shows,
 * but the tools above it don't. ElementCallTest checks them against the bundled
 * version.
 */
object SharePage {

    /** Notices a share starting and ending on this device, and can end it. */
    const val SHARER = """
(() => {
  const devices = navigator.mediaDevices;
  if (!devices || !devices.getDisplayMedia) return;
  const tell = (what, more) => window.nectarHost.postMessage(JSON.stringify({ nectar: what, ...more }));
  const original = devices.getDisplayMedia.bind(devices);
  let current = null;
  const ended = (share) => {
    if (current !== share) return;
    current = null;
    tell('share-ended');
  };
  const getDisplayMedia = async (options) => {
    // Nectar has to know what it is you share, so it can't change along the
    // way. Sharing Nectar's own window as a tab makes a hall of mirrors.
    const stream = await original({ ...options, surfaceSwitching: 'exclude', selfBrowserSurface: 'exclude' });
    const track = stream.getVideoTracks()[0];
    if (!track) return stream;
    const stop = track.stop.bind(track);
    const share = {
      stop: () => {
        stop();
        // Stopping it ourselves doesn't raise the event Element Call waits for.
        track.dispatchEvent(new Event('ended'));
      },
    };
    track.stop = () => { stop(); ended(share); };
    track.addEventListener('ended', () => ended(share));
    current = share;
    tell('share-started', { label: track.label, surface: track.getSettings().displaySurface || '' });
    return stream;
  };
  Object.defineProperty(devices, 'getDisplayMedia', { value: getDisplayMedia, configurable: true });
  window.nectarHandlers.push((message) => {
    if (message.nectar === 'share-stop' && current) current.stop();
  });
})();
"""

    /**
     * Carries sealed packets over LiveKit's own data channel, which is much
     * faster than Matrix messages. Everyone in the call gets every packet, and
     * only the one who has the key can read it. LiveKit's code sees them as
     * user packets of an unknown topic and leaves them alone.
     */
    const val CHANNEL = """
(() => {
  const Native = window.RTCPeerConnection;
  if (!Native) return;
  const TOPIC = 'nectar.screen';
  const LABEL = '_reliable';
  const tell = (what, more) => window.nectarHost.postMessage(JSON.stringify({ nectar: what, ...more }));
  const outgoing = new Set();
  let wasOpen = false;
  const report = () => {
    const open = [...outgoing].some((c) => c.readyState === 'open');
    if (open !== wasOpen) { wasOpen = open; window.nectarShareFast = open; tell('share-link', { open }); }
  };

  // livekit.DataPacket { user = 2: UserPacket { payload = 2, topic = 4 } }, by hand.
  const text = new TextEncoder();
  const varint = (n) => { const out = []; while (n > 127) { out.push((n % 128) | 128); n = Math.floor(n / 128); } out.push(n); return out; };
  const field = (number, bytes) => [...varint(number * 8 + 2), ...varint(bytes.length), ...bytes];
  const encode = (payload) => new Uint8Array(field(2, [...field(2, payload), ...field(4, text.encode(TOPIC))]));
  const fields = (bytes) => {
    const found = {};
    let at = 0;
    const number = () => {
      let value = 0, scale = 1, byte;
      do { byte = bytes[at++]; value += (byte & 127) * scale; scale *= 128; } while (byte > 127 && at < bytes.length);
      return value;
    };
    while (at < bytes.length) {
      const tag = number();
      const kind = tag % 8;
      if (kind === 0) number();
      else if (kind === 1) at += 8;
      else if (kind === 5) at += 4;
      else if (kind === 2) { const size = number(); found[Math.floor(tag / 8)] = bytes.subarray(at, at + size); at += size; }
      else return found;
    }
    return found;
  };
  const toBase64 = (bytes) => btoa(Array.from(bytes, (b) => String.fromCharCode(b)).join(''));
  const fromBase64 = (data) => Uint8Array.from(atob(data), (c) => c.charCodeAt(0));

  const receive = async (event) => {
    const data = event.data instanceof Blob ? await event.data.arrayBuffer() : event.data;
    if (!(data instanceof ArrayBuffer)) return;
    const user = fields(new Uint8Array(data))[2];
    if (!user) return;
    const packet = fields(user);
    if (!packet[2] || !packet[4] || new TextDecoder().decode(packet[4]) !== TOPIC) return;
    tell('share-packet', { data: toBase64(packet[2]) });
  };
  const listen = (channel) => { if (channel.label === LABEL) channel.addEventListener('message', receive); };

  const create = Native.prototype.createDataChannel;
  Native.prototype.createDataChannel = function (label, options) {
    const channel = create.call(this, label, options);
    if (label === LABEL) {
      outgoing.add(channel);
      listen(channel);
      channel.addEventListener('open', report);
      channel.addEventListener('close', () => { outgoing.delete(channel); report(); });
    }
    return channel;
  };
  const Wrapped = function (...args) {
    const connection = new Native(...args);
    connection.addEventListener('datachannel', (event) => listen(event.channel));
    return connection;
  };
  Wrapped.prototype = Native.prototype;
  Object.setPrototypeOf(Wrapped, Native);
  Native.prototype.constructor = Wrapped;
  window.RTCPeerConnection = Wrapped;

  window.nectarHandlers.push((message) => {
    if (message.nectar !== 'share-send') return;
    const packet = encode(fromBase64(message.data));
    outgoing.forEach((channel) => { if (channel.readyState === 'open') channel.send(packet); });
  });
  // A closed connection takes its channels along without telling them.
  setInterval(() => {
    outgoing.forEach((channel) => { if (channel.readyState === 'closed') outgoing.delete(channel); });
    report();
  }, 2000);
})();
"""

    /** The tools above someone else's screen: draw, ask for control, and the mouse and keyboard once you have it. */
    const val VIEWER = """
(() => {
  const tell = (what, more) => window.nectarHost.postMessage(JSON.stringify({ nectar: what, ...more }));
  const FADE_MS = 10000;
  let view = null;       // What the sharer allows; null while they aren't on Nectar.
  let tile = null;       // Their screen: { element, video, key }.
  let drawing = false;
  let strokes = new Map();
  let line = null;       // The one being drawn: { id, points, unsent }.
  let nextId = Date.now() % 1e9;
  let queue = [];
  let move = null;
  const controlling = () => !!view && view.you === 'granted';

  // --- Sending: moves are merged, everything keeps its order ---
  const flush = () => {
    if (line && line.unsent.length) queue.push({ t: 'draw', id: line.id, p: line.unsent.splice(0) });
    if (move) { queue.push(move); move = null; }
    if (queue.length) tell('share-input', { events: queue.splice(0) });
  };
  const push = (event) => { if (move) { queue.push(move); move = null; } queue.push(event); };
  let lastFlush = 0;
  setInterval(() => {
    // Matrix messages are the fallback; those shouldn't come thirty a second.
    const now = performance.now();
    if (window.nectarShareFast || now - lastFlush > 200) { lastFlush = now; flush(); }
  }, 33);

  // --- Finding the shared screen ---
  const findTile = () => {
    let best = null, bestArea = 0;
    document.querySelectorAll('video[data-source="screenShare"]').forEach((video) => {
      const element = video.closest('[data-id]');
      const id = element && /^(@.+):([^:]+):\d+:screen-share/.exec(element.dataset.id);
      if (!id) return;
      const box = video.getBoundingClientRect();
      const area = box.width * box.height;
      if (area > bestArea) { bestArea = area; best = { element, video, key: id[1] + ' ' + id[2], user: id[1], device: id[2] }; }
    });
    return best;
  };
  const look = () => {
    const found = findTile();
    if (found && tile && found.key === tile.key) { tile = found; return; }
    if (tile) { leaveModes(); tell('share-unwatch'); }
    tile = found;
    view = null;
    strokes.clear();
    if (tile) tell('share-watch', { user: tile.user, device: tile.device });
    render();
  };
  setInterval(look, 500);

  /** Where the picture is on the page, without the bars beside it. */
  const picture = () => {
    if (!tile || !tile.video.isConnected || !tile.video.videoWidth) return null;
    const box = tile.video.getBoundingClientRect();
    const scales = [box.width / tile.video.videoWidth, box.height / tile.video.videoHeight];
    const scale = getComputedStyle(tile.video).objectFit === 'cover' ? Math.max(...scales) : Math.min(...scales);
    const width = tile.video.videoWidth * scale, height = tile.video.videoHeight * scale;
    if (!width || !height) return null;
    return { left: box.left + (box.width - width) / 2, top: box.top + (box.height - height) / 2, width, height, box };
  };
  const round = (n) => Math.round(Math.min(1, Math.max(0, n)) * 1e5) / 1e5;
  const place = (event, area) => ({ x: round((event.clientX - area.left) / area.width), y: round((event.clientY - area.top) / area.height) });
  const inside = (event, area) => event.clientX >= area.left && event.clientX <= area.left + area.width
    && event.clientY >= area.top && event.clientY <= area.top + area.height;

  // --- What's on top of it ---
  const make = (tag, style, parent) => { const e = document.createElement(tag); e.style.cssText = style; if (parent) parent.appendChild(e); return e; };
  const layer = make('div', 'position:fixed;inset:0;pointer-events:none;z-index:5;display:none');
  layer.dataset.nectar = 'screen-tools';
  const canvas = make('canvas', 'position:absolute', layer);
  const bar = make('div', 'position:absolute;transform:translateX(-50%);display:flex;gap:4px;align-items:center;padding:4px;border-radius:12px;'
    + 'background:rgba(20,20,24,.86);color:#fff;font:500 14px/20px system-ui,sans-serif;pointer-events:auto;white-space:nowrap;box-shadow:0 2px 10px rgba(0,0,0,.4)', layer);
  // Phones only show their keyboard for a text box.
  const typing = make('textarea', 'position:absolute;left:0;top:0;width:1px;height:1px;opacity:0;border:0;padding:0;resize:none;font-size:16px;pointer-events:none', layer);
  typing.autocapitalize = 'off';
  typing.autocomplete = 'off';
  typing.spellcheck = false;
  typing.tabIndex = -1;
  typing.setAttribute('aria-hidden', 'true');
  const button = (label, onPress, on) => {
    const b = make('button', 'all:unset;box-sizing:border-box;cursor:pointer;padding:6px 12px;border-radius:8px;min-height:32px;' + (on ? 'background:#fff;color:#111' : ''), bar);
    b.textContent = label;
    b.type = 'button';
    if (on !== undefined) b.setAttribute('aria-pressed', on ? 'true' : 'false');
    b.addEventListener('click', onPress);
    // Leaves the keyboard with the shared screen.
    b.addEventListener('mousedown', (e) => e.preventDefault());
    b.addEventListener('focus', () => { b.style.outline = b.matches(':focus-visible') ? '2px solid #7ab7ff' : ''; });
    b.addEventListener('blur', () => { b.style.outline = ''; });
    return b;
  };
  const note = (label) => { make('span', 'padding:6px 10px;opacity:.85', bar).textContent = label; };
  const touch = matchMedia('(pointer: coarse)').matches;

  const render = () => {
    bar.textContent = '';
    if (!view) { bar.style.display = 'none'; return; }
    if (view.draw) button('Draw', () => { drawing = !drawing; if (!drawing) endLine(); render(); }, drawing);
    if ([...strokes.values()].some((s) => s.mine)) button('Clear', () => { strokes.forEach((s, k) => { if (s.mine) strokes.delete(k); }); push({ t: 'clear' }); render(); });
    if (view.control) {
      if (view.you === 'granted') {
        note('You have control');
        if (touch) button('Keyboard', () => typing.focus());
        button('Give it back', () => { leaveModes(); tell('share-release'); });
      } else if (view.you === 'asked') {
        note('Waiting for a yes…');
        button('Cancel', () => tell('share-release'));
      } else {
        if (view.you === 'refused') note('Not now');
        if (view.you === 'busy') note('Someone else is first');
        button('Ask to control', () => { drawing = false; tell('share-ask'); render(); });
      }
    }
    bar.style.display = bar.childElementCount ? 'flex' : 'none';
  };

  const paint = () => {
    requestAnimationFrame(paint);
    const area = view && picture();
    // Not in the small window a phone shrinks the call to.
    const visible = !!area && area.width >= 240 && innerWidth >= 300 && !document.pictureInPictureElement;
    layer.style.display = visible ? 'block' : 'none';
    if (!visible) return;
    // Only what's inside the full-screen element shows in full screen.
    const home = document.fullscreenElement || document.body;
    if (layer.parentNode !== home) home.appendChild(layer);
    bar.style.left = Math.round(area.box.left + area.box.width / 2) + 'px';
    bar.style.top = Math.round(Math.max(area.box.top, 0) + 8) + 'px';
    tile.element.style.cursor = drawing ? 'crosshair' : '';
    const now = performance.now();
    let mineGone = false;
    strokes.forEach((s, k) => { if (now - s.at > FADE_MS) { strokes.delete(k); mineGone = mineGone || s.mine; } });
    if (mineGone) render();
    const ratio = devicePixelRatio || 1;
    const width = Math.round(area.width * ratio), height = Math.round(area.height * ratio);
    if (canvas.width !== width || canvas.height !== height) { canvas.width = width; canvas.height = height; }
    canvas.style.left = area.left + 'px';
    canvas.style.top = area.top + 'px';
    canvas.style.width = area.width + 'px';
    canvas.style.height = area.height + 'px';
    const pen = canvas.getContext('2d');
    pen.clearRect(0, 0, width, height);
    pen.lineCap = pen.lineJoin = 'round';
    pen.lineWidth = Math.max(3 * ratio, width / 320);
    strokes.forEach((s) => {
      // The last second fades out.
      pen.globalAlpha = Math.min(1, (FADE_MS - (now - s.at)) / 1000);
      pen.strokeStyle = s.color;
      pen.beginPath();
      pen.moveTo(s.points[0] * width, s.points[1] * height);
      for (let i = 0; i < s.points.length; i += 2) pen.lineTo(s.points[i] * width, s.points[i + 1] * height);
      pen.stroke();
      if (s.name) {
        pen.font = '600 ' + Math.round(12 * ratio) + 'px system-ui,sans-serif';
        pen.fillStyle = s.color;
        pen.fillText(s.name, s.points[0] * width + 8 * ratio, s.points[1] * height - 8 * ratio);
      }
    });
    pen.globalAlpha = 1;
  };
  requestAnimationFrame(paint);

  const addPoints = (key, points, more) => {
    const known = strokes.get(key);
    if (known) { known.points.push(...points); known.at = performance.now(); return; }
    strokes.set(key, { points: [...points], at: performance.now(), ...more });
  };

  // --- Mouse, fingers and keys, before Element Call gets to see them ---
  const swallow = (event) => { event.preventDefault(); event.stopImmediatePropagation(); };
  const onPicture = (event) => {
    if (!tile || !view || layer.style.display === 'none') return null;
    if (!(event.target instanceof Element) || !tile.element.contains(event.target) || layer.contains(event.target)) return null;
    // Element Call's own buttons on the tile keep working.
    if (event.target.closest('button, input, [role="slider"], [role="menu"]')) return null;
    const area = picture();
    return area && inside(event, area) ? area : null;
  };
  const pressed = new Map();  // Mouse buttons down on the shared screen.
  const keys = new Map();     // Keys down there.
  const fingers = new Map();
  let gesture = null;
  let wheel = { x: 0, y: 0 };

  const endLine = () => { if (line) { flush(); line = null; } };
  const letGo = () => {
    if (!pressed.size && !keys.size) return;
    pressed.clear();
    keys.clear();
    push({ t: 'up' });
  };
  const leaveModes = () => {
    endLine();
    if (controlling()) { letGo(); flush(); }
    drawing = false;
    gesture = null;
    fingers.clear();
    typing.blur();
    if (tile) tile.element.style.cursor = '';
  };

  const startLine = (event, area) => {
    const at = place(event, area);
    line = { id: nextId++, unsent: [at.x, at.y], pointer: event.pointerId };
    addPoints('me ' + line.id, [at.x, at.y], { color: view.color, mine: true });
    if (bar.childElementCount && ![...bar.children].some((b) => b.textContent === 'Clear')) render();
  };

  // Fingers: tap to click, hold for the right button, drag to drag, two to scroll.
  const touchDown = (event, area) => {
    fingers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    if (fingers.size === 2 && gesture && gesture.kind === 'maybe') {
      clearTimeout(gesture.hold);
      gesture = { kind: 'scroll', at: gesture.at };
    } else if (fingers.size === 1) {
      const at = place(event, area);
      const mine = { kind: 'maybe', at, x: event.clientX, y: event.clientY };
      mine.hold = setTimeout(() => {
        if (gesture !== mine || !controlling()) return;
        gesture = { kind: 'done' };
        push({ t: 'button', b: 2, down: true, ...at });
        push({ t: 'button', b: 2, down: false, ...at });
      }, 600);
      gesture = mine;
      move = { t: 'move', ...at };
    }
  };
  const touchMove = (event, area) => {
    const before = fingers.get(event.pointerId);
    if (!before || !gesture) return;
    const at = place(event, area);
    if (gesture.kind === 'scroll') {
      wheel.x -= (event.clientX - before.x) * 2;
      wheel.y += (event.clientY - before.y) * 2;
      sendWheel(gesture.at);
    } else if (gesture.kind === 'maybe' && Math.hypot(event.clientX - gesture.x, event.clientY - gesture.y) > 10) {
      clearTimeout(gesture.hold);
      push({ t: 'button', b: 0, down: true, ...gesture.at });
      pressed.set(0, true);
      gesture = { kind: 'drag' };
    }
    if (gesture.kind === 'drag') move = { t: 'move', ...at };
    fingers.set(event.pointerId, { x: event.clientX, y: event.clientY });
  };
  const touchUp = (event, area) => {
    if (!fingers.delete(event.pointerId) || !gesture) return;
    const at = place(event, area);
    if (gesture.kind === 'maybe') {
      clearTimeout(gesture.hold);
      if (event.type === 'pointerup') {
        push({ t: 'button', b: 0, down: true, ...gesture.at });
        push({ t: 'button', b: 0, down: false, ...gesture.at });
      }
    } else if (gesture.kind === 'drag') {
      push({ t: 'button', b: 0, down: false, ...at });
      pressed.delete(0);
    }
    if (!fingers.size) gesture = null;
  };

  /** Whole parts of the wheel's travel only; the rest waits for more. */
  const sendWheel = (at) => {
    const dx = Math.trunc(wheel.x), dy = Math.trunc(wheel.y);
    if (!dx && !dy) return;
    wheel.x -= dx;
    wheel.y -= dy;
    push({ t: 'wheel', dx, dy, ...at });
  };

  /** Only the first button down and the last one up have events of their own. */
  const syncButtons = (event, area) => {
    let changed = false;
    [1, 4, 2].forEach((bit, b) => {
      const down = (event.buttons & bit) !== 0;
      if (down === pressed.has(b)) return;
      // Pressed elsewhere on the page: not meant for the shared screen.
      if (down && event.type === 'pointermove' && !pressed.size) return;
      if (down) pressed.set(b, true); else pressed.delete(b);
      push({ t: 'button', b, down, ...place(event, area) });
      changed = true;
    });
    return changed;
  };

  addEventListener('pointerdown', (event) => {
    const area = onPicture(event);
    if (!area || (!drawing && !controlling())) return;
    swallow(event);
    if (drawing) { if (event.button === 0 && !line) startLine(event, area); return; }
    if (document.activeElement && document.activeElement !== typing && document.activeElement.blur) document.activeElement.blur();
    if (event.pointerType === 'touch') { touchDown(event, area); return; }
    syncButtons(event, area);
  }, true);
  addEventListener('pointermove', (event) => {
    const held = line ? line.pointer === event.pointerId : pressed.size > 0 || fingers.has(event.pointerId);
    const area = held ? picture() : onPicture(event);
    if (!area || (!drawing && !controlling())) return;
    if (held) swallow(event);
    if (line) {
      const all = event.getCoalescedEvents ? event.getCoalescedEvents() : [];
      (all.length ? all : [event]).forEach((e) => {
        const at = place(e, area);
        const seen = strokes.get('me ' + line.id);
        const last = seen ? seen.points.slice(-2) : [];
        // Skips steps nobody could see.
        if (last.length && Math.hypot(at.x - last[0], at.y - last[1]) < 0.001) return;
        line.unsent.push(at.x, at.y);
        addPoints('me ' + line.id, [at.x, at.y], { color: view.color, mine: true });
      });
      return;
    }
    if (drawing) return;
    if (event.pointerType === 'touch') touchMove(event, area);
    else if (!syncButtons(event, area)) move = { t: 'move', ...place(event, area) };
  }, true);
  const pointerEnd = (event) => {
    if (line && line.pointer === event.pointerId) { swallow(event); endLine(); return; }
    const area = picture();
    if (fingers.has(event.pointerId)) { swallow(event); if (area) touchUp(event, area); else fingers.delete(event.pointerId); return; }
    if (event.type === 'pointercancel') { letGo(); return; }
    if (!pressed.size || !area) return;
    swallow(event);
    syncButtons(event, area);
  };
  addEventListener('pointerup', pointerEnd, true);
  addEventListener('pointercancel', pointerEnd, true);
  ['mousedown', 'mouseup', 'click', 'dblclick', 'auxclick', 'contextmenu', 'touchstart', 'touchmove', 'touchend'].forEach((type) => addEventListener(type, (event) => {
    const at = event.touches ? (event.touches[0] || event.changedTouches[0]) : event;
    if (!at || (!drawing && !controlling())) return;
    if (onPicture({ target: event.target, clientX: at.clientX, clientY: at.clientY })) swallow(event);
  }, { capture: true, passive: false }));
  addEventListener('wheel', (event) => {
    const area = controlling() && !drawing && onPicture(event);
    if (!area) return;
    swallow(event);
    // A notch is 100 pixels here and 120 on Windows, the other way round.
    const unit = event.deltaMode === 1 ? 40 : event.deltaMode === 2 ? 600 : 1.2;
    wheel.x += event.deltaX * unit;
    wheel.y -= event.deltaY * unit;
    sendWheel(place(event, area));
  }, { capture: true, passive: false });

  const forScreen = (event) => controlling() && !drawing && layer.style.display !== 'none'
    && !(event.target instanceof Element && (bar.contains(event.target)
      || (event.target !== typing && event.target.closest('input, textarea, [contenteditable="true"], [role="dialog"]'))));
  addEventListener('keydown', (event) => {
    if (!forScreen(event)) return;
    // The phone's keyboard doesn't say which key; its text comes below.
    if (event.isComposing || event.key === 'Unidentified' || event.keyCode === 229) return;
    swallow(event);
    if (event.key === 'Meta' || event.metaKey) return;
    const types = event.key.length === 1 && event.key !== ' '
      && (event.getModifierState('AltGraph') || (!event.ctrlKey && !event.altKey));
    if (types) { push({ t: 'text', s: event.key }); return; }
    if (event.key === 'AltGraph') return;
    keys.set(event.code, event.key);
    push({ t: 'key', code: event.code || event.key, key: event.key, down: true });
  }, true);
  addEventListener('keyup', (event) => {
    if (keys.has(event.code)) {
      keys.delete(event.code);
      push({ t: 'key', code: event.code || event.key, key: event.key, down: false });
      swallow(event);
    } else if (forScreen(event) && event.keyCode !== 229) {
      swallow(event);
    }
  }, true);
  ['keypress', 'beforeinput'].forEach((type) => addEventListener(type, (event) => { if (event.target !== typing && forScreen(event)) swallow(event); }, true));
  // A phone's keyboard rewrites words as you go, so send what changed.
  let typed = ' ';
  typing.addEventListener('input', (event) => {
    const now = typing.value;
    let same = 0;
    while (same < now.length && same < typed.length && now[same] === typed[same]) same++;
    if (controlling()) {
      const tap = (code) => { push({ t: 'key', code, key: code, down: true }); push({ t: 'key', code, key: code, down: false }); };
      for (let i = same; i < typed.length; i++) tap('Backspace');
      now.slice(same).split('\n').forEach((part, i) => { if (i) tap('Enter'); if (part) push({ t: 'text', s: part }); });
    }
    typed = now;
    // Something has to be there for Backspace to delete.
    if (!event.isComposing && (!now || now.length > 60 || now.includes('\n'))) typed = typing.value = ' ';
  });
  typing.addEventListener('focus', () => { typed = typing.value = ' '; });
  addEventListener('blur', letGo);
  document.addEventListener('visibilitychange', () => { if (document.hidden) letGo(); });

  // --- From Nectar ---
  window.nectarHandlers.push((message) => {
    if (message.nectar === 'share-view') {
      const had = controlling();
      view = message.view;
      if (!view || !view.draw) { drawing = false; line = null; }
      if (had && !controlling()) { pressed.clear(); keys.clear(); fingers.clear(); gesture = null; queue = queue.filter((e) => e.t === 'draw' || e.t === 'clear'); move = null; typing.blur(); }
      if (!had && controlling()) drawing = false;
      if (!view) strokes.clear();
      render();
    } else if (message.nectar === 'share-events' && view) {
      message.events.forEach((event) => {
        if (event.t === 'draw' && event.p.length) addPoints(event.by + ' ' + event.id, event.p, { color: event.color, name: event.name, by: event.by });
        // Without a name it clears everyone's, yours too.
        if (event.t === 'clear') strokes.forEach((s, k) => { if (event.by === undefined || s.by === event.by) strokes.delete(k); });
      });
      render();
    }
  });
})();
"""
}
