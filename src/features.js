import fs from "fs";
import os from "os";
import path from "path";
import crypto from "crypto";
import { spawn, spawnSync } from "child_process";
import { fileURLToPath } from "url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT_DIR = path.join(__dirname, "..");
const CACHE_DIR = path.join(ROOT_DIR, "cache");

const HOT_CUES_PATH = path.join(ROOT_DIR, "hot-cues.json");
const AUDIO_MEMORY_PATH = path.join(ROOT_DIR, "track-audio-memory.json");
const TRACK_FEATURES_PATH = path.join(ROOT_DIR, "track-features.json");
const LOCAL_LIBRARY_PATH = path.join(ROOT_DIR, "local-library.json");
const LORE_CACHE_PATH = path.join(ROOT_DIR, "lore-cache.json");
const FEATURE_SETTINGS_PATH = path.join(ROOT_DIR, "feature-settings.json");
const DSP_PRESETS_PATH = path.join(ROOT_DIR, "dsp-presets.json");
const KANJI_READINGS_PATH = path.join(ROOT_DIR, "kanji-readings.json");
const OFFLINE_INDEX_PATH = path.join(CACHE_DIR, "index.json");

const YT_ID_RE = /^[A-Za-z0-9_-]{11}$/;
const LOCAL_AUDIO_EXTS = new Set([".mp3", ".flac", ".wav", ".m4a", ".ogg", ".opus", ".aac"]);
const USER_AGENT = "Resonance/1.1.1 (https://github.com/Yazechi/Resonance-MusicPlayer)";

// ── Atomic JSON Persistence ────────────────────────────────────────────────

export function writeJsonAtomic(filePath, data) {
  const dir = path.dirname(filePath);
  if (!fs.existsSync(dir)) {
    fs.mkdirSync(dir, { recursive: true });
  }
  const payload = JSON.stringify(data, null, 2);
  const tmpPath = `${filePath}.tmp`;
  try {
    fs.writeFileSync(tmpPath, payload, "utf8");
    fs.renameSync(tmpPath, filePath);
  } catch {
    try { fs.unlinkSync(tmpPath); } catch {}
    fs.writeFileSync(filePath, payload, "utf8");
  }
}

function readJsonSafe(filePath, fallback) {
  try {
    const raw = fs.readFileSync(filePath, "utf8");
    const parsed = JSON.parse(raw);
    if (Array.isArray(fallback)) {
      return Array.isArray(parsed) ? parsed : fallback;
    }
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : fallback;
  } catch {
    return fallback;
  }
}

// ── AutoEQ Curated Headphone / IEM Profiles (26 Models) ────────────────────

export const AUTO_EQ_PROFILES = [
  { id: "off", name: "Off (Flat Reference)", preampDb: 0, filters: [] },
  {
    id: "sony-wh1000xm4",
    name: "Sony WH-1000XM4",
    preampDb: -4.2,
    filters: [
      { f: 115, q: 0.7, g: -5.4 },
      { f: 240, q: 1.4, g: -2.8 },
      { f: 2200, q: 1.6, g: 3.4 },
      { f: 4300, q: 2.2, g: 4.1 },
      { f: 10500, q: 1.8, g: 2.6 }
    ]
  },
  {
    id: "sony-wh1000xm5",
    name: "Sony WH-1000XM5",
    preampDb: -3.8,
    filters: [
      { f: 140, q: 0.8, g: -4.5 },
      { f: 420, q: 1.6, g: 1.8 },
      { f: 2600, q: 1.7, g: 3.6 },
      { f: 5200, q: 2.0, g: 2.8 },
      { f: 11000, q: 1.5, g: 1.9 }
    ]
  },
  {
    id: "airpods-pro-2",
    name: "Apple AirPods Pro (2nd Gen)",
    preampDb: -2.1,
    filters: [
      { f: 75, q: 0.9, g: -1.2 },
      { f: 320, q: 1.4, g: -1.5 },
      { f: 2900, q: 1.8, g: 2.1 },
      { f: 6800, q: 2.4, g: -1.8 },
      { f: 12000, q: 1.5, g: 1.6 }
    ]
  },
  {
    id: "apple-airpods-max",
    name: "Apple AirPods Max",
    preampDb: -3.5,
    filters: [
      { f: 95, q: 0.8, g: -1.8 },
      { f: 380, q: 1.5, g: -1.4 },
      { f: 3100, q: 1.9, g: 3.6 },
      { f: 6200, q: 2.6, g: 2.4 },
      { f: 10500, q: 1.6, g: -2.0 }
    ]
  },
  {
    id: "apple-earpods",
    name: "Apple EarPods",
    preampDb: -5.2,
    filters: [
      { f: 60, q: 0.7, g: 5.5 },
      { f: 220, q: 1.1, g: -3.2 },
      { f: 1800, q: 1.6, g: -2.4 },
      { f: 4500, q: 1.8, g: 3.8 },
      { f: 10000, q: 1.4, g: 4.0 }
    ]
  },
  {
    id: "sennheiser-hd600",
    name: "Sennheiser HD 600",
    preampDb: -4.6,
    filters: [
      { f: 45, q: 0.7, g: 4.8 },
      { f: 180, q: 1.1, g: -1.4 },
      { f: 3300, q: 2.2, g: -1.8 },
      { f: 5800, q: 2.0, g: 1.6 },
      { f: 11000, q: 1.4, g: 1.4 }
    ]
  },
  {
    id: "sennheiser-hd650",
    name: "Sennheiser HD 650 / HD 6XX",
    preampDb: -4.9,
    filters: [
      { f: 48, q: 0.7, g: 5.0 },
      { f: 175, q: 1.0, g: -2.2 },
      { f: 2800, q: 1.7, g: 1.5 },
      { f: 6000, q: 1.9, g: 2.3 },
      { f: 11500, q: 1.5, g: 2.1 }
    ]
  },
  {
    id: "sennheiser-hd560s",
    name: "Sennheiser HD 560S",
    preampDb: -3.2,
    filters: [
      { f: 42, q: 0.7, g: 3.4 },
      { f: 160, q: 1.2, g: -0.9 },
      { f: 4500, q: 2.6, g: -2.6 },
      { f: 6800, q: 2.4, g: -1.4 }
    ]
  },
  {
    id: "ath-m50x",
    name: "Audio-Technica ATH-M50x",
    preampDb: -3.4,
    filters: [
      { f: 110, q: 0.9, g: -3.2 },
      { f: 350, q: 1.5, g: 2.4 },
      { f: 2100, q: 1.8, g: -2.1 },
      { f: 4400, q: 2.2, g: 3.1 },
      { f: 9600, q: 2.5, g: -2.8 }
    ]
  },
  {
    id: "dt770-pro",
    name: "Beyerdynamic DT 770 Pro",
    preampDb: -4.1,
    filters: [
      { f: 55, q: 0.8, g: 2.2 },
      { f: 210, q: 1.4, g: 3.5 },
      { f: 3900, q: 2.0, g: 2.8 },
      { f: 8400, q: 3.2, g: -5.4 },
      { f: 12000, q: 1.8, g: -2.0 }
    ]
  },
  {
    id: "dt990-pro",
    name: "Beyerdynamic DT 990 Pro",
    preampDb: -4.4,
    filters: [
      { f: 45, q: 0.7, g: 4.2 },
      { f: 185, q: 1.0, g: -3.1 },
      { f: 2600, q: 1.8, g: 2.2 },
      { f: 8200, q: 3.0, g: -6.2 },
      { f: 11500, q: 2.0, g: -3.0 }
    ]
  },
  {
    id: "beyer-dt1990",
    name: "Beyerdynamic DT 1990 Pro",
    preampDb: -3.8,
    filters: [
      { f: 45, q: 0.7, g: 3.6 },
      { f: 210, q: 1.2, g: -1.9 },
      { f: 4100, q: 2.1, g: 2.4 },
      { f: 8100, q: 3.4, g: -6.5 }
    ]
  },
  {
    id: "moondrop-chu2",
    name: "Moondrop Chu II",
    preampDb: -1.8,
    filters: [
      { f: 90, q: 1.0, g: -1.2 },
      { f: 310, q: 1.4, g: -0.9 },
      { f: 3100, q: 2.1, g: 1.4 },
      { f: 6200, q: 2.6, g: -2.2 },
      { f: 11500, q: 1.7, g: 1.5 }
    ]
  },
  {
    id: "moondrop-aria",
    name: "Moondrop Aria",
    preampDb: -2.0,
    filters: [
      { f: 105, q: 0.9, g: -1.6 },
      { f: 450, q: 1.5, g: -0.8 },
      { f: 2900, q: 1.9, g: 1.7 },
      { f: 6400, q: 2.5, g: -1.5 },
      { f: 12000, q: 1.6, g: 1.8 }
    ]
  },
  {
    id: "galaxy-buds2-pro",
    name: "Samsung Galaxy Buds2 Pro",
    preampDb: -2.2,
    filters: [
      { f: 80, q: 0.9, g: -1.4 },
      { f: 260, q: 1.3, g: 1.1 },
      { f: 4800, q: 2.4, g: -2.4 },
      { f: 8600, q: 2.8, g: -2.6 },
      { f: 12500, q: 1.5, g: 1.4 }
    ]
  },
  {
    id: "bose-qc45",
    name: "Bose QuietComfort 45",
    preampDb: -3.2,
    filters: [
      { f: 85, q: 0.8, g: -2.2 },
      { f: 300, q: 1.3, g: 1.8 },
      { f: 2700, q: 1.7, g: 2.9 },
      { f: 7800, q: 2.6, g: -3.8 },
      { f: 12000, q: 1.5, g: 1.6 }
    ]
  },
  {
    id: "koss-porta-pro",
    name: "Koss Porta Pro",
    preampDb: -4.5,
    filters: [
      { f: 130, q: 0.8, g: -4.8 },
      { f: 450, q: 1.2, g: -1.9 },
      { f: 2900, q: 1.7, g: 3.4 },
      { f: 6200, q: 1.9, g: 4.2 },
      { f: 11000, q: 1.4, g: 3.1 }
    ]
  },
  {
    id: "hyperx-cloud2",
    name: "HyperX Cloud II",
    preampDb: -3.6,
    filters: [
      { f: 100, q: 0.9, g: -2.8 },
      { f: 340, q: 1.4, g: 2.1 },
      { f: 2400, q: 1.8, g: 2.6 },
      { f: 5200, q: 2.2, g: 3.2 },
      { f: 9200, q: 2.8, g: -3.4 }
    ]
  },
  {
    id: "kz-zsn-pro",
    name: "KZ ZSN Pro",
    preampDb: -3.0,
    filters: [
      { f: 95, q: 0.9, g: -3.1 },
      { f: 380, q: 1.3, g: 2.2 },
      { f: 2500, q: 2.4, g: -4.2 },
      { f: 5400, q: 2.6, g: -3.8 },
      { f: 10500, q: 1.8, g: -2.4 }
    ]
  },
  {
    id: "beats-solo3",
    name: "Beats Solo3 Wireless",
    preampDb: -4.8,
    filters: [
      { f: 135, q: 0.7, g: -6.2 },
      { f: 360, q: 1.2, g: -2.4 },
      { f: 2500, q: 1.6, g: 4.1 },
      { f: 5600, q: 1.9, g: 4.4 },
      { f: 11000, q: 1.5, g: 2.8 }
    ]
  },
  {
    id: "hifiman-sundara",
    name: "HiFiMAN Sundara",
    preampDb: -4.5,
    filters: [
      { f: 42, q: 0.7, g: 4.8 },
      { f: 190, q: 1.2, g: -1.2 },
      { f: 2200, q: 1.8, g: 2.6 },
      { f: 6400, q: 2.5, g: -2.1 },
      { f: 10000, q: 2.2, g: -1.8 }
    ]
  },
  {
    id: "akg-k371",
    name: "AKG K371",
    preampDb: -1.8,
    filters: [
      { f: 70, q: 1.0, g: -1.0 },
      { f: 220, q: 1.3, g: 1.2 },
      { f: 3900, q: 2.2, g: 1.9 },
      { f: 8800, q: 2.5, g: -1.4 }
    ]
  },
  {
    id: "shure-se215",
    name: "Shure SE215",
    preampDb: -4.2,
    filters: [
      { f: 120, q: 0.8, g: -3.6 },
      { f: 450, q: 1.3, g: -1.8 },
      { f: 2800, q: 1.7, g: 3.1 },
      { f: 5800, q: 2.0, g: 4.0 },
      { f: 11500, q: 1.4, g: 3.8 }
    ]
  },
  {
    id: "grado-sr80x",
    name: "Grado SR80x",
    preampDb: -4.6,
    filters: [
      { f: 48, q: 0.7, g: 4.8 },
      { f: 240, q: 1.1, g: -1.8 },
      { f: 2100, q: 2.1, g: -4.6 },
      { f: 4800, q: 2.4, g: -3.4 },
      { f: 9200, q: 2.0, g: -2.2 }
    ]
  },
  {
    id: "sony-wf1000xm5",
    name: "Sony WF-1000XM5",
    preampDb: -2.8,
    filters: [
      { f: 110, q: 0.9, g: -2.6 },
      { f: 340, q: 1.4, g: -1.4 },
      { f: 2700, q: 1.8, g: 2.8 },
      { f: 6500, q: 2.2, g: 2.4 },
      { f: 12000, q: 1.6, g: 1.5 }
    ]
  }
];

const AUTO_EQ_MAP = new Map(AUTO_EQ_PROFILES.map(p => [p.id, p]));

export function getAutoEqProfile(id) {
  if (!id || typeof id !== "string") return AUTO_EQ_PROFILES[0];
  return AUTO_EQ_MAP.get(id.trim()) || AUTO_EQ_PROFILES[0];
}

// ── Persistent Stores (Null-Prototype + Prototype-Key Guard) ───────────────

const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);

function isSafeKey(k) {
  return typeof k === "string" && k.length > 0 && !FORBIDDEN_KEYS.has(k);
}

function toNullProtoDict(obj) {
  const out = Object.create(null);
  if (obj && typeof obj === "object" && !Array.isArray(obj)) {
    for (const [k, v] of Object.entries(obj)) {
      if (isSafeKey(k)) out[k] = v;
    }
  }
  return out;
}

let hotCuesStore = toNullProtoDict(readJsonSafe(HOT_CUES_PATH, {}));
let audioMemoryStore = toNullProtoDict(readJsonSafe(AUDIO_MEMORY_PATH, {}));
let trackFeaturesStore = toNullProtoDict(readJsonSafe(TRACK_FEATURES_PATH, {}));
let localLibraryStore = readJsonSafe(LOCAL_LIBRARY_PATH, []);
let loreCacheStore = toNullProtoDict(readJsonSafe(LORE_CACHE_PATH, {}));
let offlineIndexStore = toNullProtoDict(readJsonSafe(OFFLINE_INDEX_PATH, {}));
let dspPresetsStore = readJsonSafe(DSP_PRESETS_PATH, []);
let kanjiReadingsStore = toNullProtoDict(readJsonSafe(KANJI_READINGS_PATH, {}));

const LEGACY_FAKE_DISCORD_CLIENT_ID = "1300000000000000000";

const DEFAULT_FEATURE_SETTINGS = {
  sponsorBlockEnabled: true,
  crossfadeSec: 0,
  vaultDiggerShuffle: true,
  perTrackAudioMemory: true,
  listenBrainzToken: "",
  discordRpcEnabled: true,
  discordClientId: ""
};

function normalizeFeatureSettings(raw = {}) {
  const merged = {
    ...DEFAULT_FEATURE_SETTINGS,
    ...(raw && typeof raw === "object" && !Array.isArray(raw) ? raw : {})
  };
  const rawCid = typeof merged.discordClientId === "string" ? merged.discordClientId.trim() : "";
  merged.discordClientId = (!rawCid || rawCid === LEGACY_FAKE_DISCORD_CLIENT_ID || !/^\d{17,20}$/.test(rawCid))
    ? ""
    : rawCid;
  return merged;
}

const rawSavedFeatureSettings = readJsonSafe(FEATURE_SETTINGS_PATH, {});
let featureSettings = normalizeFeatureSettings(rawSavedFeatureSettings);
if (rawSavedFeatureSettings && rawSavedFeatureSettings.discordClientId === LEGACY_FAKE_DISCORD_CLIENT_ID) {
  try { writeJsonAtomic(FEATURE_SETTINGS_PATH, featureSettings); } catch {}
}

export function getFeatureSettings() {
  return { ...featureSettings };
}

export function updateFeatureSettings(partial = {}) {
  const next = { ...featureSettings };
  if (typeof partial.sponsorBlockEnabled === "boolean") {
    next.sponsorBlockEnabled = partial.sponsorBlockEnabled;
  }
  if (partial.crossfadeSec !== undefined) {
    const n = Number(partial.crossfadeSec);
    if (Number.isFinite(n)) {
      const allowed = [0, 2, 4, 6];
      next.crossfadeSec = allowed.reduce((prev, curr) =>
        Math.abs(curr - n) < Math.abs(prev - n) ? curr : prev, 0);
    }
  }
  if (typeof partial.vaultDiggerShuffle === "boolean") {
    next.vaultDiggerShuffle = partial.vaultDiggerShuffle;
  }
  if (typeof partial.perTrackAudioMemory === "boolean") {
    next.perTrackAudioMemory = partial.perTrackAudioMemory;
  }
  if (typeof partial.listenBrainzToken === "string") {
    next.listenBrainzToken = partial.listenBrainzToken.trim();
  }
  if (typeof partial.discordRpcEnabled === "boolean") {
    next.discordRpcEnabled = partial.discordRpcEnabled;
  }
  if (partial.discordClientId !== undefined) {
    const cid = typeof partial.discordClientId === "string" ? partial.discordClientId.trim() : "";
    if (cid === "") {
      next.discordClientId = "";
    } else if (/^\d{17,20}$/.test(cid)) {
      next.discordClientId = cid;
    } else {
      throw new Error("Discord Application ID must be a 17-20 digit number");
    }
  }
  featureSettings = normalizeFeatureSettings(next);
  writeJsonAtomic(FEATURE_SETTINGS_PATH, featureSettings);
  return { ...featureSettings };
}

// ── Hot Cues (Pads 1..4) ───────────────────────────────────────────────────

export function getHotCues(trackId) {
  if (!trackId || typeof trackId !== "string") return [];
  const tid = trackId.trim();
  if (!isSafeKey(tid) || !Object.hasOwn(hotCuesStore, tid)) return [];
  const list = hotCuesStore[tid];
  return Array.isArray(list) ? list.slice().sort((a, b) => a.pad - b.pad) : [];
}

export function getAllHotCues() {
  return { ...hotCuesStore };
}

export function setHotCue(trackId, { pad, timeSec, note = "" } = {}) {
  const tid = String(trackId || "").trim();
  if (!isSafeKey(tid)) throw new Error("Invalid trackId");
  const p = Math.round(Number(pad));
  if (!Number.isFinite(p) || p < 1 || p > 4) throw new Error("pad must be 1..4");
  const t = Number(timeSec);
  if (!Number.isFinite(t) || t < 0) throw new Error("timeSec must be >= 0");

  const existing = Object.hasOwn(hotCuesStore, tid) && Array.isArray(hotCuesStore[tid]) ? [...hotCuesStore[tid]] : [];
  const cleanNote = String(note || "").trim().slice(0, 60);
  const idx = existing.findIndex(c => c.pad === p);
  const entry = { pad: p, timeSec: Math.round(t * 100) / 100, note: cleanNote, updatedAt: Date.now() };
  if (idx >= 0) existing[idx] = entry;
  else existing.push(entry);
  existing.sort((a, b) => a.pad - b.pad);

  hotCuesStore[tid] = existing;
  writeJsonAtomic(HOT_CUES_PATH, hotCuesStore);
  return existing;
}

export function deleteHotCue(trackId, pad = null) {
  const tid = String(trackId || "").trim();
  if (!isSafeKey(tid)) throw new Error("Invalid trackId");
  if (!Object.hasOwn(hotCuesStore, tid)) return [];
  if (pad === null || pad === undefined) {
    delete hotCuesStore[tid];
    writeJsonAtomic(HOT_CUES_PATH, hotCuesStore);
    return [];
  }
  const p = Math.round(Number(pad));
  const existing = Array.isArray(hotCuesStore[tid]) ? hotCuesStore[tid].filter(c => c.pad !== p) : [];
  if (existing.length > 0) hotCuesStore[tid] = existing;
  else delete hotCuesStore[tid];
  writeJsonAtomic(HOT_CUES_PATH, hotCuesStore);
  return existing;
}

export function mergeHotCues(incoming) {
  if (!incoming || typeof incoming !== "object") return getAllHotCues();
  let changed = false;
  for (const [tid, cues] of Object.entries(incoming)) {
    if (!isSafeKey(tid) || !Array.isArray(cues)) continue;
    const current = Object.hasOwn(hotCuesStore, tid) && Array.isArray(hotCuesStore[tid]) ? [...hotCuesStore[tid]] : [];
    const byPad = new Map(current.map(c => [c.pad, c]));
    for (const c of cues) {
      if (!c || typeof c !== "object") continue;
      const p = Math.round(Number(c.pad));
      const t = Number(c.timeSec);
      if (p < 1 || p > 4 || !Number.isFinite(t) || t < 0) continue;
      const prev = byPad.get(p);
      const incTs = Number(c.updatedAt) || 0;
      const prevTs = Number(prev?.updatedAt) || 0;
      if (!prev || incTs >= prevTs) {
        byPad.set(p, {
          pad: p,
          timeSec: Math.round(t * 100) / 100,
          note: String(c.note || "").trim().slice(0, 60),
          updatedAt: incTs || Date.now()
        });
        changed = true;
      }
    }
    hotCuesStore[tid] = [...byPad.values()].sort((a, b) => a.pad - b.pad);
  }
  if (changed) writeJsonAtomic(HOT_CUES_PATH, hotCuesStore);
  return getAllHotCues();
}

// ── Per-Track Audio Memory & Global DSP Presets ────────────────────────────

export function normalizeEq10Bands(rawBands) {
  if (!Array.isArray(rawBands) || rawBands.length === 0) {
    return [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
  }
  const clamp = (v) => {
    const n = Number(v);
    return Number.isFinite(n) ? Math.max(-12, Math.min(12, Math.round(n * 10) / 10)) : 0;
  };
  if (rawBands.length === 10) {
    return rawBands.map(clamp);
  }
  if (rawBands.length === 5) {
    // Smoothly map legacy 5-band [60, 230, 910, 3600, 12000] -> 10-band [32, 64, 125, 250, 500, 1k, 2k, 4k, 8k, 16k]
    const b = rawBands.map(clamp);
    return [
      b[0],
      b[0],
      Math.round(((b[0] + b[1]) / 2) * 10) / 10,
      b[1],
      Math.round(((b[1] + b[2]) / 2) * 10) / 10,
      b[2],
      Math.round(((b[2] + b[3]) / 2) * 10) / 10,
      b[3],
      Math.round(((b[3] + b[4]) / 2) * 10) / 10,
      b[4]
    ];
  }
  const out = new Array(10).fill(0);
  for (let i = 0; i < Math.min(10, rawBands.length); i++) out[i] = clamp(rawBands[i]);
  return out;
}

function normalizeDspEntry(settings = {}) {
  const num = (v, def, min, max, roundTo = 0) => {
    const n = Number(v);
    if (!Number.isFinite(n)) return def;
    const clamped = Math.max(min, Math.min(max, n));
    if (roundTo > 0) return Math.round(clamped * roundTo) / roundTo;
    return clamped;
  };
  return {
    speed: num(settings.speed, 1.0, 0.5, 2.0, 100),
    pitchSemitones: num(settings.pitchSemitones, 0, -12, 12, 2),
    pitchCorrection: typeof settings.pitchCorrection === "boolean" ? settings.pitchCorrection : true,
    reverbMix: Math.round(num(settings.reverbMix, 0, 0, 100)),
    reverbDelay: Math.round(num(settings.reverbDelay, 65, 20, 120)),
    reverbDecay: num(settings.reverbDecay, 0.55, 0.1, 0.9, 100),
    eqPreset: typeof settings.eqPreset === "string" ? settings.eqPreset : "flat",
    eqBands: normalizeEq10Bands(settings.eqBands),
    autoEqProfile: typeof settings.autoEqProfile === "string" ? settings.autoEqProfile : "off",
    preampDb: num(settings.preampDb, 0, -12, 12, 10),
    stereoBalance: num(settings.stereoBalance, 0, -1, 1, 100),
    monoDownmix: Boolean(settings.monoDownmix),
    stereoWidth: Math.round(num(settings.stereoWidth, 100, 0, 200)),
    haasWidener: Boolean(settings.haasWidener),
    subBassBoost: Math.round(num(settings.subBassBoost, 0, 0, 100)),
    vocalPresence: Math.round(num(settings.vocalPresence, 0, 0, 100)),
    tubeWarmth: Math.round(num(settings.tubeWarmth, 0, 0, 100)),
    compressorPunch: Math.round(num(settings.compressorPunch, 0, 0, 100)),
    crossfeed: Boolean(settings.crossfeed),
    crossfeedStrength: Math.round(num(settings.crossfeedStrength, 55, 10, 100)),
    vocalReduction: Boolean(settings.vocalReduction),
    vocalCutStrength: Math.round(num(settings.vocalCutStrength, 85, 20, 100)),
    lofiCassette: Boolean(settings.lofiCassette),
    lofiGrit: Math.round(num(settings.lofiGrit, 55, 10, 100)),
    orbit8d: Boolean(settings.orbit8d),
    orbitSpeed: num(settings.orbitSpeed, 0.22, 0.05, 0.6, 100),
    vibe: typeof settings.vibe === "string" ? settings.vibe : "custom",
    loudnorm: Boolean(settings.loudnorm),
    updatedAt: Date.now()
  };
}

export function getTrackAudioMemory(trackId) {
  if (!trackId || typeof trackId !== "string") return null;
  const tid = trackId.trim();
  if (!isSafeKey(tid) || !Object.hasOwn(audioMemoryStore, tid)) return null;
  const raw = audioMemoryStore[tid];
  return raw ? normalizeDspEntry(raw) : null;
}

export function setTrackAudioMemory(trackId, settings) {
  const tid = String(trackId || "").trim();
  if (!isSafeKey(tid)) throw new Error("Invalid trackId");
  if (!settings || typeof settings !== "object") throw new Error("settings object required");
  const entry = normalizeDspEntry(settings);
  audioMemoryStore[tid] = entry;
  writeJsonAtomic(AUDIO_MEMORY_PATH, audioMemoryStore);
  return entry;
}

export function deleteTrackAudioMemory(trackId) {
  const tid = String(trackId || "").trim();
  if (!isSafeKey(tid)) return false;
  if (Object.hasOwn(audioMemoryStore, tid)) {
    delete audioMemoryStore[tid];
    writeJsonAtomic(AUDIO_MEMORY_PATH, audioMemoryStore);
    return true;
  }
  return false;
}

export function listDspPresets() {
  if (!Array.isArray(dspPresetsStore)) dspPresetsStore = [];
  return dspPresetsStore.map(p => ({ ...p, settings: normalizeDspEntry(p.settings || {}) }));
}

export function saveDspPreset(name, settings) {
  const cleanName = String(name || "").trim().slice(0, 40);
  if (!cleanName) throw new Error("Preset name is required");
  if (!Array.isArray(dspPresetsStore)) dspPresetsStore = [];
  const normalized = normalizeDspEntry(settings || {});
  const existingIdx = dspPresetsStore.findIndex(p => p.name.toLowerCase() === cleanName.toLowerCase());
  const preset = {
    id: existingIdx >= 0 ? dspPresetsStore[existingIdx].id : `dsp_${crypto.randomBytes(4).toString("hex")}`,
    name: cleanName,
    settings: normalized,
    updatedAt: Date.now()
  };
  if (existingIdx >= 0) dspPresetsStore[existingIdx] = preset;
  else dspPresetsStore.unshift(preset);
  if (dspPresetsStore.length > 40) dspPresetsStore = dspPresetsStore.slice(0, 40);
  writeJsonAtomic(DSP_PRESETS_PATH, dspPresetsStore);
  return preset;
}

export function deleteDspPreset(id) {
  const pid = String(id || "").trim();
  if (!Array.isArray(dspPresetsStore)) return false;
  const before = dspPresetsStore.length;
  dspPresetsStore = dspPresetsStore.filter(p => p.id !== pid);
  if (dspPresetsStore.length !== before) {
    writeJsonAtomic(DSP_PRESETS_PATH, dspPresetsStore);
    return true;
  }
  return false;
}

// ── Sonic Fingerprint Features (BPM, Energy, Brightness, Bass) ─────────────

export function getTrackFeature(trackId) {
  if (!trackId) return null;
  const tid = String(trackId).trim();
  if (!isSafeKey(tid) || !Object.hasOwn(trackFeaturesStore, tid)) return null;
  return trackFeaturesStore[tid] || null;
}

export function getAllTrackFeatures() {
  return { ...trackFeaturesStore };
}

export function setTrackFeature(trackId, feat) {
  const tid = String(trackId || "").trim();
  if (!isSafeKey(tid) || !feat || typeof feat !== "object") return null;
  const entry = {
    bpm: Number.isFinite(Number(feat.bpm)) && Number(feat.bpm) > 0 ? Math.round(Number(feat.bpm)) : null,
    energy: Math.max(0, Math.min(1, Number(feat.energy) || 0)),
    brightness: Math.max(0, Math.min(1, Number(feat.brightness) || 0)),
    bass: Math.max(0, Math.min(1, Number(feat.bass) || 0)),
    updatedAt: Number(feat.updatedAt) || Date.now()
  };
  trackFeaturesStore[tid] = entry;
  writeJsonAtomic(TRACK_FEATURES_PATH, trackFeaturesStore);
  return entry;
}

export function mergeTrackFeatures(incoming) {
  if (!incoming || typeof incoming !== "object") return getAllTrackFeatures();
  let changed = false;
  for (const [tid, feat] of Object.entries(incoming)) {
    if (!isSafeKey(tid) || !feat || typeof feat !== "object") continue;
    const prev = Object.hasOwn(trackFeaturesStore, tid) ? trackFeaturesStore[tid] : null;
    const incTs = Number(feat.updatedAt) || 0;
    const prevTs = Number(prev?.updatedAt) || 0;
    if (!prev || incTs >= prevTs) {
      trackFeaturesStore[tid] = {
        bpm: Number.isFinite(Number(feat.bpm)) && Number(feat.bpm) > 0 ? Math.round(Number(feat.bpm)) : null,
        energy: Math.max(0, Math.min(1, Number(feat.energy) || 0)),
        brightness: Math.max(0, Math.min(1, Number(feat.brightness) || 0)),
        bass: Math.max(0, Math.min(1, Number(feat.bass) || 0)),
        updatedAt: incTs || Date.now()
      };
      changed = true;
    }
  }
  if (changed) writeJsonAtomic(TRACK_FEATURES_PATH, trackFeaturesStore);
  return getAllTrackFeatures();
}

// ── SponsorBlock (Keyless, 30-min Memory Cache) ────────────────────────────

const sponsorCache = new Map();
const SPONSOR_TTL_MS = 30 * 60 * 1000;

export async function getSponsorSegments(videoId) {
  const id = String(videoId || "").trim();
  if (!YT_ID_RE.test(id)) return [];

  const cached = sponsorCache.get(id);
  if (cached && Date.now() < cached.expiresAt) {
    return cached.segments;
  }

  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 4500);
  try {
    const categories = encodeURIComponent(JSON.stringify(["music_offtopic", "intro", "outro"]));
    const url = `https://sponsor.ajay.app/api/skipSegments?videoID=${encodeURIComponent(id)}&categories=${categories}`;
    const res = await fetch(url, {
      headers: { "User-Agent": USER_AGENT, Accept: "application/json" },
      signal: ctrl.signal
    });
    if (!res.ok) {
      sponsorCache.set(id, { segments: [], expiresAt: Date.now() + SPONSOR_TTL_MS });
      return [];
    }
    const data = await res.json();
    const segments = Array.isArray(data)
      ? data
        .filter(s => Array.isArray(s?.segment) && s.segment.length === 2 && s.segment[1] > s.segment[0])
        .map(s => ({
          start: Number(s.segment[0]),
          end: Number(s.segment[1]),
          category: String(s.category || "music_offtopic"),
          uuid: String(s.UUID || "")
        }))
        .sort((a, b) => a.start - b.start)
      : [];

    if (sponsorCache.size > 300) {
      const oldest = sponsorCache.keys().next().value;
      if (oldest !== undefined) sponsorCache.delete(oldest);
    }
    sponsorCache.set(id, { segments, expiresAt: Date.now() + SPONSOR_TTL_MS });
    return segments;
  } catch {
    return [];
  } finally {
    clearTimeout(timer);
  }
}

// ── Keyless Full-Script Lyrics Romanization (Google dt=rm + Structural/KanjiAPI Fallback) ─

const romanizeCache = new Map();
const romanizeInFlight = new Map();
const ROMANIZE_TTL_MS = 2 * 60 * 60 * 1000;
const GOOGLE_ROM_COOLDOWN_MS = 10 * 60 * 1000;
let googleRomCooldownUntil = 0;

const NON_LATIN_SCRIPT_RE = /[\u0370-\u03FF\u0400-\u052F\u0590-\u06FF\u0900-\u0D7F\u0E00-\u0E7F\u1100-\u11FF\u3040-\u30FF\u3130-\u318F\u3400-\u9FFF\uAC00-\uD7AF]/;
const KANJI_RE = /[\u4E00-\u9FFF]/;
const HIRAGANA_RE = /[\u3041-\u3096]/;

function detectRomanizeSourceLang(lines = []) {
  const sample = lines.join("\n");
  if (/[\u3040-\u30FF]/.test(sample)) return "ja";
  if (/[\uAC00-\uD7AF\u1100-\u11FF\u3130-\u318F]/.test(sample)) return "ko";
  if (/[\u4E00-\u9FFF]/.test(sample)) return "zh-CN";
  return "auto";
}

async function fetchGoogleRomanizeChunk(chunkText, sl = "auto") {
  if (Date.now() < googleRomCooldownUntil) {
    return { text: null, rateLimited: true };
  }
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 6500);
  try {
    const body = new URLSearchParams({ q: chunkText }).toString();
    const res = await fetch(
      `https://translate.googleapis.com/translate_a/single?client=gtx&sl=${encodeURIComponent(sl)}&tl=en&dt=rm`,
      {
        method: "POST",
        headers: {
          "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
          "Content-Type": "application/x-www-form-urlencoded;charset=UTF-8",
          Accept: "application/json"
        },
        body,
        signal: ctrl.signal
      }
    );
    if (res.status === 429 || res.status === 403) {
      googleRomCooldownUntil = Date.now() + GOOGLE_ROM_COOLDOWN_MS;
      return { text: null, rateLimited: true };
    }
    if (!res.ok) return { text: null, rateLimited: false };

    const rawText = await res.text();
    if (!rawText || rawText.trimStart().startsWith("<")) {
      googleRomCooldownUntil = Date.now() + GOOGLE_ROM_COOLDOWN_MS;
      return { text: null, rateLimited: true };
    }

    let data = null;
    try {
      data = JSON.parse(rawText);
    } catch {
      googleRomCooldownUntil = Date.now() + GOOGLE_ROM_COOLDOWN_MS;
      return { text: null, rateLimited: true };
    }

    if (!Array.isArray(data) || !Array.isArray(data[0])) {
      return { text: null, rateLimited: false };
    }

    const parts3 = [];
    for (const seg of data[0]) {
      if (Array.isArray(seg) && typeof seg[3] === "string" && seg[3].trim()) {
        parts3.push(seg[3].trim());
      }
    }
    let rom = parts3.join(" ").trim();
    if (!rom) {
      const parts2 = [];
      for (const seg of data[0]) {
        if (Array.isArray(seg) && typeof seg[2] === "string" && seg[2].trim()) {
          parts2.push(seg[2].trim());
        }
      }
      rom = parts2.join(" ").trim();
    }
    return { text: rom || null, rateLimited: false };
  } catch {
    return { text: null, rateLimited: false };
  } finally {
    clearTimeout(timer);
  }
}

// ── Tier 2 Algorithmic Transliterators (Hangul, Cyrillic, Greek, Hepburn Kana, KanjiAPI) ─

const HANGUL_L = ["g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h"];
const HANGUL_V = ["a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"];
const HANGUL_T = ["", "k", "k", "k", "n", "n", "n", "t", "l", "l", "l", "l", "l", "l", "l", "l", "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t"];
const HANGUL_T_LIAISON = ["", "g", "kk", "gs", "n", "nj", "nh", "d", "r", "lg", "lm", "lb", "ls", "lt", "lp", "lh", "m", "b", "bs", "s", "ss", "ng", "j", "ch", "k", "t", "p", ""];
const HANGUL_COMPAT_JAMO = {
  "ㄱ": "g", "ㄲ": "kk", "ㄳ": "gs", "ㄴ": "n", "ㄵ": "nj", "ㄶ": "nh", "ㄷ": "d", "ㄸ": "tt",
  "ㄹ": "r", "ㄺ": "lg", "ㄻ": "lm", "ㄼ": "lb", "ㄽ": "ls", "ㄾ": "lt", "ㄿ": "lp", "ㅀ": "lh",
  "ㅁ": "m", "ㅂ": "b", "ㅃ": "pp", "ㅄ": "bs", "ㅅ": "s", "ㅆ": "ss", "ㅇ": "", "ㅈ": "j",
  "ㅉ": "jj", "ㅊ": "ch", "ㅋ": "k", "ㅌ": "t", "ㅍ": "p", "ㅎ": "h",
  "ㅏ": "a", "ㅐ": "ae", "ㅑ": "ya", "ㅒ": "yae", "ㅓ": "eo", "ㅔ": "e", "ㅕ": "yeo", "ㅖ": "ye",
  "ㅗ": "o", "ㅘ": "wa", "ㅙ": "wae", "ㅚ": "oe", "ㅛ": "yo", "ㅜ": "u", "ㅝ": "wo", "ㅞ": "we",
  "ㅟ": "wi", "ㅠ": "yu", "ㅡ": "eu", "ㅢ": "ui", "ㅣ": "i"
};

function romanizeHangul(str) {
  let out = "";
  for (let i = 0; i < str.length; i++) {
    const code = str.charCodeAt(i);
    if (code >= 0xAC00 && code <= 0xD7A3) {
      const sIndex = code - 0xAC00;
      const l = Math.floor(sIndex / 588);
      const v = Math.floor((sIndex % 588) / 28);
      const t = sIndex % 28;
      let coda = HANGUL_T[t];
      if (t !== 0 && i + 1 < str.length) {
        const nextCode = str.charCodeAt(i + 1);
        if (nextCode >= 0xAC00 && nextCode <= 0xD7A3) {
          const nextL = Math.floor((nextCode - 0xAC00) / 588);
          if (nextL === 11) { // Next syllable begins with ㅇ (vowel onset)
            coda = HANGUL_T_LIAISON[t];
          }
        }
      }
      out += HANGUL_L[l] + HANGUL_V[v] + coda;
    } else if (code >= 0x3131 && code <= 0x3163) {
      out += HANGUL_COMPAT_JAMO[str[i]] ?? "";
    } else if (code >= 0x1100 && code <= 0x1112) {
      out += HANGUL_L[code - 0x1100] ?? "";
    } else if (code >= 0x1161 && code <= 0x1175) {
      out += HANGUL_V[code - 0x1161] ?? "";
    } else if (code >= 0x11A8 && code <= 0x11C2) {
      out += HANGUL_T[code - 0x11A7] ?? "";
    } else {
      out += str[i];
    }
  }
  return out;
}

const CYRILLIC_GREEK_MAP = {
  // Cyrillic
  "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ё": "yo", "ж": "zh", "з": "z",
  "и": "i", "й": "y", "к": "k", "л": "l", "м": "m", "н": "n", "о": "o", "п": "p", "р": "r",
  "с": "s", "т": "t", "у": "u", "ф": "f", "х": "kh", "ц": "ts", "ч": "ch", "ш": "sh", "щ": "shch",
  "ъ": "", "ы": "y", "ь": "", "э": "e", "ю": "yu", "я": "ya",
  "є": "ye", "і": "i", "ї": "yi", "ґ": "g", "ђ": "dj", "ј": "j", "љ": "lj", "њ": "nj", "ћ": "c", "џ": "dz",
  "ў": "w", "қ": "q", "ғ": "gh", "ҳ": "h", "ҷ": "j", "ә": "a", "ө": "o", "ү": "u", "ң": "ng",
  // Greek
  "α": "a", "ά": "a", "β": "v", "γ": "g", "δ": "d", "ε": "e", "έ": "e", "ζ": "z", "η": "i", "ή": "i",
  "θ": "th", "ι": "i", "ί": "i", "ϊ": "i", "ΐ": "i", "κ": "k", "λ": "l", "μ": "m", "ν": "n",
  "ξ": "x", "ο": "o", "ό": "o", "π": "p", "ρ": "r", "σ": "s", "ς": "s", "τ": "t", "υ": "y", "ύ": "y",
  "ϋ": "y", "ΰ": "y", "φ": "f", "χ": "ch", "ψ": "ps", "ω": "o", "ώ": "o"
};

function romanizeCyrillicAndGreek(str) {
  let out = "";
  for (let i = 0; i < str.length; i++) {
    const ch = str[i];
    const lower = ch.toLowerCase();
    if (Object.hasOwn(CYRILLIC_GREEK_MAP, lower)) {
      const mapped = CYRILLIC_GREEK_MAP[lower];
      if (ch !== lower && mapped) {
        out += mapped[0].toUpperCase() + mapped.slice(1);
      } else {
        out += mapped;
      }
    } else {
      out += ch;
    }
  }
  return out;
}

function katakanaToHiragana(str) {
  let out = "";
  for (let i = 0; i < str.length; i++) {
    const code = str.charCodeAt(i);
    if (code >= 0x30A1 && code <= 0x30F6) {
      out += String.fromCharCode(code - 0x60);
    } else {
      out += str[i];
    }
  }
  return out;
}

const KANA_DIGRAPHS = {
  "きゃ": "kya", "きゅ": "kyu", "きょ": "kyo",
  "しゃ": "sha", "しゅ": "shu", "しょ": "sho", "しぇ": "she",
  "ちゃ": "cha", "ちゅ": "chu", "ちょ": "cho", "ちぇ": "che",
  "にゃ": "nya", "にゅ": "nyu", "にょ": "nyo",
  "ひゃ": "hya", "ひゅ": "hyu", "ひょ": "hyo",
  "みゃ": "mya", "みゅ": "myu", "みょ": "myo",
  "りゃ": "rya", "りゅ": "ryu", "りょ": "ryo",
  "ぎゃ": "gya", "ぎゅ": "gyu", "ぎょ": "gyo",
  "じゃ": "ja", "じゅ": "ju", "じょ": "jo", "じぇ": "je",
  "ぢゃ": "ja", "ぢゅ": "ju", "ぢょ": "jo",
  "びゃ": "bya", "びゅ": "byu", "びょ": "byo",
  "ぴゃ": "pya", "ぴゅ": "pyu", "ぴょ": "pyo",
  "ふぁ": "fa", "ふぃ": "fi", "ふぇ": "fe", "ふぉ": "fo", "ふゅ": "fyu",
  "てぃ": "ti", "でぃ": "di", "てゅ": "tyu", "でゅ": "dyu",
  "とぅ": "tu", "どぅ": "du",
  "うぃ": "wi", "うぇ": "we", "うぉ": "wo",
  "ゔぁ": "va", "ゔぃ": "vi", "ゔぇ": "ve", "ゔぉ": "vo", "ゔゅ": "vyu",
  "つぁ": "tsa", "つぃ": "tsi", "つぇ": "tse", "つぉ": "tso"
};

const KANA_SINGLE = {
  "あ": "a", "い": "i", "う": "u", "え": "e", "お": "o",
  "か": "ka", "き": "ki", "く": "ku", "け": "ke", "こ": "ko",
  "さ": "sa", "し": "shi", "す": "su", "せ": "se", "そ": "so",
  "た": "ta", "ち": "chi", "つ": "tsu", "て": "te", "と": "to",
  "な": "na", "に": "ni", "ぬ": "nu", "ね": "ne", "の": "no",
  "は": "ha", "ひ": "hi", "ふ": "fu", "へ": "he", "ほ": "ho",
  "ま": "ma", "み": "mi", "む": "mu", "め": "me", "も": "mo",
  "や": "ya", "ゆ": "yu", "よ": "yo",
  "ら": "ra", "り": "ri", "る": "ru", "れ": "re", "ろ": "ro",
  "わ": "wa", "ゐ": "i", "ゑ": "e", "を": "o", "ん": "n",
  "が": "ga", "ぎ": "gi", "ぐ": "gu", "げ": "ge", "ご": "go",
  "ざ": "za", "じ": "ji", "ず": "zu", "ぜ": "ze", "ぞ": "zo",
  "だ": "da", "ぢ": "ji", "づ": "zu", "で": "de", "ど": "do",
  "ば": "ba", "び": "bi", "ぶ": "bu", "べ": "be", "ぼ": "bo",
  "ぱ": "pa", "ぴ": "pi", "ぷ": "pu", "ぺ": "pe", "ぽ": "po",
  "ゔ": "vu",
  "ぁ": "a", "ぃ": "i", "ぅ": "u", "ぇ": "e", "ぉ": "o",
  "ゃ": "ya", "ゅ": "yu", "ょ": "yo", "ゎ": "wa", "ヵ": "ka", "ヶ": "ke"
};

function kanaToHepburn(rawStr) {
  // Normalize Japanese punctuation and katakana -> hiragana (preserving ー)
  let s = String(rawStr || "")
    .replace(/[「『]/g, '"')
    .replace(/[」』]/g, '"')
    .replace(/、/g, ", ")
    .replace(/。/g, ". ")
    .replace(/[・　]/g, " ")
    .replace(/[〜～]/g, "~")
    .replace(/！/g, "!")
    .replace(/？/g, "?")
    .replace(/（/g, "(")
    .replace(/）/g, ")");

  s = katakanaToHiragana(s);
  // Expand kana iteration marks ゝ/ゞ
  s = s.replace(/(.)[ゝヽ]/g, "$1$1").replace(/(.)[ゞヾ]/g, "$1$1");

  let out = "";
  let i = 0;
  while (i < s.length) {
    const ch = s[i];

    // Sokuon (っ) gemination
    if (ch === "っ") {
      const nextPair = s.slice(i + 1, i + 3);
      const nextSingle = s[i + 1] || "";
      const nextRom = KANA_DIGRAPHS[nextPair] || KANA_SINGLE[nextSingle] || "";
      if (nextRom) {
        if (nextRom.startsWith("ch")) {
          out += "t";
        } else if (/^[a-z]/.test(nextRom) && !/^[aeiou]/.test(nextRom)) {
          out += nextRom[0];
        }
      }
      i += 1;
      continue;
    }

    // Long vowel mark (ー)
    if (ch === "ー") {
      const lastChar = out[out.length - 1] || "";
      if (/[aeiou]/i.test(lastChar)) {
        out += lastChar.toLowerCase();
      }
      i += 1;
      continue;
    }

    // Syllabic ん before vowels or y -> n'
    if (ch === "ん") {
      const nextPair = s.slice(i + 1, i + 3);
      const nextSingle = s[i + 1] || "";
      const nextRom = KANA_DIGRAPHS[nextPair] || KANA_SINGLE[nextSingle] || "";
      if (nextRom && /^[aeiouy]/.test(nextRom)) {
        out += "n'";
      } else {
        out += "n";
      }
      i += 1;
      continue;
    }

    // Standalone particle は -> wa, へ -> e, を -> o with clean spacing
    const prevIsSpaceOrStart = i === 0 || /[\s,."'(]/.test(s[i - 1]);
    const nextIsSpaceOrEnd = i + 1 >= s.length || /[\s,."')!?]/.test(s[i + 1]);
    if (ch === "は" && prevIsSpaceOrStart && nextIsSpaceOrEnd) {
      out += "wa";
      i += 1;
      continue;
    }
    if (ch === "へ" && prevIsSpaceOrStart && nextIsSpaceOrEnd) {
      out += "e";
      i += 1;
      continue;
    }
    if (ch === "を") {
      if (out.length > 0 && !/[\s"'(]$/.test(out)) out += " ";
      out += "o";
      if (i + 1 < s.length && !/[\s,."')!?]/.test(s[i + 1])) out += " ";
      i += 1;
      continue;
    }

    // Digraphs
    const pair = s.slice(i, i + 2);
    if (Object.hasOwn(KANA_DIGRAPHS, pair)) {
      out += KANA_DIGRAPHS[pair];
      i += 2;
      continue;
    }

    // Single kana
    if (Object.hasOwn(KANA_SINGLE, ch)) {
      out += KANA_SINGLE[ch];
      i += 1;
      continue;
    }

    out += ch;
    i += 1;
  }

  return out;
}

// Curated high-frequency lyrical compound & word readings (longest-match first)
// Optional 3rd element `true` marks verb/adjective stems that attach directly to following Hiragana okurigana.
const JP_LYRIC_COMPOUND_MAP = [
  ["何もかも", "なにもかも"],
  ["何もない", "なにもない"],
  ["吹き飛ば", "ふきとば", true],
  ["突っ込", "つっこ", true],
  ["呑み込", "のみこ", true],
  ["飲み込", "のみこ", true],
  ["愛して", "あいして"],
  ["水溜り", "みずたまり"],
  ["水たまり", "みずたまり"],
  ["大きい", "おおきい"],
  ["大きな", "おおきな"],
  ["待って", "まって"],
  ["呼んで", "よんで"],
  ["捨てて", "すてて"],
  ["欲しい", "ほしい"],
  ["過ぎる", "すぎる"],
  ["言えぬ", "いえぬ"],
  ["言った", "いった"],
  ["聞いた", "きいた"],
  ["聴いた", "きいた"],
  ["合った", "あった"],
  ["会った", "あった"],
  ["丸く", "まるく"],
  ["酷い", "ひどい"],
  ["壊す", "こわす"],
  ["壊れ", "こわれ", true],
  ["貴方", "あなた"],
  ["本当", "ほんとう"],
  ["生活", "せいかつ"],
  ["退屈", "たいくつ"],
  ["窮屈", "きゅうくつ"],
  ["社会", "しゃかい"],
  ["青嵐", "せいらん"],
  ["言葉", "ことば"],
  ["僕ら", "ぼくら"],
  ["僕達", "ぼくたち"],
  ["君ら", "きみら"],
  ["誰も", "だれも"],
  ["随分", "ずいぶん"],
  ["思い", "おもい"],
  ["想い", "おもい"],
  ["気分", "きぶん"],
  ["世界", "せかい"],
  ["未来", "みらい"],
  ["時間", "じかん"],
  ["笑顔", "えがお"],
  ["昨日", "きのう"],
  ["今日", "きょう"],
  ["明日", "あした"],
  ["夜空", "よぞら"],
  ["太陽", "たいよう"],
  ["人々", "ひとびと"],
  ["日々", "ひび"],
  ["時々", "ときどき"],
  ["様々", "さまざま"],
  ["段々", "だんだん"],
  ["徐々", "じょじょ"],
  ["嵐", "あらし"],
  ["風", "かぜ"],
  ["雨", "あめ"],
  ["空", "そら"],
  ["街", "まち"],
  ["足", "あし"],
  ["目", "め"],
  ["型", "かた"],
  ["心", "こころ"],
  ["涙", "なみだ"],
  ["君", "きみ"],
  ["僕", "ぼく"],
  ["私", "わたし"],
  ["俺", "おれ"],
  ["夢", "ゆめ"],
  ["光", "ひかり"],
  ["闇", "やみ"],
  ["声", "こえ"],
  ["音", "おと"],
  ["歌", "うた"],
  ["花", "はな"],
  ["海", "うみ"],
  ["星", "ほし"],
  ["月", "つき"],
  ["雪", "ゆき"],
  ["春", "はる"],
  ["夏", "なつ"],
  ["秋", "あき"],
  ["冬", "ふゆ"],
  ["今", "いま"],
  ["時", "とき"],
  ["人", "ひと"],
  ["愛", "あい"],
  ["恋", "こい"],
  ["命", "いのち"],
  ["死", "し"],
  ["生", "い", true]
].sort((a, b) => b[0].length - a[0].length);

async function fetchKanjiReadingsBatch(kanjiChars = []) {
  const missing = kanjiChars.filter((ch) => !Object.hasOwn(kanjiReadingsStore, ch));
  if (!missing.length) return;

  let dirty = false;
  const BATCH_SIZE = 6;
  for (let i = 0; i < missing.length; i += BATCH_SIZE) {
    const batch = missing.slice(i, i + BATCH_SIZE);
    await Promise.all(
      batch.map(async (ch) => {
        const ctrl = new AbortController();
        const timer = setTimeout(() => ctrl.abort(), 4000);
        try {
          const res = await fetch(`https://kanjiapi.dev/v1/kanji/${encodeURIComponent(ch)}`, {
            headers: {
              "User-Agent": "Resonance/1.1.1",
              Accept: "application/json"
            },
            signal: ctrl.signal
          });
          if (!res.ok) return;
          const j = await res.json();
          if (j && typeof j === "object") {
            kanjiReadingsStore[ch] = {
              kun: Array.isArray(j.kun_readings) ? j.kun_readings : [],
              on: Array.isArray(j.on_readings) ? j.on_readings : []
            };
            dirty = true;
          }
        } catch {
          // Ignore transient failure for single kanji
        } finally {
          clearTimeout(timer);
        }
      })
    );
  }
  if (dirty) {
    try {
      writeJsonAtomic(KANJI_READINGS_PATH, kanjiReadingsStore);
    } catch {}
  }
}

function cleanReadingStem(reading, stripDot = true) {
  let s = String(reading || "").replace(/^-+|-+$/g, "");
  if (stripDot && s.includes(".")) {
    s = s.split(".")[0];
  }
  return katakanaToHiragana(s).trim();
}

function pickKanjiReadingInContext(ch, prevChar, restStr) {
  const entry = Object.hasOwn(kanjiReadingsStore, ch) ? kanjiReadingsStore[ch] : null;
  if (!entry) return null;
  const kuns = Array.isArray(entry.kun) ? entry.kun : [];
  const ons = Array.isArray(entry.on) ? entry.on : [];

  const nextChar = restStr[0] || "";
  const prevIsKanji = Boolean(prevChar && KANJI_RE.test(prevChar));
  const nextIsKanji = Boolean(nextChar && KANJI_RE.test(nextChar));
  const nextIsHiragana = Boolean(nextChar && HIRAGANA_RE.test(nextChar));

  // 1. Followed by Hiragana: match kun reading with okurigana first
  if (nextIsHiragana && kuns.length) {
    let bestFullStem = null;
    let bestFullLen = 0;
    let bestFirstCharStem = null;
    for (const raw of kuns) {
      const normalized = String(raw || "").replace(/^-+|-+$/g, "");
      if (normalized.includes(".")) {
        const [stem, okuri] = normalized.split(".");
        if (stem && okuri) {
          if (restStr.startsWith(okuri) && okuri.length > bestFullLen) {
            bestFullLen = okuri.length;
            bestFullStem = katakanaToHiragana(stem);
          } else if (!bestFirstCharStem && restStr.startsWith(okuri[0])) {
            bestFirstCharStem = katakanaToHiragana(stem);
          }
        }
      }
    }
    if (bestFullStem) return bestFullStem;
    if (bestFirstCharStem) return bestFirstCharStem;

    for (const raw of kuns) {
      const stem = cleanReadingStem(raw, true);
      if (stem) return stem;
    }
  }

  // 2. Adjacent to another Kanji (jukugo compound): prefer on reading
  if ((prevIsKanji || nextIsKanji) && ons.length) {
    for (const raw of ons) {
      const stem = cleanReadingStem(raw, true);
      if (stem) return stem;
    }
  }

  // 3. Standalone Kanji: prefer kun reading, else on reading
  for (const raw of kuns) {
    const stem = cleanReadingStem(raw, true);
    if (stem) return stem;
  }
  for (const raw of ons) {
    const stem = cleanReadingStem(raw, true);
    if (stem) return stem;
  }
  return null;
}

function applyJapaneseCompoundMap(line) {
  let s = String(line || "");
  for (const [word, reading, isStem] of JP_LYRIC_COMPOUND_MAP) {
    if (!s.includes(word)) continue;
    let idx = 0;
    let nextStr = "";
    while (idx < s.length) {
      const pos = s.indexOf(word, idx);
      if (pos < 0) {
        nextStr += s.slice(idx);
        break;
      }
      nextStr += s.slice(idx, pos);
      const before = nextStr[nextStr.length - 1] || "";
      const after = s[pos + word.length] || "";
      const leadSpace = before && !/[\s"'「『（(]/.test(before) ? " " : "";
      if (!isStem && (after === "は" || after === "へ" || after === "を")) {
        const afterPart = s[pos + word.length + 1] || "";
        const postPartSpace = afterPart && !/[\s,."')!?」』）]/.test(afterPart) ? " " : "";
        nextStr += `${leadSpace}${reading} ${after}${postPartSpace}`;
        idx = pos + word.length + 1;
      } else {
        const trailSpace =
          after &&
          !/[\s,."')!?」』）]/.test(after) &&
          !(isStem && HIRAGANA_RE.test(after))
            ? " "
            : "";
        nextStr += `${leadSpace}${reading}${trailSpace}`;
        idx = pos + word.length;
      }
    }
    s = nextStr;
  }
  // Expand remaining Kanji iteration marks (々)
  s = s.replace(/([\u4E00-\u9FFF])々/g, "$1$1").replace(/々/g, "");
  return s;
}

function convertKanjiLineToKana(line) {
  let out = "";
  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (KANJI_RE.test(ch)) {
      const prev = i > 0 ? line[i - 1] : "";
      const rest = line.slice(i + 1);
      const reading = pickKanjiReadingInContext(ch, prev, rest);
      if (reading) {
        const prevIsKanji = Boolean(prev && KANJI_RE.test(prev));
        const nextIsKanji = Boolean(rest[0] && KANJI_RE.test(rest[0]));
        const nextIsHiragana = Boolean(rest[0] && HIRAGANA_RE.test(rest[0]));
        if (!prevIsKanji && out.length > 0 && !/[\s"'(]$/.test(out)) {
          out += " ";
        }
        out += reading;
        if (!nextIsKanji && !nextIsHiragana && rest.length > 0 && !/^[\s,."')!?]/.test(rest[0])) {
          out += " ";
        }
      } else {
        out += ch;
      }
    } else {
      out += ch;
    }
  }
  return out;
}

function polishRomanizedLine(text) {
  let s = String(text || "")
    .replace(/\s+([,.;:!?])/g, "$1")
    .replace(/\(\s+/g, "(")
    .replace(/\s+\)/g, ")")
    .replace(/\s{2,}/g, " ")
    .trim();
  if (s && /^[a-z]/.test(s)) {
    s = s[0].toUpperCase() + s.slice(1);
  }
  return s;
}

async function fallbackRomanizeLines(linesByIdx, sl) {
  const results = new Map();
  const preparedJp = new Map();
  const uniqueKanji = new Set();

  // First pass: compound map for Japanese / CJK lines & collect remaining unique Kanji
  for (const [idx, rawLine] of linesByIdx.entries()) {
    const hasKanji = KANJI_RE.test(rawLine);
    const hasKana = /[\u3040-\u30FF]/.test(rawLine);
    if (hasKanji && (sl === "ja" || hasKana || sl === "auto")) {
      const mapped = applyJapaneseCompoundMap(rawLine);
      preparedJp.set(idx, mapped);
      for (const ch of mapped) {
        if (KANJI_RE.test(ch)) uniqueKanji.add(ch);
      }
    }
  }

  if (uniqueKanji.size > 0) {
    await fetchKanjiReadingsBatch([...uniqueKanji]);
  }

  for (const [idx, rawLine] of linesByIdx.entries()) {
    let s = preparedJp.has(idx) ? preparedJp.get(idx) : rawLine;
    if (KANJI_RE.test(s) && (preparedJp.has(idx) || sl === "ja")) {
      s = convertKanjiLineToKana(s);
    }
    if (/[\u3040-\u30FF]/.test(s)) {
      s = kanaToHepburn(s);
    }
    if (/[\uAC00-\uD7AF\u1100-\u11FF\u3130-\u318F]/.test(s)) {
      s = romanizeHangul(s);
    }
    if (/[\u0370-\u03FF\u0400-\u052F]/.test(s)) {
      s = romanizeCyrillicAndGreek(s);
    }
    results.set(idx, polishRomanizedLine(s));
  }
  return results;
}

export async function romanizeLyricsLines(lines = [], trackKey = "") {
  const input = Array.isArray(lines) ? lines.map(l => String(l ?? "")) : [];
  if (!input.length) return [];

  const cacheId = trackKey
    ? `k:${String(trackKey).trim()}:${input.length}`
    : `h:${crypto.createHash("sha1").update(input.join("\n")).digest("hex").slice(0, 16)}`;

  const hit = romanizeCache.get(cacheId);
  if (hit && Date.now() < hit.expiresAt && hit.lines.length === input.length) {
    return hit.lines;
  }

  if (romanizeInFlight.has(cacheId)) {
    return romanizeInFlight.get(cacheId);
  }

  const work = (async () => {
    const out = new Array(input.length).fill("");
    const targetIndices = [];
    for (let i = 0; i < input.length; i++) {
      if (NON_LATIN_SCRIPT_RE.test(input[i])) {
        targetIndices.push(i);
      }
    }
    if (!targetIndices.length) return out;

    const sl = detectRomanizeSourceLang(targetIndices.map(i => input[i]));

    // Tier 1: Google Translate dt=rm with " || " delimiter (batches up to 22 lines / ~1300 chars)
    if (Date.now() >= googleRomCooldownUntil) {
      const chunks = [];
      let cur = [];
      let curLen = 0;
      for (const idx of targetIndices) {
        const clean = input[idx].replace(/[\r\n]+/g, " ").trim();
        const escaped = clean.replace(/\|/g, "__PIPE__");
        const addLen = escaped.length + (cur.length > 0 ? 4 : 0);
        if (cur.length >= 22 || (cur.length > 0 && curLen + addLen > 1300)) {
          chunks.push(cur);
          cur = [];
          curLen = 0;
        }
        cur.push({ idx, text: clean, escaped });
        curLen += addLen;
      }
      if (cur.length) chunks.push(cur);

      let abortedOnRateLimit = false;
      for (const chunk of chunks) {
        if (abortedOnRateLimit || Date.now() < googleRomCooldownUntil) break;
        const joined = chunk.map(c => c.escaped).join(" || ");
        const { text: romBlock, rateLimited } = await fetchGoogleRomanizeChunk(joined, sl);
        if (rateLimited) {
          abortedOnRateLimit = true;
          break;
        }
        if (romBlock) {
          const split = romBlock.replace(/\r?\n/g, " ").split(/\s*\|\|\s*/);
          if (split.length === chunk.length) {
            for (let i = 0; i < chunk.length; i++) {
              const r = split[i].replace(/__PIPE__/g, "|").replace(/\s+/g, " ").trim();
              if (r && r !== chunk[i].text) {
                out[chunk[i].idx] = r;
              }
            }
          }
        }
      }
    }

    // Tier 2: Zero-rate-limit structural + kanjiapi.dev fallback for any missing or incomplete lines
    const remaining = new Map();
    for (const idx of targetIndices) {
      if (!out[idx] || NON_LATIN_SCRIPT_RE.test(out[idx])) {
        const sourceText = out[idx] && NON_LATIN_SCRIPT_RE.test(out[idx]) ? out[idx] : input[idx];
        remaining.set(idx, sourceText.replace(/[\r\n]+/g, " ").trim());
      }
    }

    if (remaining.size > 0) {
      const fallbackMap = await fallbackRomanizeLines(remaining, sl);
      for (const [idx, rom] of fallbackMap.entries()) {
        if (rom && rom !== input[idx].trim()) {
          out[idx] = rom;
        }
      }
    }

    // Only cache when EVERY target line is non-empty and completely free of non-Latin script
    const allClean = targetIndices.every((idx) => Boolean(out[idx]) && !NON_LATIN_SCRIPT_RE.test(out[idx]));
    if (allClean) {
      if (romanizeCache.size > 200) {
        const oldest = romanizeCache.keys().next().value;
        if (oldest !== undefined) romanizeCache.delete(oldest);
      }
      romanizeCache.set(cacheId, { lines: out, expiresAt: Date.now() + ROMANIZE_TTL_MS });
    }
    return out;
  })();

  romanizeInFlight.set(cacheId, work);
  try {
    return await work;
  } finally {
    romanizeInFlight.delete(cacheId);
  }
}

// ── Liner Notes & Song Lore (MusicBrainz WS/2 + Validated Wikipedia REST) ──

const LORE_SCHEMA_VERSION = 2;

function cleanLoreTitle(raw) {
  let s = String(raw || "").trim();
  s = s.replace(/\s*\|.*$/, "");
  s = s.replace(/【[^】]*】/g, " ").replace(/『([^』]*)』/g, " $1 ").replace(/「([^」]*)」/g, " $1 ");
  s = s.replace(/[\(\[（](?:[^)\]）]*?\b(?:official|video|music video|mv|m\/v|audio|lyric(?:s)?|visualizer|hd|4k|hq|live|remaster(?:ed)?|explicit|clean|prod\.?\s*by|sub(?:bed)?|ost|full|ver\.?|version|sped up|slowed|reverb|nightcore|pv|cm|tv\s*size)\b[^)\]）]*)[\)\]）]/gi, " ");
  s = s.replace(/\s*[\(\[]?\b(?:ft\.?|feat\.?|featuring)\b[^)\]]*[\)\]]?/gi, " ");
  s = s.replace(/[\(\[\{（]\s*[\)\]\}）]/g, " ");
  s = s.replace(/["""'']/g, "");
  return s.replace(/\s{2,}/g, " ").trim();
}

function cleanLoreArtist(raw) {
  let s = String(raw || "").trim();
  s = s.replace(/\s*-\s*Topic$/i, "").replace(/VEVO$/i, "");
  s = s.replace(/\b(Official|Music|Channel|Records|Recordings|TV|Lyrics|YouTube)\b/gi, "");
  s = s.replace(/\s{2,}/g, " ").trim();
  if (/^(7clouds|nocopyrightsounds|ncs|trap nation|proximity|mrsuicidesheep|nightcore|chill nation|unique vibes|local file|unknown artist)$/i.test(s)) {
    return "";
  }
  return s;
}

function normLoreStr(s) {
  return String(s || "")
    .normalize("NFKC")
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim();
}

function compactLoreStr(s) {
  return normLoreStr(s).replace(/\s+/g, "");
}

function loreSimilarity(a, b) {
  const ca = compactLoreStr(a);
  const cb = compactLoreStr(b);
  if (!ca || !cb) return 0;
  if (ca === cb) return 100;
  if (ca.length >= 2 && cb.length >= 2) {
    if (cb.includes(ca)) return Math.round(72 + (ca.length / cb.length) * 24);
    if (ca.includes(cb)) return Math.round(68 + (cb.length / ca.length) * 24);
  }
  // Token overlap (for Latin/space-separated) + bigram Dice (for CJK/Japanese/Korean)
  const ta = new Set(normLoreStr(a).split(" ").filter(Boolean));
  const tb = new Set(normLoreStr(b).split(" ").filter(Boolean));
  let tokHit = 0;
  for (const w of ta) if (tb.has(w)) tokHit++;
  const tokScore = ta.size && tb.size ? (2 * tokHit) / (ta.size + tb.size) * 85 : 0;

  let bigramScore = 0;
  if (ca.length >= 2 && cb.length >= 2) {
    const ba = new Set();
    const bb = new Set();
    for (let i = 0; i < ca.length - 1; i++) ba.add(ca.slice(i, i + 2));
    for (let i = 0; i < cb.length - 1; i++) bb.add(cb.slice(i, i + 2));
    let bh = 0;
    for (const g of ba) if (bb.has(g)) bh++;
    bigramScore = (2 * bh) / (ba.size + bb.size) * 85;
  }
  return Math.round(Math.max(tokScore, bigramScore));
}

function extractLoreCandidates(rawTitle, rawArtist) {
  const cleanedTitle = cleanLoreTitle(rawTitle);
  const cleanedUploader = cleanLoreArtist(rawArtist);
  const uploaderParts = cleanedUploader
    .split(/\s*[\/,&×・]\s*/g)
    .map(p => cleanLoreArtist(p))
    .filter(Boolean);

  const artistCandidates = [];
  const titleCandidates = [];
  const pushUnique = (arr, val) => {
    const v = String(val || "").trim();
    if (v && !arr.some(x => x.toLowerCase() === v.toLowerCase())) arr.push(v);
  };

  // Detect "Artist - Track" embedded inside YouTube title (very common on official MVs like "ヨルシカ - 千鳥")
  const dashMatch = cleanedTitle.match(/^(.+?)\s+[-–—]\s+(.+)$/);
  if (dashMatch) {
    const left = cleanLoreArtist(dashMatch[1]);
    const right = dashMatch[2].trim();
    if (left) pushUnique(artistCandidates, left);
    if (right) pushUnique(titleCandidates, right);
  }

  // Detect "Track / Artist" pattern (common on Japanese uploads)
  const slashMatch = !dashMatch && cleanedTitle.match(/^(.+?)\s*\/\s*(.+)$/);
  if (slashMatch) {
    const left = slashMatch[1].trim();
    const right = cleanLoreArtist(slashMatch[2]);
    if (left) pushUnique(titleCandidates, left);
    if (right) pushUnique(artistCandidates, right);
  }

  for (const part of uploaderParts) pushUnique(artistCandidates, part);
  if (cleanedUploader) pushUnique(artistCandidates, cleanedUploader);
  pushUnique(titleCandidates, cleanedTitle);

  return {
    primaryTitle: titleCandidates[0] || rawTitle,
    primaryArtist: artistCandidates[0] || cleanedUploader || "",
    titleCandidates: titleCandidates.slice(0, 3),
    artistCandidates: artistCandidates.slice(0, 4)
  };
}

function scoreMbRecording(rec, targetTitle, artistCandidates, rawTitleLower) {
  const recTitle = String(rec?.title || "");
  const titleScore = loreSimilarity(targetTitle, recTitle);
  if (titleScore < 50) return -1;

  const credits = Array.isArray(rec["artist-credit"]) ? rec["artist-credit"] : [];
  const recArtists = [];
  for (const c of credits) {
    if (c?.name) recArtists.push(c.name);
    if (c?.artist?.name) recArtists.push(c.artist.name);
    if (c?.artist?.["sort-name"]) recArtists.push(c.artist["sort-name"]);
    if (Array.isArray(c?.artist?.aliases)) {
      for (const al of c.artist.aliases) if (al?.name) recArtists.push(al.name);
    }
  }

  let artistScore = 0;
  if (artistCandidates.length > 0 && recArtists.length > 0) {
    for (const ac of artistCandidates) {
      for (const ra of recArtists) {
        artistScore = Math.max(artistScore, loreSimilarity(ac, ra));
      }
    }
    if (artistScore < 42) return -1; // Reject completely wrong artist!
  }

  // Penalize remixes/covers/karaoke/live/instrumental unless user's title actually asked for it
  const variantWords = ["remix", "cover", "karaoke", "instrumental", "live", "nightcore", "sped up", "slowed", "piano ver", "8-bit", "acoustic"];
  const recLower = recTitle.toLowerCase();
  let penalty = 0;
  for (const vw of variantWords) {
    if (recLower.includes(vw) && !rawTitleLower.includes(vw)) {
      penalty += 45;
    }
  }
  const mbScore = Number(rec.score) || 0;
  const hasOfficialRelease = Array.isArray(rec.releases) && rec.releases.some(r => r.status === "Official");
  return titleScore * 1.35 + artistScore * 1.15 + mbScore * 0.2 + (hasOfficialRelease ? 12 : 0) - penalty;
}

const MUSIC_WIKI_RE = /\b(song|single|album|ep|band|musician|singer|songwriter|vocalist|rapper|composer|producer|dj|duo|trio|group|record|music|musical|rock|pop|hip[- ]hop|jazz|electronic|anime|soundtrack|discography|label|released|debut|studio|track|vocaloid)\b/i;

async function fetchJsonWithTimeout(url, ms = 5500) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), ms);
  try {
    const res = await fetch(url, {
      headers: { "User-Agent": USER_AGENT, Accept: "application/json" },
      signal: ctrl.signal
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

async function fetchWikiSummary(queryTitle, { mustBeMusic = true, expectedNames = [], lang = "en" } = {}) {
  if (!queryTitle || queryTitle.length < 2) return null;
  const slug = encodeURIComponent(queryTitle.trim().replace(/\s+/g, "_"));
  const data = await fetchJsonWithTimeout(`https://${lang}.wikipedia.org/api/rest_v1/page/summary/${slug}`, 5000);
  if (!data || data.type === "disambiguation" || !data.extract || data.extract.length < 40) return null;

  const extract = String(data.extract);
  const desc = String(data.description || "");
  const combined = `${data.title || ""} ${desc} ${extract}`;

  if (mustBeMusic && lang === "en" && !MUSIC_WIKI_RE.test(combined)) {
    return null;
  }
  if (expectedNames.length > 0 && lang === "en") {
    const lower = combined.toLowerCase();
    const matched = expectedNames.some(n => {
      const clean = String(n || "").trim().toLowerCase();
      return clean.length >= 2 && lower.includes(clean);
    });
    if (!matched && !MUSIC_WIKI_RE.test(desc)) return null;
  }

  return {
    title: data.title || queryTitle,
    summary: extract,
    wikiUrl: data.content_urls?.desktop?.page || `https://${lang}.wikipedia.org/wiki/${slug}`,
    thumbnail: data.thumbnail?.source || null
  };
}

async function searchWikiMusicPage(query, expectedNames = []) {
  if (!query || query.trim().length < 2) return null;
  const url = `https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encodeURIComponent(query)}&srlimit=4&format=json`;
  const data = await fetchJsonWithTimeout(url, 5000);
  const hits = data?.query?.search;
  if (!Array.isArray(hits) || !hits.length) return null;
  for (const h of hits) {
    const snippet = `${h.title || ""} ${h.snippet || ""}`;
    if (!MUSIC_WIKI_RE.test(snippet)) continue;
    const summary = await fetchWikiSummary(h.title, { mustBeMusic: true, expectedNames });
    if (summary) return summary;
  }
  return null;
}

export async function getSongLore({ id = "", title = "", artist = "", force = false } = {}) {
  const rawTitle = String(title || "").trim();
  const rawArtist = String(artist || "").trim();
  if (!rawTitle && !rawArtist) throw new Error("title or artist is required");

  const { primaryTitle, primaryArtist, titleCandidates, artistCandidates } = extractLoreCandidates(rawTitle, rawArtist);
  const rawTitleLower = rawTitle.toLowerCase();

  const cacheKey = id
    ? `id:${String(id).trim()}`
    : `ta:${primaryArtist.toLowerCase()}::${primaryTitle.toLowerCase()}`;

  if (!force && isSafeKey(cacheKey) && Object.hasOwn(loreCacheStore, cacheKey)) {
    const cached = loreCacheStore[cacheKey];
    if (cached && cached.schemaVersion === LORE_SCHEMA_VERSION) {
      return cached;
    }
  }

  const result = {
    schemaVersion: LORE_SCHEMA_VERSION,
    title: primaryTitle || rawTitle,
    artist: primaryArtist || rawArtist,
    artistEn: null,
    album: null,
    year: null,
    label: null,
    country: null,
    tags: [],
    summary: null,
    summaryScope: null,
    wikiUrl: null,
    thumbnail: null,
    cachedAt: Date.now()
  };

  // 1. MusicBrainz WS/2 Recording Lookup with strict title + artist validation
  const mbQueries = [];
  if (primaryArtist && primaryTitle) {
    mbQueries.push(`recording:"${primaryTitle.replace(/"/g, "")}" AND artist:"${primaryArtist.replace(/"/g, "")}"`);
    if (artistCandidates[1]) {
      mbQueries.push(`recording:"${primaryTitle.replace(/"/g, "")}" AND artist:"${artistCandidates[1].replace(/"/g, "")}"`);
    }
  } else if (primaryTitle) {
    mbQueries.push(`recording:"${primaryTitle.replace(/"/g, "")}"`);
  }

  let bestRecording = null;
  let bestRecScore = -1;
  for (const q of mbQueries) {
    const mbUrl = `https://musicbrainz.org/ws/2/recording/?query=${encodeURIComponent(q)}&limit=10&fmt=json`;
    const data = await fetchJsonWithTimeout(mbUrl, 6000);
    if (data && Array.isArray(data.recordings)) {
      for (const rec of data.recordings) {
        const sc = scoreMbRecording(rec, primaryTitle, artistCandidates, rawTitleLower);
        if (sc > bestRecScore) {
          bestRecScore = sc;
          bestRecording = rec;
        }
      }
      if (bestRecording && bestRecScore >= 165) break;
    }
  }

  let matchedArtistMbid = null;
  if (bestRecording && bestRecScore >= 115) {
    if (bestRecording.title) result.title = bestRecording.title;
    const credit = Array.isArray(bestRecording["artist-credit"]) && bestRecording["artist-credit"][0];
    if (credit?.name) result.artist = credit.name;
    if (credit?.artist?.id) matchedArtistMbid = credit.artist.id;

    const releases = Array.isArray(bestRecording.releases) ? bestRecording.releases : [];
    const primaryRel =
      releases.find(r => r.status === "Official" && r.date && r.title) ||
      releases.find(r => r.date && r.title) ||
      releases[0];
    if (primaryRel) {
      result.album = primaryRel.title || null;
      if (primaryRel.date) {
        const ym = String(primaryRel.date).match(/^(\d{4})/);
        if (ym) result.year = ym[1];
      }
      result.country = primaryRel.country || null;
      if (Array.isArray(primaryRel["label-info"]) && primaryRel["label-info"][0]?.label?.name) {
        result.label = primaryRel["label-info"][0].label.name;
      }
    }
    if (!result.year && bestRecording["first-release-date"]) {
      const ym = String(bestRecording["first-release-date"]).match(/^(\d{4})/);
      if (ym) result.year = ym[1];
    }
    if (Array.isArray(bestRecording.tags)) {
      result.tags = bestRecording.tags
        .sort((a, b) => (b.count || 0) - (a.count || 0))
        .slice(0, 6)
        .map(t => t.name)
        .filter(Boolean);
    }
  }

  // 2. MusicBrainz Artist lookup (resolves English/Latin alias e.g. "ヨルシカ" -> "Yorushika", country & genre tags!)
  const artistLookupNames = [];
  if (result.artist) artistLookupNames.push(result.artist);
  for (const ac of artistCandidates) {
    if (!artistLookupNames.some(x => x.toLowerCase() === ac.toLowerCase())) artistLookupNames.push(ac);
  }

  let mbArtistObj = null;
  if (matchedArtistMbid) {
    mbArtistObj = await fetchJsonWithTimeout(
      `https://musicbrainz.org/ws/2/artist/${encodeURIComponent(matchedArtistMbid)}?inc=aliases+tags&fmt=json`,
      5500
    );
  } else if (artistLookupNames[0]) {
    const aq = `artist:"${artistLookupNames[0].replace(/"/g, "")}"`;
    const aData = await fetchJsonWithTimeout(
      `https://musicbrainz.org/ws/2/artist/?query=${encodeURIComponent(aq)}&limit=5&fmt=json`,
      5500
    );
    if (aData && Array.isArray(aData.artists)) {
      let bestA = null;
      let bestAScore = -1;
      for (const a of aData.artists) {
        let sc = loreSimilarity(artistLookupNames[0], a.name || "");
        if (Array.isArray(a.aliases)) {
          for (const al of a.aliases) sc = Math.max(sc, loreSimilarity(artistLookupNames[0], al.name || ""));
        }
        if (sc >= 75 && sc > bestAScore) {
          bestAScore = sc;
          bestA = a;
        }
      }
      mbArtistObj = bestA;
    }
  }

  const artistWikiNames = [];
  if (mbArtistObj) {
    if (!result.country && mbArtistObj.country) result.country = mbArtistObj.country;
    if (!result.tags.length && Array.isArray(mbArtistObj.tags)) {
      result.tags = mbArtistObj.tags
        .sort((a, b) => (b.count || 0) - (a.count || 0))
        .slice(0, 6)
        .map(t => t.name)
        .filter(Boolean);
    }
    const aliases = Array.isArray(mbArtistObj.aliases) ? mbArtistObj.aliases : [];
    const enAlias =
      aliases.find(a => a.locale === "en" && a.primary && a.name) ||
      aliases.find(a => a.locale === "en" && a.name) ||
      aliases.find(a => /^[A-Za-z0-9\s.'&-]{2,}$/.test(a.name || ""));
    if (enAlias?.name) {
      result.artistEn = enAlias.name;
      artistWikiNames.push(enAlias.name);
    }
    if (mbArtistObj.name && !artistWikiNames.includes(mbArtistObj.name)) {
      artistWikiNames.push(mbArtistObj.name);
    }
  }
  for (const n of artistLookupNames) {
    if (n && !artistWikiNames.includes(n)) artistWikiNames.push(n);
  }

  // 3. Validated Wikipedia REST Summary (Song first -> Artist -> Album, strictly verified as music!)
  const expectedArtistNames = [...artistWikiNames, result.artist, result.artistEn].filter(Boolean);
  let wikiHit = null;
  let scope = null;

  // 3a. Song-specific pages
  const songWikiCandidates = [];
  for (const aName of artistWikiNames.slice(0, 2)) {
    songWikiCandidates.push(`${result.title} (${aName} song)`);
  }
  songWikiCandidates.push(`${result.title} (song)`);
  for (const cand of songWikiCandidates) {
    const hit = await fetchWikiSummary(cand, { mustBeMusic: true, expectedNames: expectedArtistNames });
    if (hit) {
      wikiHit = hit;
      scope = "track";
      break;
    }
  }

  // 3b. Verified Artist pages (prefer English alias e.g. "Yorushika")
  if (!wikiHit) {
    const artistWikiCandidates = [];
    for (const aName of artistWikiNames.slice(0, 2)) {
      artistWikiCandidates.push(`${aName} (band)`);
      artistWikiCandidates.push(`${aName} (musician)`);
      artistWikiCandidates.push(`${aName} (singer)`);
      artistWikiCandidates.push(aName);
    }
    for (const cand of artistWikiCandidates) {
      const hit = await fetchWikiSummary(cand, { mustBeMusic: true, expectedNames: expectedArtistNames });
      if (hit) {
        wikiHit = hit;
        scope = "artist";
        break;
      }
    }
  }

  // 3c. Wikipedia Search API fallback for non-English artists / songs (strictly music-validated)
  if (!wikiHit && artistWikiNames[0]) {
    wikiHit = await searchWikiMusicPage(`"${artistWikiNames[0]}" band OR singer OR musician`, expectedArtistNames);
    if (wikiHit) scope = "artist";
  }

  // 3d. Album fallback
  if (!wikiHit && result.album && result.album !== result.title) {
    const hit = await fetchWikiSummary(`${result.album} (album)`, { mustBeMusic: true, expectedNames: expectedArtistNames });
    if (hit) {
      wikiHit = hit;
      scope = "album";
    }
  }

  if (wikiHit) {
    result.summary = wikiHit.summary;
    result.summaryScope = scope;
    result.wikiUrl = wikiHit.wikiUrl;
    result.thumbnail = wikiHit.thumbnail;
  }

  const hasMeaningfulLore = Boolean(
    result.summary ||
    result.album ||
    result.year ||
    (Array.isArray(result.tags) && result.tags.length > 0)
  );
  if (hasMeaningfulLore && isSafeKey(cacheKey)) {
    loreCacheStore[cacheKey] = result;
    writeJsonAtomic(LORE_CACHE_PATH, loreCacheStore);
  }
  return result;
}

// ── Smart Auto-Mixes & Vault Digger Shuffle ────────────────────────────────

function normArtistKey(uploader) {
  return String(uploader || "")
    .trim()
    .toLowerCase()
    .replace(/\s*-\s*topic$/i, "")
    .replace(/vevo$/i, "")
    .trim() || "__unknown__";
}

function stableThumb(id, fallback) {
  if (id && YT_ID_RE.test(id)) return `https://i.ytimg.com/vi/${id}/mqdefault.jpg`;
  return fallback || null;
}

export function buildSmartMixes(history = [], favorites = [], playlists = []) {
  const now = Date.now();
  const sevenDaysMs = 7 * 86400000;
  const statsById = new Map();

  for (const item of Array.isArray(history) ? history : []) {
    if (!item || !item.title) continue;
    const key = (item.id && String(item.id).trim()) || item.title.trim().toLowerCase();
    const ts = Number(item.ts) || 0;
    const hour = ts > 0 ? new Date(ts).getHours() : -1;
    const isLateNight = hour >= 21 || (hour >= 0 && hour < 4);
    const cur = statsById.get(key);
    if (cur) {
      cur.count++;
      if (isLateNight) cur.lateCount++;
      if (ts > cur.lastPlayed) cur.lastPlayed = ts;
      if (ts > 0 && (cur.firstPlayed === 0 || ts < cur.firstPlayed)) cur.firstPlayed = ts;
      if (!cur.thumbnail && item.thumbnail) cur.thumbnail = stableThumb(item.id, item.thumbnail);
    } else {
      statsById.set(key, {
        id: item.id || "",
        title: item.title,
        uploader: item.uploader || "",
        duration: item.duration || null,
        durationSeconds: item.durationSeconds || null,
        thumbnail: stableThumb(item.id, item.thumbnail),
        count: 1,
        lateCount: isLateNight ? 1 : 0,
        lastPlayed: ts,
        firstPlayed: ts
      });
    }
  }

  // Collect all library tracks (favorites + playlists)
  const libraryMap = new Map();
  const favIds = new Set();
  for (const f of Array.isArray(favorites) ? favorites : []) {
    if (!f?.id) continue;
    favIds.add(f.id);
    if (!libraryMap.has(f.id)) {
      libraryMap.set(f.id, {
        id: f.id,
        title: f.title,
        uploader: f.uploader || "",
        duration: f.duration || null,
        durationSeconds: f.durationSeconds || null,
        thumbnail: stableThumb(f.id, f.thumbnail),
        source: f.source || (f.id.startsWith("local:") ? "local" : "youtube")
      });
    }
  }
  for (const pl of Array.isArray(playlists) ? playlists : []) {
    for (const t of Array.isArray(pl?.tracks) ? pl.tracks : []) {
      if (!t?.id) continue;
      if (!libraryMap.has(t.id)) {
        libraryMap.set(t.id, {
          id: t.id,
          title: t.title,
          uploader: t.uploader || "",
          duration: t.duration || null,
          durationSeconds: t.durationSeconds || null,
          thumbnail: stableThumb(t.id, t.thumbnail),
          source: t.source || (t.id.startsWith("local:") ? "local" : "youtube")
        });
      }
    }
  }

  // 1. Forgotten Gems: favorited or played >= 2x, oldest lastPlayed (prefer >7d ago)
  const forgottenCandidates = [];
  const seenForgotten = new Set();
  for (const [, st] of statsById) {
    if (!st.id) continue;
    if (st.count >= 2 || favIds.has(st.id)) {
      seenForgotten.add(st.id);
      const ageMs = now - (st.lastPlayed || 0);
      forgottenCandidates.push({
        ...st,
        staleBonus: ageMs >= sevenDaysMs ? 1 : 0
      });
    }
  }
  for (const id of favIds) {
    if (!seenForgotten.has(id) && libraryMap.has(id)) {
      const t = libraryMap.get(id);
      forgottenCandidates.push({ ...t, count: 0, lastPlayed: 0, staleBonus: 1 });
    }
  }
  const forgottenGems = forgottenCandidates
    .sort((a, b) => (b.staleBonus - a.staleBonus) || (a.lastPlayed - b.lastPlayed))
    .slice(0, 25);

  // 2. Late-Night Rotation: most played 21:00–04:00
  const lateNight = [...statsById.values()]
    .filter(t => t.id && t.lateCount > 0)
    .sort((a, b) => (b.lateCount - a.lateCount) || (b.lastPlayed - a.lastPlayed))
    .slice(0, 25);

  // 3. Heavy Rotation: top replayed
  const heavyRotation = [...statsById.values()]
    .filter(t => t.id)
    .sort((a, b) => (b.count - a.count) || (b.lastPlayed - a.lastPlayed))
    .slice(0, 25);

  // 4. Fresh Discoveries: in playlists/favorites with 0-1 plays
  const freshDiscoveries = [...libraryMap.values()]
    .filter(t => {
      const st = statsById.get(t.id);
      return !st || st.count <= 1;
    })
    .slice(0, 25);

  return [
    {
      id: "forgotten-gems",
      name: "Forgotten Gems",
      subtitle: "Loved tracks you haven't spun in a while",
      tracks: forgottenGems
    },
    {
      id: "late-night",
      name: "Late-Night Rotation",
      subtitle: "Your 9 PM – 4 AM signature soundtrack",
      tracks: lateNight
    },
    {
      id: "heavy-rotation",
      name: "Heavy Rotation",
      subtitle: "Your most-replayed staples",
      tracks: heavyRotation
    },
    {
      id: "fresh-discoveries",
      name: "Fresh Discoveries",
      subtitle: "Saved in your library with 0–1 plays",
      tracks: freshDiscoveries
    }
  ];
}

export function pickVaultDiggerOrder(tracks = [], history = [], opts = {}) {
  if (!Array.isArray(tracks) || tracks.length <= 1) return [...(tracks || [])];

  const now = Date.now();
  const recentSet = new Set(
    (Array.isArray(opts.recentKeys) ? opts.recentKeys : [])
      .map(k => String(k || "").trim().toLowerCase())
      .filter(Boolean)
  );
  const excludeKey = opts.excludeKey ? String(opts.excludeKey).trim().toLowerCase() : "";

  const playStats = new Map();
  for (const h of Array.isArray(history) ? history : []) {
    if (!h) continue;
    const key = (h.id && String(h.id).trim()) || String(h.title || "").trim().toLowerCase();
    if (!key) continue;
    const ts = Number(h.ts) || 0;
    const cur = playStats.get(key);
    if (cur) {
      cur.count++;
      if (ts > cur.lastPlayed) cur.lastPlayed = ts;
    } else {
      playStats.set(key, { count: 1, lastPlayed: ts });
    }
  }

  // Deduplicate by track ID & cleaned title so the same song cannot play twice in one shuffle pass
  const seenKeys = new Set();
  const deduped = [];
  for (const t of tracks) {
    if (!t) continue;
    const idKey = (t.id && String(t.id).trim().toLowerCase()) || "";
    const titleKey = compactLoreStr(cleanLoreTitle(t.title || ""));
    if (excludeKey && (idKey === excludeKey || titleKey === excludeKey)) continue;
    if ((idKey && seenKeys.has(`id:${idKey}`)) || (titleKey && seenKeys.has(`t:${titleKey}`))) continue;
    if (idKey) seenKeys.add(`id:${idKey}`);
    if (titleKey) seenKeys.add(`t:${titleKey}`);
    deduped.push(t);
  }
  if (deduped.length <= 1) return deduped;

  const pool = deduped.map(t => {
    const key = (t?.id && String(t.id).trim()) || String(t?.title || "").trim().toLowerCase();
    const st = playStats.get(key);
    const count = st ? st.count : 0;
    const hoursAgo = st && st.lastPlayed > 0 ? Math.max(0.05, (now - st.lastPlayed) / 3600000) : 720;
    // Higher weight for less-played & older-played tracks (digs into the vault!)
    const recencyFactor = Math.min(3.8, Math.log2(1 + hoursAgo) / 2.8 + 0.35);
    const freqFactor = 1 / (1 + count * 0.65);
    const normTitle = compactLoreStr(cleanLoreTitle(t?.title || ""));
    const isRecentlyPlayed = recentSet.has(key.toLowerCase()) || (normTitle && recentSet.has(normTitle));
    const recentPenalty = isRecentlyPlayed ? 0.03 : 1.0;
    const weight = Math.max(0.01, recencyFactor * freqFactor * recentPenalty);
    return { track: t, artist: normArtistKey(t?.uploader), weight, isRecentlyPlayed };
  });

  const ordered = [];
  let lastArtist = opts.lastArtist ? normArtistKey(opts.lastArtist) : null;
  const remaining = [...pool];

  while (remaining.length > 0) {
    // Prefer tracks NOT recently played in this session until all fresh tracks are exhausted
    const freshRemaining = remaining.filter(x => !x.isRecentlyPlayed);
    const activePool = freshRemaining.length > 0 ? freshRemaining : remaining;

    // Strictly prefer different artist than previous track whenever possible
    const nonRepeat = lastArtist
      ? activePool.filter(x => x.artist !== lastArtist)
      : activePool;
    let candidates = nonRepeat.length > 0 ? nonRepeat : activePool;

    // Majority lookahead: if any artist (other than lastArtist) holds >50% of activePool,
    // pick from that artist now to guarantee 0% back-to-back collisions whenever mathematically possible.
    if (candidates.length > 1) {
      const counts = new Map();
      let forcedArtist = null;
      for (const item of activePool) {
        const nextCount = (counts.get(item.artist) || 0) + 1;
        counts.set(item.artist, nextCount);
        if (item.artist !== lastArtist && nextCount * 2 > activePool.length) {
          forcedArtist = item.artist;
        }
      }
      if (forcedArtist !== null) {
        const forced = candidates.filter(x => x.artist === forcedArtist);
        if (forced.length > 0) candidates = forced;
      }
    }

    let totalWeight = 0;
    for (const c of candidates) totalWeight += c.weight;
    let r = Math.random() * totalWeight;
    let chosen = candidates[candidates.length - 1];
    for (const c of candidates) {
      r -= c.weight;
      if (r <= 0) {
        chosen = c;
        break;
      }
    }

    ordered.push(chosen.track);
    lastArtist = chosen.artist;
    const remIdx = remaining.indexOf(chosen);
    if (remIdx >= 0) remaining.splice(remIdx, 1);
  }

  return ordered;
}

// ── Local Sonic Analysis Flow Sequencer ────────────────────────────────────

function estimateSonicVector(track) {
  const id = typeof track === "string" ? track : track?.id;
  const stored = id && isSafeKey(id) && Object.hasOwn(trackFeaturesStore, id) ? trackFeaturesStore[id] : null;
  if (stored) {
    return {
      bpm: stored.bpm || 116,
      energy: stored.energy ?? 0.5,
      brightness: stored.brightness ?? 0.5,
      bass: stored.bass ?? 0.5,
      analyzed: true
    };
  }
  // Deterministic heuristic fallback so unanalyzed tracks still sequence gracefully
  const title = String(track?.title || "").toLowerCase();
  let energy = 0.5;
  let bpm = 115;
  let bass = 0.48;
  let brightness = 0.5;
  if (/\b(ambient|sleep|lullaby|piano|acoustic|ballad|slowed|lo-?fi|chill)\b/.test(title)) {
    energy = 0.28; bpm = 84; bass = 0.32; brightness = 0.34;
  } else if (/\b(phonk|dubstep|drum ?&? ?bass|dnb|hardstyle|metal|rock|nightcore|sped up|edm|techno|trap|remix|club)\b/.test(title)) {
    energy = 0.82; bpm = 142; bass = 0.78; brightness = 0.68;
  } else if (/\b(house|dance|disco|funk|pop|synthwave|hip ?hop)\b/.test(title)) {
    energy = 0.65; bpm = 124; bass = 0.62; brightness = 0.58;
  }
  return { bpm, energy, brightness, bass, analyzed: false };
}

function intensityScore(vec) {
  const normBpm = Math.max(0, Math.min(1, (vec.bpm - 65) / 120));
  return vec.energy * 0.52 + normBpm * 0.24 + vec.bass * 0.14 + vec.brightness * 0.10;
}

function sonicDistance(a, b) {
  const dBpm = ((a.bpm - b.bpm) / 120);
  const dE = a.energy - b.energy;
  const dBr = a.brightness - b.brightness;
  const dBa = a.bass - b.bass;
  return Math.sqrt(dBpm * dBpm + dE * dE * 1.4 + dBr * dBr + dBa * dBa);
}

export function sequenceTracksByFlow(tracks = [], mode = "arc", seedTrackId = null) {
  if (!Array.isArray(tracks) || tracks.length <= 1) return [...(tracks || [])];

  const items = tracks.map(t => {
    const vec = estimateSonicVector(t);
    return { track: t, id: typeof t === "string" ? t : t?.id, vec, score: intensityScore(vec) };
  });

  const m = String(mode || "arc").toLowerCase();

  if (m === "warmup") {
    return items.sort((a, b) => a.score - b.score).map(x => x.track);
  }

  if (m === "winddown") {
    return items.sort((a, b) => b.score - a.score).map(x => x.track);
  }

  if (m === "similar") {
    const seedVec = seedTrackId ? estimateSonicVector({ id: seedTrackId }) : items[0].vec;
    const pool = [...items];
    const ordered = [];
    // If seed is inside pool, start with it
    let currentVec = seedVec;
    if (seedTrackId) {
      const idx = pool.findIndex(x => x.id === seedTrackId);
      if (idx >= 0) {
        const [seedItem] = pool.splice(idx, 1);
        ordered.push(seedItem.track);
        currentVec = seedItem.vec;
      }
    }
    while (pool.length > 0) {
      let bestIdx = 0;
      let bestDist = Infinity;
      for (let i = 0; i < pool.length; i++) {
        const d = sonicDistance(currentVec, pool[i].vec);
        if (d < bestDist) {
          bestDist = d;
          bestIdx = i;
        }
      }
      const [picked] = pool.splice(bestIdx, 1);
      ordered.push(picked.track);
      currentVec = picked.vec;
    }
    return ordered;
  }

  // Default: "arc" — Chill -> Peak (around 62% of playlist) -> Cool-down
  const asc = items.sort((a, b) => a.score - b.score);
  const left = [];
  const right = [];
  for (let i = 0; i < asc.length; i++) {
    if (i % 3 === 2) right.unshift(asc[i]);
    else left.push(asc[i]);
  }
  return [...left, ...right].map(x => x.track);
}

// ── Local Audio Library & Offline YouTube Cache ────────────────────────────

function resolveFfprobeBinary() {
  const isWin = process.platform === "win32";
  const exe = isWin ? "ffprobe.exe" : "ffprobe";
  const pathEnv = process.env.PATH || process.env.Path || "";
  for (const dir of pathEnv.split(path.delimiter).map(d => d.trim().replace(/^"|"$/g, "")).filter(Boolean)) {
    const full = path.join(dir, exe);
    if (fs.existsSync(full)) return full;
  }
  if (isWin) {
    const home = os.homedir();
    const localAppData = process.env.LOCALAPPDATA || path.join(home, "AppData", "Local");
    const fallbacks = [
      path.join(process.cwd(), "bin", exe),
      path.join(localAppData, "Resonance", "bin", exe),
      path.join(localAppData, "Microsoft", "WindowsApps", exe),
      path.join(home, "scoop", "shims", exe)
    ];
    for (const c of fallbacks) {
      if (fs.existsSync(c)) return c;
    }
  }
  return null;
}

const FFPROBE_CMD = resolveFfprobeBinary();

function formatSecDuration(sec) {
  if (!Number.isFinite(sec) || sec <= 0) return null;
  const s = Math.round(sec);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = s % 60;
  return h > 0
    ? `${h}:${String(m).padStart(2, "0")}:${String(r).padStart(2, "0")}`
    : `${m}:${String(r).padStart(2, "0")}`;
}

function probeLocalAudioFile(filePath) {
  const baseName = path.basename(filePath, path.extname(filePath));
  let title = baseName;
  let uploader = "Local File";
  let durationSeconds = null;

  const dash = baseName.match(/^(.+?)\s+-\s+(.+)$/);
  if (dash) {
    uploader = dash[1].trim();
    title = dash[2].trim();
  }

  if (FFPROBE_CMD) {
    try {
      const res = spawnSync(
        FFPROBE_CMD,
        ["-v", "quiet", "-print_format", "json", "-show_format", filePath],
        { windowsHide: true, encoding: "utf8", timeout: 4000 }
      );
      if (res.status === 0 && res.stdout) {
        const parsed = JSON.parse(res.stdout);
        const fmt = parsed?.format || {};
        const tags = fmt.tags || {};
        const dur = Number(fmt.duration);
        if (Number.isFinite(dur) && dur > 0) durationSeconds = Math.round(dur);
        const tagTitle = tags.title || tags.TITLE;
        const tagArtist = tags.artist || tags.ARTIST || tags.album_artist || tags.ALBUM_ARTIST;
        if (tagTitle && String(tagTitle).trim()) title = String(tagTitle).trim();
        if (tagArtist && String(tagArtist).trim()) uploader = String(tagArtist).trim();
      }
    } catch {}
  }

  const normalizedPath = path.resolve(filePath);
  const hash = crypto.createHash("sha1").update(normalizedPath.toLowerCase()).digest("hex").slice(0, 12);
  return {
    id: `local:${hash}`,
    path: normalizedPath,
    title,
    uploader,
    duration: formatSecDuration(durationSeconds),
    durationSeconds,
    source: "local",
    addedAt: Date.now()
  };
}

export function listLocalFiles() {
  return localLibraryStore
    .filter(item => item && item.id && item.path && fs.existsSync(item.path))
    .map(item => ({ ...item }));
}

export function getLocalFileMeta(trackId) {
  if (!trackId || typeof trackId !== "string") return null;
  const tid = trackId.trim();
  const hit = localLibraryStore.find(item => item && item.id === tid);
  if (hit && fs.existsSync(hit.path)) return { ...hit };
  if (YT_ID_RE.test(tid) && offlineIndexStore[tid]) {
    const off = offlineIndexStore[tid];
    return {
      id: tid,
      title: off.title || tid,
      uploader: off.uploader || "",
      duration: off.duration || null,
      durationSeconds: off.durationSeconds || null,
      thumbnail: `https://i.ytimg.com/vi/${tid}/hqdefault.jpg`,
      source: "offline"
    };
  }
  return null;
}

function collectAudioFilesInFolder(folderPath, maxFiles = 400) {
  const foundFiles = [];
  const walk = (dir, depth = 0) => {
    if (depth > 6 || foundFiles.length >= maxFiles) return;
    let entries;
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const ent of entries) {
      if (foundFiles.length >= maxFiles) break;
      const full = path.join(dir, ent.name);
      let isDir = ent.isDirectory();
      let isFile = ent.isFile();
      if (ent.isSymbolicLink()) {
        try {
          const st = fs.statSync(full);
          isDir = st.isDirectory();
          isFile = st.isFile();
        } catch { continue; }
      }
      if (isDir) {
        if (!ent.name.startsWith(".")) walk(full, depth + 1);
      } else if (isFile) {
        const ext = path.extname(ent.name).toLowerCase();
        if (LOCAL_AUDIO_EXTS.has(ext)) foundFiles.push(full);
      }
    }
  };
  walk(folderPath, 0);
  return foundFiles;
}

export function addLocalFiles(inputPaths = []) {
  const paths = Array.isArray(inputPaths) ? inputPaths : [inputPaths];
  const byId = new Map(localLibraryStore.map(x => [x.id, x]));
  const added = [];
  const filesToProbe = [];

  for (const raw of paths) {
    if (!raw || typeof raw !== "string") continue;
    const cleaned = raw.trim().replace(/^["']|["']$/g, "");
    if (!cleaned) continue;
    const resolved = path.resolve(cleaned);
    if (!fs.existsSync(resolved)) continue;
    let stat;
    try { stat = fs.statSync(resolved); } catch { continue; }
    if (stat.isDirectory()) {
      filesToProbe.push(...collectAudioFilesInFolder(resolved, 400));
    } else if (stat.isFile()) {
      const ext = path.extname(resolved).toLowerCase();
      if (LOCAL_AUDIO_EXTS.has(ext)) filesToProbe.push(resolved);
    }
  }

  for (const fp of filesToProbe) {
    const meta = probeLocalAudioFile(fp);
    if (!byId.has(meta.id)) {
      byId.set(meta.id, meta);
      added.push(meta);
    }
  }

  if (added.length > 0) {
    localLibraryStore = [...byId.values()];
    writeJsonAtomic(LOCAL_LIBRARY_PATH, localLibraryStore);
  }
  return added;
}

export function scanLocalFolder(folderPath, maxFiles = 400) {
  const cleaned = String(folderPath || "").trim().replace(/^["']|["']$/g, "");
  const root = path.resolve(cleaned);
  if (!fs.existsSync(root)) throw new Error("Folder not found");
  const stat = fs.statSync(root);
  if (!stat.isDirectory()) return addLocalFiles([root]);

  const foundFiles = collectAudioFilesInFolder(root, maxFiles);
  const byId = new Map(localLibraryStore.map(x => [x.id, x]));
  const added = [];
  for (const fp of foundFiles) {
    const meta = probeLocalAudioFile(fp);
    if (!byId.has(meta.id)) {
      byId.set(meta.id, meta);
      added.push(meta);
    }
  }
  if (added.length > 0) {
    localLibraryStore = [...byId.values()];
    writeJsonAtomic(LOCAL_LIBRARY_PATH, localLibraryStore);
  }
  return added;
}

export function removeLocalFile(trackId) {
  const tid = String(trackId || "").trim();
  const before = localLibraryStore.length;
  localLibraryStore = localLibraryStore.filter(item => item.id !== tid);
  if (localLibraryStore.length !== before) {
    writeJsonAtomic(LOCAL_LIBRARY_PATH, localLibraryStore);
    return true;
  }
  return false;
}

function findOfflineCacheFile(videoId) {
  if (!YT_ID_RE.test(videoId) || !fs.existsSync(CACHE_DIR)) return null;
  try {
    const files = fs.readdirSync(CACHE_DIR);
    for (const f of files) {
      if (f.startsWith(`${videoId}.`) && !f.endsWith(".part") && !f.endsWith(".ytdl") && !f.endsWith(".tmp")) {
        const full = path.join(CACHE_DIR, f);
        if (fs.existsSync(full)) return full;
      }
    }
  } catch {}
  return null;
}

export function resolveLocalFilePath(input) {
  if (!input || typeof input !== "string") return null;
  const trimmed = input.trim();

  // Direct local file ID: "local:<sha1_12>"
  if (trimmed.startsWith("local:")) {
    const hit = localLibraryStore.find(x => x.id === trimmed);
    if (hit && hit.path && fs.existsSync(hit.path)) return hit.path;
    return null;
  }

  // Extract 11-char YouTube ID from ID or YouTube URL to check offline cache
  let ytId = null;
  if (YT_ID_RE.test(trimmed)) {
    ytId = trimmed;
  } else {
    const m = trimmed.match(/(?:youtube\.com\/watch\?[^#]*v=|youtu\.be\/)([A-Za-z0-9_-]{11})/);
    if (m) ytId = m[1];
  }
  if (ytId) {
    const cached = findOfflineCacheFile(ytId);
    if (cached) return cached;
  }

  // Direct existing absolute audio file path
  if (path.isAbsolute(trimmed) && fs.existsSync(trimmed)) {
    const ext = path.extname(trimmed).toLowerCase();
    if (LOCAL_AUDIO_EXTS.has(ext)) return trimmed;
  }

  return null;
}

export function listOfflineCachedIds() {
  if (!fs.existsSync(CACHE_DIR)) return [];
  const ids = new Set();
  try {
    for (const f of fs.readdirSync(CACHE_DIR)) {
      if (f === "index.json" || f.endsWith(".part") || f.endsWith(".ytdl") || f.endsWith(".tmp")) continue;
      const dot = f.indexOf(".");
      if (dot === 11) {
        const id = f.slice(0, 11);
        if (YT_ID_RE.test(id)) ids.add(id);
      }
    }
  } catch {}
  return [...ids];
}

export function listOfflineCachedTracks() {
  const ids = listOfflineCachedIds();
  return ids.map(id => {
    const fp = findOfflineCacheFile(id);
    const stat = fp ? (() => { try { return fs.statSync(fp); } catch { return null; } })() : null;
    const meta = offlineIndexStore[id] || {};
    return {
      id,
      title: meta.title || id,
      uploader: meta.uploader || "",
      duration: meta.duration || null,
      durationSeconds: meta.durationSeconds || null,
      thumbnail: `https://i.ytimg.com/vi/${id}/mqdefault.jpg`,
      sizeBytes: stat?.size || 0,
      cachedAt: meta.cachedAt || stat?.mtimeMs || Date.now(),
      offline: true
    };
  });
}

const activeDownloads = new Map();

export function cacheYoutubeTrack(videoId, ytCmd, meta = {}, onProgress = null) {
  const id = String(videoId || "").trim();
  if (!YT_ID_RE.test(id)) return Promise.reject(new Error("Valid 11-character YouTube video ID required"));
  if (!ytCmd) return Promise.reject(new Error("yt-dlp not found"));

  const existing = findOfflineCacheFile(id);
  if (existing) {
    if (meta.title) {
      offlineIndexStore[id] = {
        ...offlineIndexStore[id],
        title: meta.title,
        uploader: meta.uploader || offlineIndexStore[id]?.uploader || "",
        duration: meta.duration || offlineIndexStore[id]?.duration || null,
        durationSeconds: meta.durationSeconds || offlineIndexStore[id]?.durationSeconds || null,
        cachedAt: offlineIndexStore[id]?.cachedAt || Date.now()
      };
      writeJsonAtomic(OFFLINE_INDEX_PATH, offlineIndexStore);
    }
    return Promise.resolve({ id, path: existing, alreadyCached: true });
  }

  if (activeDownloads.has(id)) return activeDownloads.get(id);

  if (!fs.existsSync(CACHE_DIR)) {
    fs.mkdirSync(CACHE_DIR, { recursive: true });
  }

  const outTemplate = path.join(CACHE_DIR, `${id}.%(ext)s`);
  const url = `https://www.youtube.com/watch?v=${id}`;

  const promise = new Promise((resolve, reject) => {
    const errChunks = [];
    const proc = spawn(
      ytCmd,
      ["--ignore-config", "--no-warnings", "--no-playlist", "--newline", "-f", "bestaudio", "-o", outTemplate, url],
      { windowsHide: true, stdio: ["ignore", "pipe", "pipe"] }
    );

    proc.stdout.on("data", (chunk) => {
      if (typeof onProgress === "function") {
        const text = chunk.toString();
        const m = text.match(/(\d+(?:\.\d+)?)%/);
        if (m) onProgress(Math.min(100, Math.round(parseFloat(m[1]))));
      }
    });
    proc.stderr.on("data", d => errChunks.push(d));
    proc.on("error", err => {
      activeDownloads.delete(id);
      reject(err);
    });
    proc.on("close", code => {
      activeDownloads.delete(id);
      if (code !== 0) {
        return reject(new Error(Buffer.concat(errChunks).toString().trim() || "yt-dlp offline cache failed"));
      }
      const fp = findOfflineCacheFile(id);
      if (!fp) return reject(new Error("Cached file not found after download"));
      offlineIndexStore[id] = {
        title: meta.title || id,
        uploader: meta.uploader || "",
        duration: meta.duration || null,
        durationSeconds: meta.durationSeconds || null,
        cachedAt: Date.now()
      };
      writeJsonAtomic(OFFLINE_INDEX_PATH, offlineIndexStore);
      if (typeof onProgress === "function") onProgress(100);
      resolve({ id, path: fp, alreadyCached: false });
    });
  });

  activeDownloads.set(id, promise);
  return promise;
}

export function deleteOfflineCache(videoId) {
  const id = String(videoId || "").trim();
  if (!YT_ID_RE.test(id)) return false;
  let removed = false;
  if (fs.existsSync(CACHE_DIR)) {
    for (const f of fs.readdirSync(CACHE_DIR)) {
      if (f.startsWith(`${id}.`)) {
        try { fs.unlinkSync(path.join(CACHE_DIR, f)); removed = true; } catch {}
      }
    }
  }
  if (offlineIndexStore[id]) {
    delete offlineIndexStore[id];
    writeJsonAtomic(OFFLINE_INDEX_PATH, offlineIndexStore);
    removed = true;
  }
  return removed;
}

// ── LAN IPv4 Discovery (for Resonance Link) ────────────────────────────────

export function getLanUrls(port = 3000) {
  const ifaces = os.networkInterfaces();
  const ips = [];
  for (const [name, list] of Object.entries(ifaces)) {
    if (!Array.isArray(list)) continue;
    for (const info of list) {
      if (info.family !== "IPv4" || info.internal) continue;
      // Deprioritize virtual adapters (vEthernet, WSL, VirtualBox, Docker)
      const isVirtual = /vethernet|wsl|docker|virtualbox|vmware|hyper-v|loopback|tailscale/i.test(name);
      ips.push({
        name,
        address: info.address,
        url: `http://${info.address}:${port}`,
        priority: isVirtual ? 2 : (info.address.startsWith("192.168.") ? 0 : 1)
      });
    }
  }
  ips.sort((a, b) => a.priority - b.priority);
  return ips;
}

// ── Pure-JS ISO/IEC 18004 QR Code SVG Generator (Versions 1..6, EC Level L) ─

const QR_VERSIONS = [
  null,
  { size: 21, total: 26, data: 19, ecPerBlock: 7, blocks: 1, align: [] },
  { size: 25, total: 44, data: 34, ecPerBlock: 10, blocks: 1, align: [6, 18] },
  { size: 29, total: 70, data: 55, ecPerBlock: 15, blocks: 1, align: [6, 22] },
  { size: 33, total: 100, data: 80, ecPerBlock: 20, blocks: 1, align: [6, 26] },
  { size: 37, total: 134, data: 108, ecPerBlock: 26, blocks: 1, align: [6, 30] },
  { size: 41, total: 172, data: 136, ecPerBlock: 18, blocks: 2, align: [6, 34] }
];

// GF(256) log/antilog tables with primitive polynomial 0x11d
const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
}

function gfMul(a, b) {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function rsGeneratorPoly(degree) {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = new Array(poly.length + 1).fill(0);
    const factor = GF_EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}

function rsRemainder(dataBytes, ecLen) {
  const gen = rsGeneratorPoly(ecLen);
  const rem = new Uint8Array(ecLen);
  for (let i = 0; i < dataBytes.length; i++) {
    const factor = dataBytes[i] ^ rem[0];
    for (let j = 0; j < ecLen - 1; j++) rem[j] = rem[j + 1];
    rem[ecLen - 1] = 0;
    if (factor !== 0) {
      for (let j = 0; j < ecLen; j++) {
        rem[j] ^= gfMul(gen[j + 1], factor);
      }
    }
  }
  return rem;
}

function qrFormatBits(mask) {
  // EC Level L = 01 (binary)
  const data = (0b01 << 3) | (mask & 7);
  let rem = data << 10;
  for (let bit = 14; bit >= 10; bit--) {
    if (rem & (1 << bit)) rem ^= 0x537 << (bit - 10);
  }
  return ((data << 10) | rem) ^ 0x5412;
}

function encodeQrMatrix(text) {
  const bytes = Buffer.from(String(text || ""), "utf8");
  let ver = 0;
  for (let v = 1; v < QR_VERSIONS.length; v++) {
    if (bytes.length <= QR_VERSIONS[v].data - 2) {
      ver = v;
      break;
    }
  }
  if (!ver) ver = QR_VERSIONS.length - 1;
  const spec = QR_VERSIONS[ver];
  const payloadBytes = bytes.subarray(0, spec.data - 2);

  // Build bit stream: Mode 0100 (4b) + Length (8b) + Bytes + Terminator (<=4b) + Pad
  const bits = [];
  const pushBits = (val, len) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >> i) & 1);
  };
  pushBits(0b0100, 4);
  pushBits(payloadBytes.length, 8);
  for (const b of payloadBytes) pushBits(b, 8);
  const totalDataBits = spec.data * 8;
  for (let i = 0; i < 4 && bits.length < totalDataBits; i++) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);

  const dataCw = [];
  for (let i = 0; i < bits.length; i += 8) {
    let val = 0;
    for (let j = 0; j < 8; j++) val = (val << 1) | bits[i + j];
    dataCw.push(val);
  }
  const padBytes = [0xec, 0x11];
  let padIdx = 0;
  while (dataCw.length < spec.data) {
    dataCw.push(padBytes[padIdx % 2]);
    padIdx++;
  }

  // Split into RS blocks & interleave
  const blockDataLen = Math.floor(spec.data / spec.blocks);
  const dataBlocks = [];
  const ecBlocks = [];
  for (let b = 0; b < spec.blocks; b++) {
    const slice = dataCw.slice(b * blockDataLen, (b + 1) * blockDataLen);
    dataBlocks.push(slice);
    ecBlocks.push(rsRemainder(slice, spec.ecPerBlock));
  }

  const finalBits = [];
  for (let i = 0; i < blockDataLen; i++) {
    for (let b = 0; b < spec.blocks; b++) {
      const cw = dataBlocks[b][i];
      for (let k = 7; k >= 0; k--) finalBits.push((cw >> k) & 1);
    }
  }
  for (let i = 0; i < spec.ecPerBlock; i++) {
    for (let b = 0; b < spec.blocks; b++) {
      const cw = ecBlocks[b][i];
      for (let k = 7; k >= 0; k--) finalBits.push((cw >> k) & 1);
    }
  }

  const N = spec.size;
  const grid = Array.from({ length: N }, () => new Uint8Array(N));
  const isFunc = Array.from({ length: N }, () => new Uint8Array(N));

  const setFunc = (r, c, v) => {
    if (r >= 0 && r < N && c >= 0 && c < N) {
      grid[r][c] = v ? 1 : 0;
      isFunc[r][c] = 1;
    }
  };

  // Finder patterns + separators
  const drawFinder = (r0, c0) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const r = r0 + dr;
        const c = c0 + dc;
        if (r < 0 || r >= N || c < 0 || c >= N) continue;
        const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const dark = inOuter && (
          dr === 0 || dr === 6 || dc === 0 || dc === 6 ||
          (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4)
        );
        setFunc(r, c, dark ? 1 : 0);
      }
    }
  };
  drawFinder(0, 0);
  drawFinder(0, N - 7);
  drawFinder(N - 7, 0);

  // Timing patterns
  for (let i = 8; i < N - 8; i++) {
    setFunc(6, i, i % 2 === 0 ? 1 : 0);
    setFunc(i, 6, i % 2 === 0 ? 1 : 0);
  }

  // Alignment pattern (for versions 2..6, center is [align[1], align[1]])
  if (spec.align.length === 2) {
    const ar = spec.align[1];
    const ac = spec.align[1];
    for (let dr = -2; dr <= 2; dr++) {
      for (let dc = -2; dc <= 2; dc++) {
        const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1;
        setFunc(ar + dr, ac + dc, dark ? 1 : 0);
      }
    }
  }

  // Dark module & reserve format info strips
  setFunc(N - 8, 8, 1);
  for (let i = 0; i <= 8; i++) {
    if (!isFunc[8][i]) setFunc(8, i, 0);
    if (!isFunc[i][8]) setFunc(i, 8, 0);
  }
  for (let i = N - 8; i < N; i++) {
    if (!isFunc[8][i]) setFunc(8, i, 0);
    if (!isFunc[i][8]) setFunc(i, 8, 0);
  }

  // Place data bits in zigzag column pairs
  let bitIdx = 0;
  let upward = true;
  for (let right = N - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < N; step++) {
      const r = upward ? (N - 1 - step) : step;
      for (let dx = 0; dx < 2; dx++) {
        const c = right - dx;
        if (!isFunc[r][c]) {
          grid[r][c] = bitIdx < finalBits.length ? finalBits[bitIdx++] : 0;
        }
      }
    }
    upward = !upward;
  }

  // Evaluate masks 0..7 and pick lowest penalty
  const maskFn = [
    (r, c) => (r + c) % 2 === 0,
    (r) => r % 2 === 0,
    (_r, c) => c % 3 === 0,
    (r, c) => (r + c) % 3 === 0,
    (r, c) => (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0,
    (r, c) => ((r * c) % 2 + (r * c) % 3) === 0,
    (r, c) => (((r * c) % 2 + (r * c) % 3) % 2) === 0,
    (r, c) => (((r + c) % 2 + (r * c) % 3) % 2) === 0
  ];

  const applyFormat = (mat, mask) => {
    const fmt = qrFormatBits(mask);
    // Bits 14..0 placed per ISO/IEC 18004
    const bit = (i) => (fmt >> i) & 1;
    // Around top-left
    const tlCoords = [
      [8, 0], [8, 1], [8, 2], [8, 3], [8, 4], [8, 5], [8, 7], [8, 8],
      [7, 8], [5, 8], [4, 8], [3, 8], [2, 8], [1, 8], [0, 8]
    ];
    for (let i = 0; i < 15; i++) {
      const [r, c] = tlCoords[i];
      mat[r][c] = bit(14 - i);
    }
    // Bottom-left (bits 14..8) & top-right (bits 7..0)
    for (let i = 0; i < 7; i++) {
      mat[N - 1 - i][8] = bit(14 - i);
    }
    for (let i = 0; i < 8; i++) {
      mat[8][N - 8 + i] = bit(7 - i);
    }
  };

  let bestMat = null;
  let bestPenalty = Infinity;
  for (let m = 0; m < 8; m++) {
    const mat = grid.map((row, r) => {
      const out = new Uint8Array(N);
      for (let c = 0; c < N; c++) {
        out[c] = isFunc[r][c] ? row[c] : (row[c] ^ (maskFn[m](r, c) ? 1 : 0));
      }
      return out;
    });
    applyFormat(mat, m);

    // Penalty calculation (run-length + 2x2 blocks + balance)
    let pen = 0;
    let darkCount = 0;
    for (let r = 0; r < N; r++) {
      let runLen = 1;
      for (let c = 0; c < N; c++) {
        darkCount += mat[r][c];
        if (c > 0 && mat[r][c] === mat[r][c - 1]) {
          runLen++;
          if (runLen === 5) pen += 3;
          else if (runLen > 5) pen += 1;
        } else {
          runLen = 1;
        }
        if (r > 0 && c > 0) {
          const v = mat[r][c];
          if (v === mat[r - 1][c] && v === mat[r][c - 1] && v === mat[r - 1][c - 1]) pen += 3;
        }
      }
    }
    for (let c = 0; c < N; c++) {
      let runLen = 1;
      for (let r = 1; r < N; r++) {
        if (mat[r][c] === mat[r - 1][c]) {
          runLen++;
          if (runLen === 5) pen += 3;
          else if (runLen > 5) pen += 1;
        } else {
          runLen = 1;
        }
      }
    }
    const pct = Math.abs((darkCount * 100) / (N * N) - 50);
    pen += Math.floor(pct / 5) * 10;

    if (pen < bestPenalty) {
      bestPenalty = pen;
      bestMat = mat;
    }
  }

  return bestMat;
}

export function generateQrSvg(text, sizePx = 220) {
  const mat = encodeQrMatrix(text);
  const N = mat.length;
  const quiet = 4;
  const total = N + quiet * 2;
  let pathData = "";
  for (let r = 0; r < N; r++) {
    for (let c = 0; c < N; c++) {
      if (mat[r][c]) {
        pathData += `M${c + quiet},${r + quiet}h1v1h-1z`;
      }
    }
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${total}" width="${sizePx}" height="${sizePx}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#ffffff"/><path d="${pathData}" fill="#0f0f12"/></svg>`;
}
