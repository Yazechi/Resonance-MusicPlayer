import net from "net";
import crypto from "crypto";
import { getFeatureSettings } from "./features.js";

// =============================================================================
// Resonance Zero-Dependency Integrations: Discord Rich Presence + ListenBrainz
// =============================================================================

// ── Discord IPC Rich Presence ──────────────────────────────────────────────

class DiscordRpcClient {
  constructor() {
    this.socket = null;
    this.connected = false;
    this.ready = false;
    this.connecting = false;
    this.backoffMs = 5000;
    this.reconnectTimer = null;
    this.lastActivity = null;
    this.recvBuf = Buffer.alloc(0);
    this.shuttingDown = false;
  }

  getPipePath(index) {
    if (process.platform === "win32") {
      return `\\\\.\\pipe\\discord-ipc-${index}`;
    }
    const base = process.env.XDG_RUNTIME_DIR || process.env.TMPDIR || "/tmp";
    return `${base}/discord-ipc-${index}`;
  }

  encodeFrame(op, payloadObj) {
    const body = Buffer.from(JSON.stringify(payloadObj), "utf8");
    const header = Buffer.allocUnsafe(8);
    header.writeUInt32LE(op, 0);
    header.writeUInt32LE(body.length, 4);
    return Buffer.concat([header, body]);
  }

  sendFrame(op, payloadObj) {
    if (!this.socket || this.socket.destroyed) return false;
    try {
      this.socket.write(this.encodeFrame(op, payloadObj));
      return true;
    } catch {
      return false;
    }
  }

  scheduleReconnect() {
    if (this.shuttingDown || this.reconnectTimer) return;
    const settings = getFeatureSettings();
    if (!settings.discordRpcEnabled) return;
    const delay = this.backoffMs;
    this.backoffMs = Math.min(60000, Math.round(this.backoffMs * 1.6));
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      this.connect();
    }, delay);
    if (typeof this.reconnectTimer.unref === "function") {
      this.reconnectTimer.unref();
    }
  }

  async tryPipe(index) {
    return new Promise((resolve) => {
      const sock = net.createConnection(this.getPipePath(index));
      let settled = false;
      const done = (result) => {
        if (!settled) {
          settled = true;
          resolve(result);
        }
      };
      const timeout = setTimeout(() => {
        try { sock.destroy(); } catch {}
        done(null);
      }, 600);
      sock.once("connect", () => {
        clearTimeout(timeout);
        done(sock);
      });
      sock.once("error", () => {
        clearTimeout(timeout);
        try { sock.destroy(); } catch {}
        done(null);
      });
    });
  }

  async connect() {
    if (this.shuttingDown || this.connected || this.connecting) return;
    const settings = getFeatureSettings();
    if (!settings.discordRpcEnabled) return;

    this.connecting = true;
    try {
      let sock = null;
      for (let i = 0; i < 10; i++) {
        sock = await this.tryPipe(i);
        if (sock) break;
      }
      if (!sock) {
        this.connecting = false;
        this.scheduleReconnect();
        return;
      }

      this.socket = sock;
      this.connected = true;
      this.ready = false;
      this.recvBuf = Buffer.alloc(0);
      this.backoffMs = 5000;

      sock.on("data", (chunk) => this.handleData(chunk));
      sock.on("error", () => {});
      sock.on("close", () => {
        if (this.socket === sock) {
          this.socket = null;
          this.connected = false;
          this.ready = false;
          if (!this.shuttingDown) this.scheduleReconnect();
        }
      });

      const clientId = settings.discordClientId || "1300000000000000000";
      this.sendFrame(0, { v: 1, client_id: clientId });
    } finally {
      this.connecting = false;
    }
  }

  handleData(chunk) {
    this.recvBuf = this.recvBuf.length ? Buffer.concat([this.recvBuf, chunk]) : chunk;
    while (this.recvBuf.length >= 8) {
      const op = this.recvBuf.readUInt32LE(0);
      const len = this.recvBuf.readUInt32LE(4);
      if (len > 1024 * 1024) {
        this.disconnect();
        return;
      }
      if (this.recvBuf.length < 8 + len) break;
      const bodyStr = this.recvBuf.subarray(8, 8 + len).toString("utf8");
      this.recvBuf = this.recvBuf.subarray(8 + len);

      let msg = null;
      try { msg = JSON.parse(bodyStr); } catch {}
      if (op === 1 && msg?.evt === "READY") {
        this.ready = true;
        if (this.lastActivity) {
          this.pushActivity(this.lastActivity);
        }
      } else if (op === 2) {
        // CLOSE frame from Discord
        this.disconnect();
        this.scheduleReconnect();
      } else if (op === 3) {
        // PING -> PONG
        this.sendFrame(4, msg || {});
      }
    }
  }

  pushActivity(activity) {
    if (!this.connected || !this.ready) return;
    this.sendFrame(1, {
      cmd: "SET_ACTIVITY",
      args: {
        pid: process.pid,
        activity
      },
      nonce: crypto.randomUUID()
    });
  }

  setTrackActivity({ meta, vibeText = "", bpm = null, positionSec = 0 } = {}) {
    const settings = getFeatureSettings();
    if (!settings.discordRpcEnabled) {
      this.clearActivity();
      return;
    }
    if (!meta || !meta.title) {
      this.clearActivity();
      return;
    }

    const title = String(meta.title).slice(0, 128);
    const artist = String(meta.uploader || "Resonance Studio").slice(0, 100);
    const stateParts = [artist];
    if (vibeText) stateParts.push(vibeText);
    if (bpm && Number.isFinite(bpm)) stateParts.push(`${Math.round(bpm)} BPM`);
    const stateStr = stateParts.join(" · ").slice(0, 128);

    const nowSec = Math.floor(Date.now() / 1000);
    const startTs = Math.max(0, nowSec - Math.floor(Math.max(0, Number(positionSec) || 0)));
    const timestamps = { start: startTs };
    if (Number.isFinite(meta.durationSeconds) && meta.durationSeconds > 5) {
      timestamps.end = startTs + Math.round(meta.durationSeconds);
    }

    const activity = {
      type: 2, // Listening
      details: title,
      state: stateStr,
      timestamps,
      assets: {
        large_image: meta.thumbnail || "resonance",
        large_text: "Resonance Studio"
      }
    };

    this.lastActivity = activity;
    if (!this.connected) {
      this.connect();
    } else if (this.ready) {
      this.pushActivity(activity);
    }
  }

  clearActivity() {
    this.lastActivity = null;
    if (this.connected && this.ready) {
      this.pushActivity(null);
    }
  }

  disconnect() {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    this.connected = false;
    this.ready = false;
    this.recvBuf = Buffer.alloc(0);
    if (this.socket) {
      try { this.socket.destroy(); } catch {}
      this.socket = null;
    }
  }

  shutdown() {
    this.shuttingDown = true;
    this.clearActivity();
    this.disconnect();
  }
}

const discordRpc = new DiscordRpcClient();

// ── ListenBrainz Scrobbler ─────────────────────────────────────────────────

let lbCurrent = null; // { meta, startedAt, accumulatedSec, lastTickAt, scrobbled, paused }
let lbTimer = null;

function cleanArtistName(raw) {
  return String(raw || "Unknown Artist")
    .replace(/\s*-\s*Topic$/i, "")
    .replace(/VEVO$/i, "")
    .trim() || "Unknown Artist";
}

async function submitListenBrainz(listenType, meta, listenedAt = null) {
  const settings = getFeatureSettings();
  const token = (settings.listenBrainzToken || "").trim();
  if (!token || !meta?.title) return false;

  const trackMeta = {
    artist_name: cleanArtistName(meta.uploader),
    track_name: String(meta.title).trim(),
    additional_info: {
      media_player: "Resonance",
      submission_client: "Resonance",
      submission_client_version: "1.1.0"
    }
  };
  if (Number.isFinite(meta.durationSeconds) && meta.durationSeconds > 0) {
    trackMeta.additional_info.duration_ms = Math.round(meta.durationSeconds * 1000);
  }
  if (meta.webpageUrl) {
    trackMeta.additional_info.origin_url = meta.webpageUrl;
  }

  const payloadItem = { track_metadata: trackMeta };
  if (listenType === "single") {
    payloadItem.listened_at = listenedAt || Math.floor(Date.now() / 1000);
  }

  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 5000);
  try {
    const res = await fetch("https://api.listenbrainz.org/1/submit-listens", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Token ${token}`,
        "User-Agent": "Resonance/1.1.0"
      },
      body: JSON.stringify({
        listen_type: listenType,
        payload: [payloadItem]
      }),
      signal: ctrl.signal
    });
    return res.ok;
  } catch {
    return false;
  } finally {
    clearTimeout(timer);
  }
}

function stopLbTimer() {
  if (lbTimer) {
    clearInterval(lbTimer);
    lbTimer = null;
  }
}

function startLbWatcher(meta) {
  stopLbTimer();
  if (!meta?.title) {
    lbCurrent = null;
    return;
  }
  const now = Date.now();
  lbCurrent = {
    meta,
    startedAt: Math.floor(now / 1000),
    accumulatedSec: 0,
    lastTickAt: now,
    scrobbled: false,
    paused: false
  };

  submitListenBrainz("playing_now", meta).catch(() => {});

  lbTimer = setInterval(() => {
    if (!lbCurrent || lbCurrent.paused || lbCurrent.scrobbled) return;
    const t = Date.now();
    lbCurrent.accumulatedSec += (t - lbCurrent.lastTickAt) / 1000;
    lbCurrent.lastTickAt = t;

    const dur = Number(lbCurrent.meta.durationSeconds);
    const threshold = Number.isFinite(dur) && dur > 30
      ? Math.max(30, Math.min(dur / 2, 240))
      : 30;

    if (lbCurrent.accumulatedSec >= threshold) {
      lbCurrent.scrobbled = true;
      submitListenBrainz("single", lbCurrent.meta, lbCurrent.startedAt).catch(() => {});
    }
  }, 5000);
  if (typeof lbTimer.unref === "function") lbTimer.unref();
}

// ── Unified Public Integration Hooks ───────────────────────────────────────

function formatActiveVibe(audioStatus = {}) {
  const parts = [];
  if (audioStatus.vibe === "slowed") parts.push("Slowed + Reverb");
  else if (audioStatus.vibe === "nightcore") parts.push("Nightcore");
  else if (audioStatus.lofiCassette) parts.push("Lo-Fi Cassette");
  else if (audioStatus.orbit8d) parts.push("8D Orbit");
  else if (audioStatus.vocalReduction) parts.push("Vocal Cut");
  else if (audioStatus.reverbMix > 0) parts.push(`Reverb ${audioStatus.reverbMix}%`);
  return parts.join(" · ");
}

export function onTrackStarted({ meta, audioStatus = {}, bpm = null, positionSec = 0 } = {}) {
  startLbWatcher(meta);
  discordRpc.setTrackActivity({
    meta,
    vibeText: formatActiveVibe(audioStatus),
    bpm,
    positionSec
  });
}

export function onTrackPaused() {
  if (lbCurrent && !lbCurrent.paused) {
    lbCurrent.accumulatedSec += (Date.now() - lbCurrent.lastTickAt) / 1000;
    lbCurrent.paused = true;
  }
  discordRpc.clearActivity();
}

export function onTrackResumed({ meta, audioStatus = {}, bpm = null, positionSec = 0 } = {}) {
  if (lbCurrent) {
    lbCurrent.paused = false;
    lbCurrent.lastTickAt = Date.now();
  }
  discordRpc.setTrackActivity({
    meta,
    vibeText: formatActiveVibe(audioStatus),
    bpm,
    positionSec
  });
}

export function onTrackStopped() {
  stopLbTimer();
  lbCurrent = null;
  discordRpc.clearActivity();
}

export function onAudioContextUpdated({ meta, audioStatus = {}, bpm = null, positionSec = 0, playing = false } = {}) {
  if (!playing || !meta) return;
  discordRpc.setTrackActivity({
    meta,
    vibeText: formatActiveVibe(audioStatus),
    bpm,
    positionSec
  });
}

export function onSettingsUpdated() {
  const settings = getFeatureSettings();
  if (!settings.discordRpcEnabled) {
    discordRpc.clearActivity();
    discordRpc.disconnect();
  } else {
    discordRpc.connect();
  }
}

export function getIntegrationsStatus() {
  const settings = getFeatureSettings();
  return {
    discordRpcEnabled: settings.discordRpcEnabled,
    discordConnected: Boolean(discordRpc.connected && discordRpc.ready),
    listenBrainzConfigured: Boolean((settings.listenBrainzToken || "").trim())
  };
}

export function shutdownIntegrations() {
  stopLbTimer();
  discordRpc.shutdown();
}

process.once("exit", () => shutdownIntegrations());
process.once("SIGINT", () => shutdownIntegrations());
process.once("SIGTERM", () => shutdownIntegrations());
