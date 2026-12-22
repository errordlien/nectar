package app.nectar.core.matrix.calls

/**
 * The web side of an in-app Matrix call. Nectar shows the official Element
 * Call page (AGPL-3.0, bundled with the app, never loaded from the internet)
 * and slips [script] into it before its own code runs.
 *
 * The script needs one thing from the platform: a global `nectarHost` with
 * `postMessage(string)` and an assignable `onmessage`. Android's
 * WebMessageListener has exactly that shape; the desktop page builds one out
 * of HTTP ([HTTP_HOST]).
 *
 * Over that channel go Matrix widget API messages (plain JSON objects with an
 * `api` field) and, on Android, screen sharing: `{"nectar": "screen-start"}`
 * and friends as JSON, and each frame as a JPEG in an ArrayBuffer.
 */
object CallPage {

    /** Puts Nectar's script ahead of everything else in Element Call's index.html. */
    fun inject(indexHtml: String, scripts: List<String>): String {
        val tags = scripts.joinToString("") { "<script>$it</script>" }
        val at = indexHtml.indexOf("<head>")
        require(at >= 0) { "Element Call's index.html has no <head>" }
        return indexHtml.replaceRange(at, at + "<head>".length, "<head>$tags")
    }

    /**
     * Relays widget messages. Element Call posts them to its own window,
     * because it is not in an iframe (parentUrl is its own address).
     */
    const val BRIDGE = """
(() => {
  const host = window.nectarHost;
  window.nectarHandlers = [];
  window.addEventListener('message', (event) => {
    const message = event.data;
    if (event.source !== window || !message || typeof message !== 'object') return;
    const request = message.api === 'fromWidget' && !message.response;
    const reply = message.api === 'toWidget' && message.response;
    if (request || reply) host.postMessage(JSON.stringify(message));
  });
  host.onmessage = (event) => {
    if (typeof event.data === 'string') {
      const message = JSON.parse(event.data);
      if (message.api) { window.postMessage(message, window.location.origin); return; }
      window.nectarHandlers.forEach((handler) => handler(message));
    } else {
      window.nectarHandlers.forEach((handler) => handler(event.data));
    }
  };
})();
"""

    /**
     * Android's WebView has no getDisplayMedia, which is also how Element Call
     * decides whether to offer screen sharing. This supplies one, fed with
     * frames Nectar captures natively.
     *
     * Frames go through MediaStreamTrackGenerator where there is one: unlike
     * a canvas it doesn't depend on the page being drawn, and while you share
     * your screen the call is usually behind another app.
     */
    const val SCREEN_SHARE = """
(() => {
  const devices = navigator.mediaDevices;
  if (!devices) return;
  const host = window.nectarHost;
  const tell = (what) => host.postMessage(JSON.stringify({ nectar: what }));
  let active = null;
  let waiting = null;

  const openSink = (width, height) => {
    if (window.MediaStreamTrackGenerator && window.VideoFrame) {
      const track = new MediaStreamTrackGenerator({ kind: 'video' });
      const writer = track.writable.getWriter();
      return {
        track,
        draw: async (bitmap) => {
          const frame = new VideoFrame(bitmap, { timestamp: Math.round(performance.now() * 1000) });
          try { await writer.write(frame); } catch (e) { frame.close(); }
        },
      };
    }
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const context = canvas.getContext('2d');
    const track = canvas.captureStream().getVideoTracks()[0];
    return {
      track,
      draw: async (bitmap) => {
        if (canvas.width !== bitmap.width || canvas.height !== bitmap.height) {
          canvas.width = bitmap.width;
          canvas.height = bitmap.height;
        }
        context.drawImage(bitmap, 0, 0);
      },
    };
  };

  const finish = (share) => {
    if (active !== share) return;
    active = null;
    clearInterval(share.repeat);
    if (share.last) share.last.close();
    share.last = null;
  };

  const start = (width, height) => {
    const sink = openSink(width, height);
    const track = sink.track;
    const share = { sink, last: null, width, height, drawnAt: 0 };
    const stop = track.stop.bind(track);
    track.stop = () => {
      stop();
      if (active === share) { finish(share); tell('screen-stop'); }
    };
    track.getSettings = () => ({ width: share.width, height: share.height, frameRate: 15, displaySurface: 'monitor' });
    track.applyConstraints = async () => {};
    share.end = () => {
      finish(share);
      stop();
      track.dispatchEvent(new Event('ended'));
    };
    // The phone only sends frames when the screen changes. Repeat the last one
    // so that someone who joins while it is still gets a picture.
    share.repeat = setInterval(() => {
      if (share.last && performance.now() - share.drawnAt > 900) {
        share.drawnAt = performance.now();
        sink.draw(share.last);
      }
    }, 1000);
    return share;
  };

  const onFrame = async (buffer) => {
    const share = active;
    try {
      if (!share) return;
      const bitmap = await createImageBitmap(new Blob([buffer], { type: 'image/jpeg' }));
      if (active !== share) { bitmap.close(); return; }
      share.width = bitmap.width;
      share.height = bitmap.height;
      share.drawnAt = performance.now();
      await share.sink.draw(bitmap);
      if (share.last) share.last.close();
      share.last = active === share ? bitmap : null;
      if (active !== share) bitmap.close();
    } catch (e) {
      console.warn('Nectar: dropped a screen frame', e);
    } finally {
      // Asks for the next frame, so a slow phone lowers the rate, not the delay.
      if (share) tell('screen-ack');
    }
  };

  window.nectarHandlers.push((message) => {
    if (message instanceof ArrayBuffer) { onFrame(message); return; }
    if (message.nectar === 'screen-started' && waiting) {
      active = start(message.width, message.height);
      waiting.resolve(new MediaStream([active.sink.track]));
      waiting = null;
    } else if (message.nectar === 'screen-denied' && waiting) {
      waiting.reject(new DOMException('Screen sharing was not allowed', 'NotAllowedError'));
      waiting = null;
    } else if (message.nectar === 'screen-ended' && active) {
      active.end();
    }
  });

  const getDisplayMedia = () => new Promise((resolve, reject) => {
    if (waiting || active) {
      reject(new DOMException('Already sharing', 'InvalidStateError'));
      return;
    }
    waiting = { resolve, reject };
    tell('screen-start');
  });
  Object.defineProperty(devices, 'getDisplayMedia', { value: getDisplayMedia, configurable: true });
})();
"""

    /**
     * `nectarHost` for a page in a normal browser window: server-sent events
     * one way, POST the other, both relative to the page's secret address.
     * Closes the window when Nectar says the call is over.
     */
    const val HTTP_HOST = """
(() => {
  // Resolved now: Element Call's router changes the page's address later.
  const at = (path) => new URL('nectar/' + path, document.baseURI).href;
  const host = { onmessage: null };
  const closedAt = at('closed');
  const sendTo = at('send');
  let queue = Promise.resolve();
  host.postMessage = (text) => {
    // One at a time: the widget API relies on order.
    queue = queue.then(() => fetch(sendTo, { method: 'POST', body: text })).catch(() => {});
  };
  window.nectarHost = host;
  const events = new EventSource(at('events'));
  events.onmessage = (event) => { if (host.onmessage) host.onmessage({ data: event.data }); };
  events.addEventListener('close', () => { events.close(); window.close(); });
  window.addEventListener('pagehide', () => navigator.sendBeacon(closedAt));
})();
"""
}
