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
const OFFLINE_INDEX_PATH = path.join(CACHE_DIR, "index.json");

const YT_ID_RE = /^[A-Za-z0-9_-]{11}$/;
const LOCAL_AUDIO_EXTS = new Set([".mp3", ".flac", ".wav", ".m4a", ".ogg", ".opus", ".aac"]);
const USER_AGENT = "Resonance/1.1.0 (https://github.com/Yazechi/Resonance-MusicPlayer)";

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

const DEFAULT_FEATURE_SETTINGS = {
  sponsorBlockEnabled: true,
  crossfadeSec: 0,
  vaultDiggerShuffle: true,
  perTrackAudioMemory: true,
  listenBrainzToken: "",
  discordRpcEnabled: true,
  discordClientId: "1300000000000000000"
};

let featureSettings = {
  ...DEFAULT_FEATURE_SETTINGS,
  ...readJsonSafe(FEATURE_SETTINGS_PATH, {})
};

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
  if (typeof partial.discordClientId === "string" && /^\d{17,20}$/.test(partial.discordClientId.trim())) {
    next.discordClientId = partial.discordClientId.trim();
  }
  featureSettings = next;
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

// ── Per-Track Audio Memory ─────────────────────────────────────────────────

export function getTrackAudioMemory(trackId) {
  if (!trackId || typeof trackId !== "string") return null;
  const tid = trackId.trim();
  if (!isSafeKey(tid) || !Object.hasOwn(audioMemoryStore, tid)) return null;
  return audioMemoryStore[tid] || null;
}

export function setTrackAudioMemory(trackId, settings) {
  const tid = String(trackId || "").trim();
  if (!isSafeKey(tid)) throw new Error("Invalid trackId");
  if (!settings || typeof settings !== "object") throw new Error("settings object required");
  const entry = {
    speed: Number.isFinite(Number(settings.speed)) ? Number(settings.speed) : 1.0,
    pitchSemitones: Number.isFinite(Number(settings.pitchSemitones)) ? Number(settings.pitchSemitones) : 0,
    pitchCorrection: typeof settings.pitchCorrection === "boolean" ? settings.pitchCorrection : true,
    reverbMix: Number.isFinite(Number(settings.reverbMix)) ? Number(settings.reverbMix) : 0,
    reverbDelay: Number.isFinite(Number(settings.reverbDelay)) ? Number(settings.reverbDelay) : 65,
    reverbDecay: Number.isFinite(Number(settings.reverbDecay)) ? Number(settings.reverbDecay) : 0.55,
    eqPreset: typeof settings.eqPreset === "string" ? settings.eqPreset : "flat",
    eqBands: Array.isArray(settings.eqBands) && settings.eqBands.length === 5
      ? settings.eqBands.map(v => Number(v) || 0)
      : [0, 0, 0, 0, 0],
    autoEqProfile: typeof settings.autoEqProfile === "string" ? settings.autoEqProfile : "off",
    crossfeed: Boolean(settings.crossfeed),
    vocalReduction: Boolean(settings.vocalReduction),
    lofiCassette: Boolean(settings.lofiCassette),
    orbit8d: Boolean(settings.orbit8d),
    vibe: typeof settings.vibe === "string" ? settings.vibe : "custom",
    loudnorm: Boolean(settings.loudnorm),
    updatedAt: Date.now()
  };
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

// ── Liner Notes & Song Lore (MusicBrainz WS/2 + Wikipedia REST) ────────────

function cleanLoreTitle(raw) {
  let s = String(raw || "").trim();
  s = s.replace(/\s*\|.*$/, "");
  s = s.replace(/【[^】]*】/g, " ").replace(/『[^』]*』/g, " ").replace(/「([^」]*)」/g, " $1 ");
  s = s.replace(/[\(\[](?:[^)\]]*?\b(?:official|video|music video|mv|m\/v|audio|lyric(?:s)?|visualizer|hd|4k|hq|live|remaster(?:ed)?|explicit|clean|prod\.?\s*by|sub(?:bed)?|ost|full|ver\.?|version|sped up|slowed|reverb|nightcore)\b[^)\]]*)[\)\]]/gi, " ");
  s = s.replace(/\s*[\(\[]?\b(?:ft\.?|feat\.?|featuring)\b[^)\]]*[\)\]]?/gi, " ");
  s = s.replace(/[\(\[\{]\s*[\)\]\}]/g, " ");
  s = s.replace(/["""'']/g, "");
  return s.replace(/\s{2,}/g, " ").trim();
}

function cleanLoreArtist(raw) {
  let s = String(raw || "").trim();
  s = s.replace(/\s*-\s*Topic$/i, "").replace(/VEVO$/i, "");
  s = s.replace(/\b(Official|Music|Channel|Records|Recordings|TV|Lyrics)\b/gi, "");
  s = s.replace(/\s{2,}/g, " ").trim();
  if (/^(7clouds|nocopyrightsounds|ncs|trap nation|proximity|mrsuicidesheep|nightcore|chill nation|unique vibes)$/i.test(s)) {
    return "";
  }
  return s;
}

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

async function fetchWikiSummary(queryTitle) {
  if (!queryTitle || queryTitle.length < 2) return null;
  const slug = encodeURIComponent(queryTitle.trim().replace(/\s+/g, "_"));
  const data = await fetchJsonWithTimeout(`https://en.wikipedia.org/api/rest_v1/page/summary/${slug}`, 5000);
  if (!data || data.type === "disambiguation" || !data.extract || data.extract.length < 40) return null;
  return {
    summary: data.extract,
    wikiUrl: data.content_urls?.desktop?.page || `https://en.wikipedia.org/wiki/${slug}`,
    thumbnail: data.thumbnail?.source || null
  };
}

export async function getSongLore({ id = "", title = "", artist = "", force = false } = {}) {
  const rawTitle = String(title || "").trim();
  const rawArtist = String(artist || "").trim();
  if (!rawTitle && !rawArtist) throw new Error("title or artist is required");

  let parsedArtist = cleanLoreArtist(rawArtist);
  let parsedTitle = cleanLoreTitle(rawTitle);

  const dashMatch = parsedTitle.match(/^(.+?)\s+[-–—]\s+(.+)$/);
  if (dashMatch) {
    if (!parsedArtist) parsedArtist = cleanLoreArtist(dashMatch[1]);
    parsedTitle = dashMatch[2].trim();
  }

  const cacheKey = id
    ? `id:${String(id).trim()}`
    : `ta:${parsedArtist.toLowerCase()}::${parsedTitle.toLowerCase()}`;

  if (!force && isSafeKey(cacheKey) && Object.hasOwn(loreCacheStore, cacheKey)) {
    return loreCacheStore[cacheKey];
  }

  const result = {
    title: parsedTitle || rawTitle,
    artist: parsedArtist || rawArtist,
    album: null,
    year: null,
    label: null,
    country: null,
    tags: [],
    summary: null,
    wikiUrl: null,
    thumbnail: null,
    cachedAt: Date.now()
  };

  // 1. MusicBrainz WS/2 Recording Lookup
  const mbQueries = [];
  if (parsedArtist && parsedTitle) {
    mbQueries.push(`recording:"${parsedTitle.replace(/"/g, "")}" AND artist:"${parsedArtist.replace(/"/g, "")}"`);
    mbQueries.push(`${parsedTitle} ${parsedArtist}`);
  } else if (parsedTitle) {
    mbQueries.push(`recording:"${parsedTitle.replace(/"/g, "")}"`);
    mbQueries.push(parsedTitle);
  }

  let recording = null;
  for (const q of mbQueries) {
    const mbUrl = `https://musicbrainz.org/ws/2/recording/?query=${encodeURIComponent(q)}&limit=3&fmt=json`;
    const data = await fetchJsonWithTimeout(mbUrl, 6000);
    if (data && Array.isArray(data.recordings) && data.recordings.length > 0) {
      recording = data.recordings[0];
      break;
    }
  }

  if (recording) {
    if (recording.title) result.title = recording.title;
    const credit = Array.isArray(recording["artist-credit"]) && recording["artist-credit"][0];
    if (credit?.name) result.artist = credit.name;
    const releases = Array.isArray(recording.releases) ? recording.releases : [];
    const primaryRel = releases.find(r => r.date && r.title) || releases[0];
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
    if (!result.year && recording["first-release-date"]) {
      const ym = String(recording["first-release-date"]).match(/^(\d{4})/);
      if (ym) result.year = ym[1];
    }
    if (Array.isArray(recording.tags)) {
      result.tags = recording.tags
        .sort((a, b) => (b.count || 0) - (a.count || 0))
        .slice(0, 6)
        .map(t => t.name)
        .filter(Boolean);
    }
  }

  // 2. Wikipedia REST Summary (try song first, then artist)
  const wikiCandidates = [];
  if (result.title && result.artist) {
    wikiCandidates.push(`${result.title} (song)`);
    wikiCandidates.push(`${result.title} (${result.artist} song)`);
  }
  if (result.artist) {
    wikiCandidates.push(result.artist);
    wikiCandidates.push(`${result.artist} (musician)`);
    wikiCandidates.push(`${result.artist} (band)`);
  }
  if (result.album && result.album !== result.title) {
    wikiCandidates.push(`${result.album} (album)`);
  }

  for (const cand of wikiCandidates.slice(0, 4)) {
    const wiki = await fetchWikiSummary(cand);
    if (wiki) {
      result.summary = wiki.summary;
      result.wikiUrl = wiki.wikiUrl;
      result.thumbnail = wiki.thumbnail;
      break;
    }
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

export function pickVaultDiggerOrder(tracks = [], history = []) {
  if (!Array.isArray(tracks) || tracks.length <= 1) return [...(tracks || [])];

  const now = Date.now();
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

  const pool = tracks.map(t => {
    const key = (t?.id && String(t.id).trim()) || String(t?.title || "").trim().toLowerCase();
    const st = playStats.get(key);
    const count = st ? st.count : 0;
    const hoursAgo = st && st.lastPlayed > 0 ? Math.max(0.1, (now - st.lastPlayed) / 3600000) : 720;
    // Higher weight for less-played & older-played tracks (digs into the vault!)
    const recencyFactor = Math.min(3.5, Math.log2(1 + hoursAgo) / 3 + 0.4);
    const freqFactor = 1 / (1 + count * 0.55);
    const weight = Math.max(0.05, recencyFactor * freqFactor);
    return { track: t, artist: normArtistKey(t?.uploader), weight };
  });

  const ordered = [];
  let lastArtist = null;
  const remaining = [...pool];

  while (remaining.length > 0) {
    // Strictly prefer different artist than previous track whenever possible
    const nonRepeat = lastArtist
      ? remaining.filter(x => x.artist !== lastArtist)
      : remaining;
    let candidates = nonRepeat.length > 0 ? nonRepeat : remaining;

    // Majority lookahead: if any artist (other than lastArtist) holds >50% of remaining tracks,
    // pick from that artist now to guarantee 0% back-to-back collisions whenever mathematically possible.
    if (candidates.length > 1) {
      const counts = new Map();
      let forcedArtist = null;
      for (const item of remaining) {
        const nextCount = (counts.get(item.artist) || 0) + 1;
        counts.set(item.artist, nextCount);
        if (item.artist !== lastArtist && nextCount * 2 > remaining.length) {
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

export function addLocalFiles(inputPaths = []) {
  const paths = Array.isArray(inputPaths) ? inputPaths : [inputPaths];
  const byId = new Map(localLibraryStore.map(x => [x.id, x]));
  const added = [];

  for (const raw of paths) {
    if (!raw || typeof raw !== "string") continue;
    const resolved = path.resolve(raw.trim().replace(/^["']|["']$/g, ""));
    if (!fs.existsSync(resolved)) continue;
    let stat;
    try { stat = fs.statSync(resolved); } catch { continue; }
    if (stat.isDirectory()) {
      const scanned = scanLocalFolder(resolved);
      added.push(...scanned);
      continue;
    }
    if (!stat.isFile()) continue;
    const ext = path.extname(resolved).toLowerCase();
    if (!LOCAL_AUDIO_EXTS.has(ext)) continue;
    const meta = probeLocalAudioFile(resolved);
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
  const root = path.resolve(String(folderPath || "").trim().replace(/^["']|["']$/g, ""));
  if (!fs.existsSync(root)) throw new Error("Folder not found");
  const stat = fs.statSync(root);
  if (!stat.isDirectory()) return addLocalFiles([root]);

  const foundFiles = [];
  const walk = (dir, depth = 0) => {
    if (depth > 5 || foundFiles.length >= maxFiles) return;
    let entries;
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const ent of entries) {
      if (foundFiles.length >= maxFiles) break;
      const full = path.join(dir, ent.name);
      if (ent.isDirectory()) {
        if (!ent.name.startsWith(".")) walk(full, depth + 1);
      } else if (ent.isFile()) {
        const ext = path.extname(ent.name).toLowerCase();
        if (LOCAL_AUDIO_EXTS.has(ext)) foundFiles.push(full);
      }
    }
  };
  walk(root, 0);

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
