import express from "express";
import path from "path";
import { fileURLToPath } from "url";
import "dotenv/config";
import {
  play,
  pause,
  resume,
  stop,
  setVolume,
  getVolume,
  setMute,
  setLoopOne,
  setAudioSettings,
  setEq,
  setAbLoop,
  importPlaylistUrl,
  getStatus,
  search,
  seek,
  related,
  prefetchNext,
  getCachedCaptions,
  playerEvents
} from "./player.js";
import { recordPlay, getHistory, getInsights, chat, getApiKeyStatus, setApiKey } from "./ai.js";
import {
  listPlaylists,
  getPlaylist,
  createPlaylist,
  updatePlaylist,
  deletePlaylist,
  addTrack,
  bulkAddTracks,
  removeTrack,
  reorderTrack,
  exportPlaylistM3U,
  listFavorites,
  toggleFavorite
} from "./playlist.js";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const app = express();
app.disable("etag");
const PORT = process.env.PORT || 3000;

app.use(express.json({ limit: "2mb" }));

// Serve static files with caching for assets, no-cache for HTML
app.use(express.static(path.join(__dirname, "..", "public"), {
  maxAge: "1d",
  setHeaders(res, filePath) {
    if (filePath.endsWith(".html")) {
      res.setHeader("Cache-Control", "no-cache");
    }
  }
}));

function sendError(res, error, status = 500) {
  res.status(status).json({ ok: false, error: error.message || String(error) });
}

// Simple in-memory queue kept server-side for optional sync with clients
let serverQueue = [];

// ── SSE Client Registry ───────────────────────────────────────────────────
const sseClients = new Set();

function broadcastSse(eventName, payload) {
  const frame = `event: ${eventName}\ndata: ${JSON.stringify(payload)}\n\n`;
  for (const res of sseClients) {
    if (!res.writableEnded) {
      res.write(frame);
    }
  }
}

// ── Sleep Timer Engine ────────────────────────────────────────────────────
let sleepTimer = {
  active: false,
  mode: "off", // "off" | "minutes" | "track"
  endsAt: null
};
let sleepFadeTimeout = null;
let sleepFadeInterval = null;
let sleepSavedVolume = null;

function getSleepTimerState(extra = {}) {
  const remainingSec = sleepTimer.active && sleepTimer.mode === "minutes" && sleepTimer.endsAt
    ? Math.max(0, Math.ceil((sleepTimer.endsAt - Date.now()) / 1000))
    : null;
  return {
    active: sleepTimer.active,
    mode: sleepTimer.mode,
    endsAt: sleepTimer.endsAt,
    remainingSec,
    ...extra
  };
}

function clearSleepTimers(restoreVolume = false) {
  if (sleepFadeTimeout) {
    clearTimeout(sleepFadeTimeout);
    sleepFadeTimeout = null;
  }
  if (sleepFadeInterval) {
    clearInterval(sleepFadeInterval);
    sleepFadeInterval = null;
  }
  if (restoreVolume && sleepSavedVolume !== null) {
    const volToRestore = sleepSavedVolume;
    sleepSavedVolume = null;
    setVolume(volToRestore).catch(() => {});
  } else if (!restoreVolume) {
    sleepSavedVolume = null;
  }
  sleepTimer = { active: false, mode: "off", endsAt: null };
}

function startSleepTimer({ mode, minutes } = {}) {
  const normalizedMode = mode === "minutes"
    ? "minutes"
    : (mode === "track" || mode === "end_of_track" ? "track" : "off");

  if (normalizedMode === "off") {
    clearSleepTimers(true);
    const state = getSleepTimerState();
    broadcastSse("sleep-timer", state);
    return state;
  }

  if (normalizedMode === "track") {
    clearSleepTimers(true);
    sleepTimer = { active: true, mode: "track", endsAt: null };
    const state = getSleepTimerState();
    broadcastSse("sleep-timer", state);
    return state;
  }

  // mode === "minutes"
  const clampedMinutes = Math.max(1, Math.min(240, Number(minutes) || 15));
  clearSleepTimers(true);

  const totalMs = Math.round(clampedMinutes * 60 * 1000);
  const fadeMs = Math.min(10000, totalMs);
  const waitBeforeFadeMs = Math.max(0, totalMs - fadeMs);
  const fadeSteps = Math.max(1, Math.round(fadeMs / 1000));

  sleepTimer = {
    active: true,
    mode: "minutes",
    endsAt: Date.now() + totalMs
  };

  sleepFadeTimeout = setTimeout(() => {
    sleepFadeTimeout = null;
    if (!sleepTimer.active || sleepTimer.mode !== "minutes") return;

    sleepSavedVolume = getVolume();
    const startVol = sleepSavedVolume;
    let step = 0;

    sleepFadeInterval = setInterval(async () => {
      step++;
      if (!sleepTimer.active || sleepTimer.mode !== "minutes") {
        if (sleepFadeInterval) {
          clearInterval(sleepFadeInterval);
          sleepFadeInterval = null;
        }
        return;
      }

      if (step < fadeSteps) {
        const nextVol = Math.max(0, Math.round(startVol * (1 - step / fadeSteps)));
        setVolume(nextVol).catch(() => {});
      } else {
        if (sleepFadeInterval) {
          clearInterval(sleepFadeInterval);
          sleepFadeInterval = null;
        }
        const restoreVol = sleepSavedVolume;
        sleepSavedVolume = null;
        sleepTimer = { active: false, mode: "off", endsAt: null };

        try { await stop(); } catch {}
        if (restoreVol !== null) {
          try { await setVolume(restoreVol); } catch {}
        }
        broadcastSse("sleep-timer", getSleepTimerState({ triggered: true }));
      }
    }, 1000);
  }, waitBeforeFadeMs);

  const state = getSleepTimerState();
  broadcastSse("sleep-timer", state);
  return state;
}

// Central player event routing for SSE & track-mode sleep timer
playerEvents.on("track-ended", async () => {
  if (sleepTimer.active && sleepTimer.mode === "track") {
    clearSleepTimers(false);
    try { await stop(); } catch {}
    broadcastSse("sleep-timer", getSleepTimerState({ triggered: true }));
    return;
  }
  broadcastSse("track-ended", {});
});

playerEvents.on("track-started", (data) => {
  broadcastSse("track-started", data);
});

// ── Lyrics In-Memory Cache (30-min TTL, max 200 entries) ──────────────────
const lyricsCache = new Map();
const LYRICS_TTL_MS = 30 * 60 * 1000;
const LYRICS_MAX_ENTRIES = 200;

function getCachedLyrics(key) {
  const hit = lyricsCache.get(key);
  if (!hit) return null;
  if (Date.now() > hit.expiresAt) {
    lyricsCache.delete(key);
    return null;
  }
  return hit;
}

function setCachedLyrics(key, source, lyrics) {
  if (lyricsCache.has(key)) lyricsCache.delete(key);
  while (lyricsCache.size >= LYRICS_MAX_ENTRIES) {
    const oldestKey = lyricsCache.keys().next().value;
    if (oldestKey !== undefined) lyricsCache.delete(oldestKey);
    else break;
  }
  lyricsCache.set(key, { source, lyrics, expiresAt: Date.now() + LYRICS_TTL_MS });
}

// ── Status & Core Playback Routes ─────────────────────────────────────────

app.get("/api/status", async (_req, res) => {
  try {
    const status = await getStatus();
    res.setHeader("Cache-Control", "no-store");
    res.status(200).json({
      ok: true,
      result: {
        ...status,
        sleepTimer: getSleepTimerState()
      }
    });
  } catch (err) {
    sendError(res, err);
  }
});

app.get("/api/search", async (req, res) => {
  try {
    const query = req.query.q;
    if (!query) return sendError(res, new Error("Query parameter q is required"), 400);
    const limit = Math.max(5, Math.min(50, Number(req.query.limit) || 30));
    const results = await search(query, limit);
    res.json({ ok: true, results });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/play", async (req, res) => {
  try {
    const { url, id, query } = req.body || {};
    const isYtId = (s) => typeof s === "string" && /^[A-Za-z0-9_-]{11}$/.test(s.trim());
    const target = url || (id ? (isYtId(id) ? `https://www.youtube.com/watch?v=${id.trim()}` : id) : query);
    if (!target) return sendError(res, new Error("Provide url, id, or query"), 400);
    const result = await play(target);
    if (result.meta && recordPlay(result.meta)) {
      broadcastSse("insights-updated", { updatedAt: Date.now() });
    }
    res.json({ ok: true, result });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/pause", async (_req, res) => {
  try { res.json({ ok: true, result: await pause() }); }
  catch (err) { sendError(res, err); }
});

app.post("/api/resume", async (_req, res) => {
  try { res.json({ ok: true, result: await resume() }); }
  catch (err) { sendError(res, err); }
});

app.post("/api/stop", async (_req, res) => {
  try { res.json({ ok: true, result: await stop() }); }
  catch (err) { sendError(res, err); }
});

app.post("/api/volume", async (req, res) => {
  try {
    const { level } = req.body || {};
    if (level === undefined) return sendError(res, new Error("Volume level is required"), 400);
    res.json({ ok: true, result: await setVolume(level) });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/mute", async (req, res) => {
  try {
    const { muted } = req.body || {};
    res.json({ ok: true, result: await setMute(muted) });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/loop", async (req, res) => {
  try {
    const body = req.body || {};
    const enabled = body.enabled !== undefined
      ? Boolean(body.enabled)
      : (body.loopOne !== undefined ? Boolean(body.loopOne) : body.mode === "one");
    res.json({ ok: true, result: await setLoopOne(enabled) });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/seek", async (req, res) => {
  try {
    const { position } = req.body || {};
    if (position === undefined) return sendError(res, new Error("Position is required"), 400);
    res.json({ ok: true, result: await seek(position) });
  } catch (err) {
    sendError(res, err);
  }
});

// ── Audio Studio Routes ───────────────────────────────────────────────────

app.post("/api/audio-settings", async (req, res) => {
  try {
    const {
      speed,
      pitchCorrection,
      pitchSemitones,
      reverbMix,
      reverbDecay,
      reverbDelay,
      vibe,
      loudnorm
    } = req.body || {};
    const result = await setAudioSettings({
      speed,
      pitchCorrection,
      pitchSemitones,
      reverbMix,
      reverbDecay,
      reverbDelay,
      vibe,
      loudnorm
    });
    res.json({ ok: true, result });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/eq", async (req, res) => {
  try {
    const result = await setEq(req.body || {});
    res.json({ ok: true, result });
  } catch (err) {
    res.json({ ok: true, result: { eq: "", bands: [0, 0, 0, 0, 0], preset: "flat", skipped: true, reason: err.message } });
  }
});

app.post("/api/ab-loop", async (req, res) => {
  try {
    const { a, b, clear } = req.body || {};
    const result = await setAbLoop({ a, b, clear });
    res.json({ ok: true, result });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/sleep-timer", (req, res) => {
  try {
    const { mode, minutes } = req.body || {};
    const result = startSleepTimer({ mode, minutes });
    res.json({ ok: true, result });
  } catch (err) {
    sendError(res, err, 400);
  }
});

// ── Discovery, History & Insights ─────────────────────────────────────────

app.get("/api/related", async (req, res) => {
  try {
    const { title, uploader, limit } = req.query;
    if (!title) return sendError(res, new Error("title query param required"), 400);
    const maxLimit = Math.min(Number(limit) || 8, 50);
    const results = await related(title, uploader, maxLimit);
    res.json({ ok: true, results });
  } catch (err) {
    sendError(res, err);
  }
});

app.get("/api/history", (req, res) => {
  res.setHeader("Cache-Control", "no-store");
  const limit = Math.max(1, Math.min(500, Number(req.query.limit) || 20));
  res.json({ ok: true, history: getHistory(limit) });
});

app.get("/api/insights", (req, res) => {
  try {
    res.setHeader("Cache-Control", "no-store");
    const range = String(req.query.range || "all").toLowerCase();
    res.json({ ok: true, insights: getInsights(range) });
  } catch (err) {
    sendError(res, err);
  }
});

// ── SSE Stream ────────────────────────────────────────────────────────────

app.get("/api/events", (req, res) => {
  res.setHeader("Content-Type", "text/event-stream");
  res.setHeader("Cache-Control", "no-cache");
  res.setHeader("Connection", "keep-alive");
  res.setHeader("X-Accel-Buffering", "no");
  res.flushHeaders();

  sseClients.add(res);

  const heartbeat = setInterval(() => {
    if (!res.writableEnded) res.write(": heartbeat\n\n");
  }, 25000);

  const onAudioFrame = (frame) => {
    if (!res.writableEnded) res.write(`event: audio-frame\ndata: ${JSON.stringify(frame)}\n\n`);
  };
  playerEvents.on("audio-frame", onAudioFrame);

  req.on("close", () => {
    clearInterval(heartbeat);
    sseClients.delete(res);
    playerEvents.off("audio-frame", onAudioFrame);
  });
});

// ── Prefetch ──────────────────────────────────────────────────────────────

app.post("/api/prefetch", async (req, res) => {
  try {
    const { id } = req.body || {};
    if (!id) return res.json({ ok: true, skipped: true });
    prefetchNext(id).catch(() => {});
    res.json({ ok: true });
  } catch {
    res.json({ ok: true, skipped: true });
  }
});

// ── Smart Lyrics Engine (5 Free Sources + YouTube Title Cleaner + Cache) ──

const LYRICS_HEADERS = {
  "User-Agent": "Resonance/1.0.0 (https://github.com/Yazechi/Resonance-MusicPlayer)",
  "Accept": "application/json, text/plain, */*"
};

async function fetchWithTimeout(url, ms = 5500) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), ms);
  try {
    return await fetch(url, { headers: LYRICS_HEADERS, signal: ctrl.signal });
  } finally {
    clearTimeout(timer);
  }
}

function cleanUploader(raw) {
  let s = String(raw || "").trim();
  s = s.replace(/\s*-\s*Topic$/i, "");
  s = s.replace(/VEVO$/i, "");
  s = s.replace(/\b(Official|Music|Channel|Records|Recordings|TV|Lyrics)\b/gi, "");
  s = s.replace(/\s{2,}/g, " ").trim();
  // Filter out generic re-uploader channels so we don't pollute searches
  if (/^(7clouds|nocopyrightsounds|ncs|trap nation|proximity|mrsuicidesheep|nightcore|theresa|chill nation|unique vibes)$/i.test(s)) {
    return "";
  }
  return s;
}

function stripTitleNoise(raw) {
  let s = String(raw || "").trim();
  // Strip trailing pipe labels like "| NCS - Copyright Free Music"
  s = s.replace(/\s*\|.*$/, "");
  // Strip CJK/fullwidth decorative brackets often holding anime/video tags
  s = s.replace(/【[^】]*】/g, " ").replace(/『[^』]*』/g, " ").replace(/「([^」]*)」/g, " $1 ");
  // Strip common YouTube parenthesized/bracketed tags
  const noiseRe = /[\(\[](?:[^)\]]*?\b(?:official|video|music video|mv|m\/v|audio|lyric(?:s)?|visualizer|hd|4k|hq|live|remaster(?:ed)?|explicit|clean|prod\.?\s*by|english\s*sub|eng\s*sub|sub(?:bed)?|ost|op|ed|full|ver\.?|version|nc|ncs|copyright free|sped up|slowed|reverb|nightcore|1 hour)\b[^)\]]*)[\)\]]/gi;
  s = s.replace(noiseRe, " ");
  // Strip remaining empty brackets/quotes
  s = s.replace(/[\(\[\{]\s*[\)\]\}]/g, " ");
  s = s.replace(/["""'']/g, "");
  s = s.replace(/\s{2,}/g, " ").trim();
  return s;
}

function buildLyricsCandidates(rawTitle, rawArtist) {
  const cleanedUploader = cleanUploader(rawArtist);
  const cleanedTitle = stripTitleNoise(rawTitle);
  const noFeatTitle = cleanedTitle.replace(/\s*[\(\[]?\b(?:ft\.?|feat\.?|featuring)\b[^)\]]*[\)\]]?/gi, "").trim();

  const pairs = [];
  const seen = new Set();
  const pushPair = (a, t) => {
    const artist = String(a || "").trim();
    const title = String(t || "").trim();
    if (!title) return;
    const key = `${artist.toLowerCase()}::${title.toLowerCase()}`;
    if (!seen.has(key)) {
      seen.add(key);
      pairs.push({ artist, title });
    }
  };

  // Detect "Artist - Track" or "Artist — Track" embedded inside YouTube title
  const dashMatch = cleanedTitle.match(/^(.+?)\s+[-–—]\s+(.+)$/);
  if (dashMatch) {
    const left = dashMatch[1].trim();
    const right = dashMatch[2].trim();
    const rightNoFeat = right.replace(/\s*[\(\[]?\b(?:ft\.?|feat\.?|featuring)\b[^)\]]*[\)\]]?/gi, "").trim();
    pushPair(left, rightNoFeat || right);
    if (rightNoFeat && rightNoFeat !== right) pushPair(left, right);
    if (cleanedUploader && cleanedUploader.toLowerCase() !== left.toLowerCase()) {
      pushPair(cleanedUploader, rightNoFeat || right);
    }
  }

  // Detect "Track / Artist" pattern (common on Japanese/anime uploads)
  const slashMatch = cleanedTitle.match(/^(.+?)\s*\/\s*(.+)$/);
  if (slashMatch) {
    const left = slashMatch[1].replace(/^.*?-\s*/, "").trim();
    const right = slashMatch[2].trim();
    if (left && right) {
      pushPair(right, left);
      pushPair(left, right);
    }
  }

  if (cleanedUploader) {
    pushPair(cleanedUploader, noFeatTitle || cleanedTitle);
    if (noFeatTitle !== cleanedTitle) pushPair(cleanedUploader, cleanedTitle);
  }
  pushPair("", noFeatTitle || cleanedTitle);
  if (dashMatch) pushPair("", dashMatch[2].trim());

  return pairs.slice(0, 6);
}

function scoreLrclibItem(item, targetTitle, targetArtist, targetDuration) {
  let score = 0;
  const norm = (s) => String(s || "").toLowerCase().replace(/[^a-z0-9\u3040-\u30ff\u4e00-\u9fff]+/g, " ").trim();
  const tNorm = norm(targetTitle);
  const aNorm = norm(targetArtist);
  const itTitle = norm(item.trackName || item.name);
  const itArtist = norm(item.artistName);

  if (itTitle === tNorm) score += 50;
  else if (itTitle.includes(tNorm) || tNorm.includes(itTitle)) score += 28;
  else {
    const tWords = tNorm.split(" ").filter(w => w.length > 1);
    const hits = tWords.filter(w => itTitle.includes(w)).length;
    if (tWords.length > 0) score += (hits / tWords.length) * 24;
  }

  if (aNorm) {
    if (itArtist === aNorm) score += 35;
    else if (itArtist.includes(aNorm) || aNorm.includes(itArtist)) score += 22;
  }

  if (targetDuration > 0 && typeof item.duration === "number") {
    const diff = Math.abs(item.duration - targetDuration);
    if (diff <= 4) score += 18;
    else if (diff <= 12) score += 10;
    else if (diff > 45) score -= 12;
  }

  if (item.syncedLyrics) score += 14;
  else if (item.plainLyrics) score += 4;
  return score;
}

function vttToLrc(vttText) {
  const lines = String(vttText || "").replace(/\r/g, "").split("\n");
  const out = [];
  let curTime = null;
  let buf = [];
  let lastText = "";

  const flush = () => {
    if (curTime && buf.length) {
      const text = buf
        .join(" ")
        .replace(/<[^>]+>/g, "")
        .replace(/&amp;/g, "&")
        .replace(/&lt;/g, "<")
        .replace(/&gt;/g, ">")
        .replace(/&quot;/g, '"')
        .replace(/&#39;/g, "'")
        .replace(/\s+/g, " ")
        .trim();
      if (text && text !== lastText && !/^\[?(music|applause|laughter)\]?$/i.test(text)) {
        out.push(`${curTime} ${text}`);
        lastText = text;
      }
    }
    curTime = null;
    buf = [];
  };

  for (const rawLine of lines) {
    const line = rawLine.trim();
    const m = line.match(/^(?:(\d{1,2}):)?(\d{2}):(\d{2})\.(\d{3})\s*-->/);
    if (m) {
      flush();
      const hrs = Number(m[1] || 0);
      const mins = hrs * 60 + Number(m[2]);
      const secs = Number(m[3]);
      const cs = Math.floor(Number(m[4]) / 10);
      curTime = `[${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}.${String(cs).padStart(2, "0")}]`;
    } else if (!line) {
      flush();
    } else if (curTime && !/^(WEBVTT|Kind:|Language:|NOTE\b|\d+$)/.test(line)) {
      buf.push(line);
    }
  }
  flush();
  return out.length >= 3 ? out.join("\n") : null;
}

async function fetchYoutubeCaptionsLrc(videoId) {
  if (!videoId) return null;
  const tracks = getCachedCaptions(videoId);
  if (!tracks.length) return null;
  // Prefer manual captions over auto-generated, and English/Japanese first
  const ranked = [...tracks].sort((a, b) => {
    if (a.auto !== b.auto) return a.auto ? 1 : -1;
    const rankLang = (l) => /^en(-|$)/i.test(l) ? 0 : /^ja(-|$)/i.test(l) ? 1 : 2;
    return rankLang(a.lang) - rankLang(b.lang);
  });
  for (const tr of ranked.slice(0, 2)) {
    try {
      const r = await fetchWithTimeout(tr.url, 5000);
      if (!r.ok) continue;
      const body = await r.text();
      if (tr.ext === "vtt" || body.includes("WEBVTT")) {
        const lrc = vttToLrc(body);
        if (lrc) return { source: tr.auto ? "yt-captions-auto" : "yt-captions", lyrics: lrc };
      }
    } catch {}
  }
  return null;
}

app.get("/api/lyrics", async (req, res) => {
  try {
    const rawTitle = String(req.query.title || req.query.track || "").trim();
    const rawArtist = String(req.query.artist || req.query.uploader || "").trim();
    const videoId = String(req.query.id || req.query.videoId || "").trim();
    const duration = Number(req.query.duration) || 0;
    if (!rawTitle) return sendError(res, new Error("title query param required"), 400);

    const cacheKey = `${rawArtist.toLowerCase()}::${rawTitle.toLowerCase()}::${videoId}`;
    const cached = getCachedLyrics(cacheKey);
    if (cached) {
      return res.json({ ok: true, source: cached.source, lyrics: cached.lyrics });
    }

    const candidates = buildLyricsCandidates(rawTitle, rawArtist);

    // 1. LRCLIB exact GET across top cleaned candidates
    for (const c of candidates.slice(0, 3)) {
      if (!c.artist) continue;
      try {
        const durQ = duration > 10 ? `&duration=${Math.round(duration)}` : "";
        const r = await fetchWithTimeout(
          `https://lrclib.net/api/get?artist_name=${encodeURIComponent(c.artist)}&track_name=${encodeURIComponent(c.title)}${durQ}`
        );
        if (r.ok) {
          const d = await r.json();
          if (d.syncedLyrics) {
            setCachedLyrics(cacheKey, "lrclib-synced", d.syncedLyrics);
            return res.json({ ok: true, source: "lrclib-synced", lyrics: d.syncedLyrics });
          }
          if (d.plainLyrics) {
            setCachedLyrics(cacheKey, "lrclib", d.plainLyrics);
            return res.json({ ok: true, source: "lrclib", lyrics: d.plainLyrics });
          }
        }
      } catch {}
    }

    // 2. LRCLIB scored fuzzy search (q=artist+title, then track_name-only)
    for (const c of candidates.slice(0, 4)) {
      try {
        const qs = c.artist
          ? `q=${encodeURIComponent(`${c.artist} ${c.title}`)}`
          : `track_name=${encodeURIComponent(c.title)}`;
        const r = await fetchWithTimeout(`https://lrclib.net/api/search?${qs}`);
        if (r.ok) {
          const data = await r.json();
          if (Array.isArray(data) && data.length) {
            const valid = data.filter(t => t && (t.syncedLyrics || t.plainLyrics));
            if (valid.length) {
              valid.sort((a, b) =>
                scoreLrclibItem(b, c.title, c.artist, duration) - scoreLrclibItem(a, c.title, c.artist, duration)
              );
              const best = valid[0];
              const bestScore = scoreLrclibItem(best, c.title, c.artist, duration);
              if (bestScore >= 18) {
                const source = best.syncedLyrics ? "lrclib-synced" : "lrclib";
                const lyrics = best.syncedLyrics || best.plainLyrics;
                setCachedLyrics(cacheKey, source, lyrics);
                return res.json({ ok: true, source, lyrics });
              }
            }
          }
        }
      } catch {}
    }

    // 3. Lyrist (Free Genius-powered lyrics API — strong coverage for anime, OST, indie & global tracks)
    for (const c of candidates.slice(0, 3)) {
      try {
        const url = c.artist
          ? `https://lyrist.vercel.app/api/${encodeURIComponent(c.title)}/${encodeURIComponent(c.artist)}`
          : `https://lyrist.vercel.app/api/${encodeURIComponent(c.title)}`;
        const r = await fetchWithTimeout(url, 6000);
        if (r.ok) {
          const d = await r.json();
          if (d && typeof d.lyrics === "string" && d.lyrics.trim().length > 20) {
            const lyrics = d.lyrics.trim();
            setCachedLyrics(cacheKey, "lyrist-genius", lyrics);
            return res.json({ ok: true, source: "lyrist-genius", lyrics });
          }
        }
      } catch {}
    }

    // 4. lyrics.ovh fallback across cleaned (artist, title) candidates
    for (const c of candidates.slice(0, 3)) {
      if (!c.artist) continue;
      try {
        const r2 = await fetchWithTimeout(
          `https://api.lyrics.ovh/v1/${encodeURIComponent(c.artist)}/${encodeURIComponent(c.title)}`,
          5000
        );
        if (r2.ok) {
          const d2 = await r2.json();
          if (d2 && typeof d2.lyrics === "string" && d2.lyrics.trim().length > 15) {
            const lyrics = d2.lyrics.trim();
            setCachedLyrics(cacheKey, "lyrics.ovh", lyrics);
            return res.json({ ok: true, source: "lyrics.ovh", lyrics });
          }
        }
      } catch {}
    }

    // 5. YouTube Captions fallback (converts track subtitles directly to synced LRC!)
    if (videoId) {
      const ytCap = await fetchYoutubeCaptionsLrc(videoId);
      if (ytCap) {
        setCachedLyrics(cacheKey, ytCap.source, ytCap.lyrics);
        return res.json({ ok: true, source: ytCap.source, lyrics: ytCap.lyrics });
      }
    }

    return sendError(res, new Error("Lyrics not found across LRCLIB, Lyrist, lyrics.ovh, or YouTube captions"), 404);
  } catch (err) {
    sendError(res, err);
  }
});

// ── Queue Sync Routes ─────────────────────────────────────────────────────

app.get("/api/queue", (_req, res) => {
  res.json({ ok: true, queue: serverQueue });
});

app.post("/api/queue/sync", (req, res) => {
  try {
    const { queue } = req.body || {};
    if (!Array.isArray(queue)) return sendError(res, new Error("queue array is required"), 400);
    serverQueue = queue;
    res.json({ ok: true, queue: serverQueue });
  } catch (err) {
    sendError(res, err);
  }
});

app.post("/api/queue/reorder", (req, res) => {
  try {
    const { from, to } = req.body || {};
    if (from === undefined || to === undefined) return sendError(res, new Error("from and to are required"), 400);
    const f = Number(from), t = Number(to);
    if (Number.isNaN(f) || Number.isNaN(t) || f < 0 || t < 0 || f >= serverQueue.length || t >= serverQueue.length) {
      return sendError(res, new Error("invalid indexes"), 400);
    }
    const [item] = serverQueue.splice(f, 1);
    serverQueue.splice(t, 0, item);
    res.json({ ok: true, queue: serverQueue });
  } catch (err) {
    sendError(res, err);
  }
});

// ── AI Curator Chat & Settings Routes ─────────────────────────────────────

app.get("/api/settings/ai", (_req, res) => {
  res.setHeader("Cache-Control", "no-store");
  res.json({ ok: true, ...getApiKeyStatus() });
});

app.post("/api/settings/ai", (req, res) => {
  try {
    const { apiKey } = req.body || {};
    const status = setApiKey(typeof apiKey === "string" ? apiKey : "");
    res.json({ ok: true, ...status });
  } catch (err) {
    sendError(res, err, 400);
  }
});

app.post("/api/chat", async (req, res) => {
  try {
    const { message, conversation, currentTrack } = req.body || {};
    if (!message?.trim()) return sendError(res, new Error("message is required"), 400);
    const result = await chat(message, getHistory(10), conversation, currentTrack);
    res.json({ ok: true, message: result.message, suggestions: result.suggestions });
  } catch (err) {
    sendError(res, err);
  }
});

// ── Favorites Routes ──────────────────────────────────────────────────────

app.get("/api/favorites", (_req, res) => {
  res.json({ ok: true, favorites: listFavorites() });
});

app.post("/api/favorites/toggle", (req, res) => {
  try {
    const result = toggleFavorite(req.body || {});
    res.json({ ok: true, isFavorite: result.isFavorite, favorites: result.favorites });
  } catch (err) {
    sendError(res, err, 400);
  }
});

// ── Playlist Routes ───────────────────────────────────────────────────────

app.get("/api/playlists", (_req, res) => {
  res.json({ ok: true, playlists: listPlaylists() });
});

app.post("/api/playlists", (req, res) => {
  try {
    const { name, description } = req.body || {};
    res.json({ ok: true, playlist: createPlaylist(name, description) });
  } catch (err) {
    sendError(res, err, 400);
  }
});

app.post("/api/playlists/import-url", async (req, res) => {
  try {
    const { url, name, description } = req.body || {};
    if (!url) return sendError(res, new Error("YouTube playlist url is required"), 400);
    const imported = await importPlaylistUrl(url);
    const playlistName = (typeof name === "string" && name.trim()) || imported.title || "Imported Playlist";
    const created = createPlaylist(playlistName, description || "");
    const { playlist, importedCount } = bulkAddTracks(created.id, imported.tracks);
    res.json({ ok: true, playlist, importedCount });
  } catch (err) {
    sendError(res, err, 400);
  }
});

app.post("/api/playlists/import-json", (req, res) => {
  try {
    const body = req.body?.playlist && typeof req.body.playlist === "object" ? req.body.playlist : (req.body || {});
    const { name, description, tracks } = body;
    if (!Array.isArray(tracks)) {
      return sendError(res, new Error("tracks array is required"), 400);
    }
    const playlistName = (typeof name === "string" && name.trim()) || "Imported Playlist";
    const created = createPlaylist(playlistName, typeof description === "string" ? description : "");
    const { playlist, importedCount } = bulkAddTracks(created.id, tracks);
    res.json({ ok: true, playlist, importedCount });
  } catch (err) {
    sendError(res, err, 400);
  }
});

app.get("/api/playlists/:id/export", (req, res) => {
  try {
    const format = String(req.query.format || "json").toLowerCase();
    const pl = getPlaylist(req.params.id);
    const safeName = (pl.name || "playlist").replace(/[^a-z0-9\-_ ]/gi, "").trim() || "playlist";

    if (format === "m3u") {
      const m3u = exportPlaylistM3U(req.params.id);
      res.setHeader("Content-Type", "audio/x-mpegurl; charset=utf-8");
      res.setHeader("Content-Disposition", `attachment; filename="${safeName}.m3u"`);
      return res.send(m3u);
    }

    const jsonPayload = JSON.stringify({
      name: pl.name,
      description: pl.description,
      exportedAt: new Date().toISOString(),
      tracks: pl.tracks
    }, null, 2);
    res.setHeader("Content-Type", "application/json; charset=utf-8");
    res.setHeader("Content-Disposition", `attachment; filename="${safeName}.json"`);
    return res.send(jsonPayload);
  } catch (err) {
    sendError(res, err, 404);
  }
});

app.get("/api/playlists/:id", (req, res) => {
  try { res.json({ ok: true, playlist: getPlaylist(req.params.id) }); }
  catch (err) { sendError(res, err, 404); }
});

app.patch("/api/playlists/:id", (req, res) => {
  try {
    const { name, description } = req.body || {};
    res.json({ ok: true, playlist: updatePlaylist(req.params.id, { name, description }) });
  } catch (err) { sendError(res, err, 404); }
});

app.delete("/api/playlists/:id", (req, res) => {
  try { res.json({ ok: true, playlist: deletePlaylist(req.params.id) }); }
  catch (err) { sendError(res, err, 404); }
});

app.post("/api/playlists/:id/tracks", (req, res) => {
  try { res.json({ ok: true, playlist: addTrack(req.params.id, req.body || {}) }); }
  catch (err) { sendError(res, err, 400); }
});

app.delete("/api/playlists/:id/tracks/:trackId", (req, res) => {
  try { res.json({ ok: true, playlist: removeTrack(req.params.id, req.params.trackId) }); }
  catch (err) { sendError(res, err, 404); }
});

app.patch("/api/playlists/:id/tracks/:trackId/reorder", (req, res) => {
  try {
    const { position } = req.body || {};
    if (position === undefined) return sendError(res, new Error("position is required"), 400);
    res.json({ ok: true, playlist: reorderTrack(req.params.id, req.params.trackId, position) });
  } catch (err) { sendError(res, err, 404); }
});

// SPA fallback
app.get("*", (_req, res) => {
  res.sendFile(path.join(__dirname, "..", "public", "index.html"));
});

app.listen(PORT, () => {
  console.log(`Resonance v1.0.0 listening on http://localhost:${PORT}`);
});
