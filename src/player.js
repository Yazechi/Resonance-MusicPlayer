import { spawn, spawnSync } from "child_process";
import { createConnection } from "net";
import { setTimeout as delay } from "timers/promises";
import { EventEmitter } from "events";
import fs from "fs";
import os from "os";
import path from "path";
import { RealFftAnalyzer } from "./fft.js";
import { getAutoEqProfile, resolveLocalFilePath, getLocalFileMeta, normalizeEq10Bands } from "./features.js";

// ── Player event emitter — server.js subscribes for SSE push ──────────────
export const playerEvents = new EventEmitter();
playerEvents.setMaxListeners(50);

const IPC_PIPE = process.platform === "win32" ? "\\\\.\\pipe\\copilot-music" : "/tmp/copilot-music.sock";

function buildCandidates(binName) {
  const isWin = process.platform === "win32";
  const exe = isWin ? `${binName}.exe` : binName;
  const candidates = isWin ? [binName, exe] : [binName];
  const home = os.homedir();

  if (isWin) {
    const localAppData = process.env.LOCALAPPDATA || path.join(home, "AppData", "Local");
    const appData = process.env.APPDATA || path.join(home, "AppData", "Roaming");

    // WindowsApps & Scoop shims
    candidates.push(path.join(localAppData, "Microsoft", "WindowsApps", exe));
    candidates.push(path.join(home, "scoop", "shims", exe));

    if (binName === "yt-dlp") {
      // Dynamic Python user Scripts directories
      const pyBase = path.join(appData, "Python");
      try {
        if (fs.existsSync(pyBase)) {
          for (const dir of fs.readdirSync(pyBase)) {
            if (/^Python\d+$/i.test(dir)) {
              candidates.push(path.join(pyBase, dir, "Scripts", exe));
            }
          }
        }
      } catch {}

      // WinGet packages
      const wingetDir = path.join(localAppData, "Microsoft", "WinGet", "Packages");
      candidates.push(path.join(wingetDir, "yt-dlp.yt-dlp_Microsoft.Winget.Source_8wekyb3d8bbwe", exe));
      try {
        if (fs.existsSync(wingetDir)) {
          for (const dir of fs.readdirSync(wingetDir)) {
            if (dir.toLowerCase().startsWith("yt-dlp")) {
              candidates.push(path.join(wingetDir, dir, exe));
            }
          }
        }
      } catch {}
    } else if (binName === "mpv") {
      const wingetDir = path.join(localAppData, "Microsoft", "WinGet", "Packages");
      try {
        if (fs.existsSync(wingetDir)) {
          for (const dir of fs.readdirSync(wingetDir)) {
            if (dir.toLowerCase().includes("mpv")) {
              candidates.push(path.join(wingetDir, dir, exe));
            }
          }
        }
      } catch {}
    }

    // Resonance first-run local bin fallback (checked after system PATH & standard installs)
    candidates.push(path.join(process.cwd(), "bin", exe));
    candidates.push(path.join(localAppData, "Resonance", "bin", exe));
  } else {
    candidates.push(
      path.join("/usr/local/bin", binName),
      path.join("/opt/homebrew/bin", binName),
      path.join("/usr/bin", binName),
      path.join(home, ".local", "bin", binName)
    );
  }

  return [...new Set(candidates)];
}

const YT_CANDIDATES = buildCandidates("yt-dlp");
const MPV_CANDIDATES = buildCandidates("mpv");

function pathExists(filePath) {
  if (fs.existsSync(filePath)) return true;
  try {
    fs.lstatSync(filePath);
    return true;
  } catch {
    return false;
  }
}

function findInPathEnv(binName) {
  const pathEnv = process.env.PATH || process.env.Path || "";
  const dirs = pathEnv.split(path.delimiter).map(d => d.trim().replace(/^"|"$/g, "")).filter(Boolean);
  for (const dir of dirs) {
    const full = path.join(dir, binName);
    if (pathExists(full)) return full;
  }
  return null;
}

function resolveBinary(candidates) {
  // 1. Instant PATH scan first (avoids slow PyInstaller --version cold-start overhead)
  for (const candidate of candidates) {
    if (!path.isAbsolute(candidate)) {
      const found = findInPathEnv(candidate);
      if (found) return found;
    }
  }
  // 2. Fallback to discovered absolute install paths (lstatSync handles WindowsApps aliases)
  for (const candidate of candidates) {
    if (path.isAbsolute(candidate) && pathExists(candidate)) {
      return candidate;
    }
  }
  // 3. Final PATH lookup fallback via where/which
  const lookupCmd = process.platform === "win32" ? "where" : "which";
  for (const candidate of candidates) {
    if (!path.isAbsolute(candidate)) {
      const res = spawnSync(lookupCmd, [candidate], { windowsHide: true, encoding: "utf8" });
      const firstLine = (res.stdout || "").split(/\r?\n/).map(s => s.trim()).find(Boolean);
      if (res.status === 0 && firstLine) return firstLine;
    }
  }
  return null;
}

export const YT_CMD = resolveBinary(YT_CANDIDATES);
const MPV_CMD = resolveBinary(MPV_CANDIDATES);
console.log(`[startup] yt-dlp: ${YT_CMD}`);
console.log(`[startup] mpv: ${MPV_CMD}`);

const YTSEARCH_MAX = 30;
const YT_ID_RE = /^[A-Za-z0-9_-]{11}$/;
const EQ_FREQS = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
const ALLOWED_YT_HOSTS = new Set([
  "youtube.com",
  "www.youtube.com",
  "m.youtube.com",
  "music.youtube.com",
  "youtu.be"
]);

let playerProcess = null;
let mpvStartingPromise = null;
let ipcClient = null;
let ipcBuffer = "";
const pendingIpcRequests = new Map();

let state = "idle";
let lastUrl = null;
let lastMeta = null;
let cachedTelemetry = null;

// Audio Studio persistent state
let currentVolume = 70;
let currentFadeGain = 1.0; // internal crossfade multiplier (0..1), never mutates currentVolume
let currentMuted = false;
let currentSpeed = 1.0;
let currentPitchCorrection = true;
let currentPitchSemitones = 0; // -12..+12 semitones
let currentReverbMix = 0;      // 0..100 %
let currentReverbDecay = 0.55; // 0.10..0.90
let currentReverbDelay = 65;   // 20..120 ms
let currentVibe = "normal";
let currentLoopOne = false;
let currentLoudnorm = false;
let currentEq = "";
let currentEqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
let currentEqPreset = "flat";
let currentAutoEqProfile = "off";
let currentPreampDb = 0;         // -12..+12 dB
let currentStereoBalance = 0;    // -1.0 (L) .. +1.0 (R)
let currentMonoDownmix = false;
let currentStereoWidth = 100;    // 0..200 %
let currentHaasWidener = false;
let currentSubBassBoost = 0;     // 0..100 %
let currentVocalPresence = 0;    // 0..100 %
let currentTubeWarmth = 0;       // 0..100 %
let currentCompressorPunch = 0;  // 0..100 %
let currentCrossfeed = false;
let currentCrossfeedStrength = 55; // 10..100 %
let currentVocalReduction = false;
let currentVocalCutStrength = 85;  // 20..100 %
let currentLofiCassette = false;
let currentLofiGrit = 55;          // 10..100 %
let currentOrbit8d = false;
let currentOrbitSpeed = 0.22;      // 0.05..0.60 Hz
let abLoop = { a: null, b: null };

// Guards against stale plays, silent failures, and non-EOF end-file events
let playRequestId = 0;
let pendingPlayRequest = null;
let manualStopGuard = false;
let switchingTrackGuard = false;
let mpvFileLoaded = false;
let currentFallbackUrl = null;
let usedFallback = false;
let lastPlayRequest = { target: null, time: 0 };

// Caches
const urlCache = new Map();
const metaCache = new Map();
const searchCache = new Map();
const captionsCache = new Map(); // videoId -> [{ lang, ext, url, auto }]
const CACHE_MS = 5 * 60 * 1000;

let requestId = 0;
const VIZ_AF =
  "@viz:lavfi=[aformat=channel_layouts=stereo,astats=metadata=1:reset=1:length=0.03:measure_perchannel=RMS_level+Peak_level:measure_overall=RMS_level+Peak_level,aspectralstats=win_size=1024:measure=centroid+spread+flux+rolloff+flatness+slope]";

function getEffectiveVolume() {
  return Math.max(0, Math.min(100, Math.round(currentVolume * currentFadeGain)));
}

function buildAfArg(includeViz = true, safeFallback = false) {
  const filters = [];
  let needsLimiter = false;

  // 1. Dynamic loudness normalization
  if (currentLoudnorm) {
    filters.push("lavfi=[dynaudnorm=f=150:g=15:p=0.9]");
  }

  // 2. Master Preamp Gain (-12..+12 dB)
  if (Math.abs(currentPreampDb) >= 0.1) {
    filters.push(`lavfi=[volume=${currentPreampDb.toFixed(1)}dB]`);
    if (currentPreampDb > 0) needsLimiter = true;
  }

  // 3. Independent vocal pitch shift (-12..+12 semitones)
  if (Math.abs(currentPitchSemitones) >= 0.05) {
    const factor = Math.pow(2, currentPitchSemitones / 12);
    const rate = Math.max(16000, Math.min(192000, Math.round(48000 * factor)));
    const invTempo = Math.max(0.5, Math.min(2.0, 1 / factor));
    filters.push(`lavfi=[aresample=48000,asetrate=${rate},aresample=48000,atempo=${invTempo.toFixed(5)}]`);
  }

  // 4. Pro Studio DSP Rack FX (skipped only if safeFallback is triggered after mpv rejects an exotic filter)
  if (!safeFallback) {
    // 4a. Bass-preserving Karaoke Vocal Cut (keeps <170Hz kick & sub-bass intact while carving center vocal)
    if (currentVocalReduction) {
      const cutFrac = Math.max(0.2, Math.min(1, currentVocalCutStrength / 100));
      const mlev = Math.max(0.02, (1 - cutFrac * 0.96)).toFixed(3);
      const slev = (1.05 + cutFrac * 0.18).toFixed(2);
      filters.push(
        `lavfi=[aformat=channel_layouts=stereo,asplit=2[vc_lo][vc_hi];[vc_lo]lowpass=f=170[vc_b];[vc_hi]highpass=f=170,stereotools=mlev=${mlev}:slev=${slev}[vc_s];[vc_b][vc_s]amix=inputs=2:duration=shortest:normalize=0]`
      );
      needsLimiter = true;
    }

    // 4b. Sub-Bass Enhancer (deep 75Hz punch without muddying vocals)
    if (currentSubBassBoost > 0) {
      const sbGain = (currentSubBassBoost * 0.105).toFixed(1);
      filters.push(`lavfi=[bass=g=${sbGain}:f=75:w=0.65:t=q]`);
      needsLimiter = true;
    }

    // 4c. Vocal Presence & Studio Air Boost (+2.9kHz presence + 9.5kHz air shelf)
    if (currentVocalPresence > 0) {
      const vpMid = (currentVocalPresence * 0.065).toFixed(1);
      const vpAir = (currentVocalPresence * 0.045).toFixed(1);
      filters.push(`lavfi=[equalizer=f=2900:width_type=q:w=1.2:g=${vpMid},treble=g=${vpAir}:f=9500:w=0.7:t=q]`);
      needsLimiter = true;
    }

    // 4d. Tube Warmth / Analog Harmonic Saturation
    if (currentTubeWarmth > 0) {
      const tw = currentTubeWarmth / 100;
      const bodyDb = (tw * 3.8).toFixed(1);
      const compGain = (tw * 2.2).toFixed(1);
      const silkLp = Math.round(18500 - tw * 5500);
      filters.push(
        `lavfi=[equalizer=f=200:width_type=q:w=0.9:g=${bodyDb},compand=attacks=0.008:decays=0.08:points=-80/-80|-30/-26|-12/-9.5|0/-1.5:soft-knee=6:gain=${compGain},lowpass=f=${silkLp}]`
      );
      needsLimiter = true;
    }

    // 4e. Studio Mastering Compressor / Punch
    if (currentCompressorPunch > 0) {
      const cp = currentCompressorPunch / 100;
      const thr = Math.max(0.08, (0.55 - cp * 0.40)).toFixed(3);
      const ratio = (1.5 + cp * 5.0).toFixed(2);
      const makeup = (1.0 + cp * 0.85).toFixed(2);
      filters.push(`lavfi=[acompressor=threshold=${thr}:ratio=${ratio}:attack=12:release=140:makeup=${makeup}]`);
      needsLimiter = true;
    }

    // 4f. Lo-Fi Cassette (authentic tape bandlimit + analog flutter + audible bit grit; NaN-safe)
    if (currentLofiCassette) {
      const g = Math.max(0.1, Math.min(1, currentLofiGrit / 100));
      const hpHz = Math.round(130 + g * 140);
      const lpHz = Math.round(5800 - g * 3000);
      const bits = Math.round(Math.max(6, 12 - g * 5));
      const mix = (0.18 + g * 0.42).toFixed(2);
      const tremD = (0.06 + g * 0.16).toFixed(2);
      const vibF = (1.6 + g * 1.4).toFixed(2);
      filters.push(
        `lavfi=[aformat=sample_fmts=fltp:channel_layouts=stereo,highpass=f=${hpHz},lowpass=f=${lpHz},equalizer=f=900:width_type=q:w=1.0:g=2.4,acrusher=bits=${bits}:mix=${mix}:mode=lin:aa=0.5,tremolo=f=${vibF}:d=${tremD},aformat=sample_fmts=fltp:channel_layouts=stereo]`
      );
      needsLimiter = true;
    }

    // 4g. Stereo Widener (0..200%) & L/R Balance (-1..+1)
    if (Math.abs(currentStereoWidth - 100) >= 1 || Math.abs(currentStereoBalance) >= 0.02) {
      const slev = Math.max(0.016, currentStereoWidth / 100).toFixed(3);
      const bal = Math.max(-1, Math.min(1, currentStereoBalance)).toFixed(2);
      filters.push(`lavfi=[aformat=channel_layouts=stereo,stereotools=slev=${slev}:balance_out=${bal}]`);
      if (currentStereoWidth > 110) needsLimiter = true;
    }

    // 4h. Haas Spatial Stereo Enhancer (micro-delayed right channel acoustic width)
    if (currentHaasWidener && !currentMonoDownmix) {
      filters.push("lavfi=[aformat=channel_layouts=stereo,haas=level_in=1:level_out=1:side_gain=1:middle_source=mid:left_delay=2.05:right_delay=12.5:right_gain=0.92]");
      needsLimiter = true;
    }

    // 4i. BS2B Headphone Crossfeed (zero volume drop, selectable strength)
    if (currentCrossfeed && !currentMonoDownmix) {
      const cf = Math.max(0.1, Math.min(1, currentCrossfeedStrength / 100));
      const str = (0.18 + cf * 0.72).toFixed(2);
      filters.push(`lavfi=[aformat=channel_layouts=stereo,crossfeed=strength=${str}:range=0.65:slope=0.45:level_in=1:level_out=1]`);
    }

    // 4j. 8D Orbit (true 360-degree rotating azimuth + spatial room depth, selectable speed)
    if (currentOrbit8d && !currentMonoDownmix) {
      const hz = Math.max(0.05, Math.min(0.60, currentOrbitSpeed)).toFixed(2);
      filters.push(`lavfi=[aformat=channel_layouts=stereo,apulsator=mode=sine:hz=${hz}:amount=0.96:offset_l=0:offset_r=0.5:level_in=1.18:level_out=1,aecho=0.88:0.86:36|68:0.22|0.14]`);
      needsLimiter = true;
    }

    // 4k. AutoEQ Headphone Calibration (preamp + parametric peaking filters)
    if (currentAutoEqProfile && currentAutoEqProfile !== "off") {
      const prof = getAutoEqProfile(currentAutoEqProfile);
      if (prof && Array.isArray(prof.filters) && prof.filters.length > 0) {
        const autoParts = [];
        if (typeof prof.preampDb === "number" && prof.preampDb !== 0) {
          autoParts.push(`volume=${prof.preampDb}dB`);
        }
        for (const flt of prof.filters) {
          if (flt && Number.isFinite(flt.f) && Number.isFinite(flt.q) && Number.isFinite(flt.g) && flt.g !== 0) {
            autoParts.push(`equalizer=f=${flt.f}:width_type=q:w=${flt.q}:g=${flt.g}`);
          }
        }
        if (autoParts.length > 0) {
          filters.push(`lavfi=[${autoParts.join(",")}]`);
          needsLimiter = true;
        }
      }
    }
  }

  // 5. Adjustable multi-tap studio room reverb (Slowed + Reverb / Custom)
  if (currentReverbMix > 0) {
    const wet = Math.max(0.01, Math.min(1, currentReverbMix / 100));
    const decay = Math.max(0.10, Math.min(0.90, currentReverbDecay));
    const baseDelay = Math.max(20, Math.min(120, Math.round(currentReverbDelay)));
    const d1 = baseDelay;
    const d2 = Math.round(baseDelay * 1.68);
    const d3 = Math.round(baseDelay * 2.45);
    const k1 = Math.min(0.88, Math.max(0.05, wet * decay)).toFixed(2);
    const k2 = Math.min(0.74, Math.max(0.04, wet * decay * 0.68)).toFixed(2);
    const k3 = Math.min(0.60, Math.max(0.03, wet * decay * 0.42)).toFixed(2);
    const inGain = (1 - wet * 0.22).toFixed(2);
    const outGain = (0.88 + wet * 0.10).toFixed(2);
    filters.push(`lavfi=[aecho=${inGain}:${outGain}:${d1}|${d2}|${d3}:${k1}|${k2}|${k3}]`);
    needsLimiter = true;
  }

  // 6. 10-Band Parametric Equalizer (OR legacy raw filter string)
  const activeBands = [];
  for (let i = 0; i < EQ_FREQS.length; i++) {
    const gain = Number(currentEqBands[i]) || 0;
    if (gain !== 0) {
      activeBands.push(`equalizer=f=${EQ_FREQS[i]}:width_type=o:w=1.0:g=${gain}`);
    }
  }
  if (activeBands.length > 0) {
    filters.push(`lavfi=[${activeBands.join(",")}]`);
    needsLimiter = true;
  } else if (typeof currentEq === "string" && currentEq.trim()) {
    filters.push(currentEq.trim());
  }

  // 7. Mono Downmix (applied cleanly at the end of stereo processing)
  if (currentMonoDownmix && !safeFallback) {
    filters.push("lavfi=[aformat=channel_layouts=stereo,pan=stereo|c0=0.5*c0+0.5*c1|c1=0.5*c0+0.5*c1]");
  }

  // 8. Safety soft-limiter (level=disabled prevents auto-level pumping or vocal dimming!)
  if (needsLimiter && !safeFallback) {
    filters.push("lavfi=[alimiter=limit=0.95:level=disabled]");
  }

  // 9. ALWAYS append VIZ_AF last so live audio-frame telemetry stays active
  if (includeViz) {
    filters.push(VIZ_AF);
  }
  return filters.join(",");
}

async function applyAfChainSafely() {
  if (!playerProcess || playerProcess.killed) return true;
  const fullChain = buildAfArg(true, false);
  const res = await sendMpv({ command: ["set_property", "af", fullChain] }, true).catch(() => null);
  if (!res || !res.error || res.error === "success") return true;

  console.warn("[mpv] Full AF chain rejected, retrying without VIZ_AF:", res.error);
  const noVizRes = await sendMpv({ command: ["set_property", "af", buildAfArg(false, false)] }, true).catch(() => null);
  if (!noVizRes || !noVizRes.error || noVizRes.error === "success") return true;

  console.warn("[mpv] Exotic FX filter rejected, falling back to safe AF chain:", noVizRes.error);
  await sendMpv({ command: ["set_property", "af", buildAfArg(true, true)] }, true).catch(() =>
    sendMpv({ command: ["set_property", "af", buildAfArg(false, true)] }).catch(() => {})
  );
  return false;
}

const clamp01 = (v) => Math.max(0, Math.min(1, v));

// Adaptive beat/onset & auto-gain state for crisp kick/bass/snare/vocal separation
const VIZ_HIST_LEN = 28; // ~1 second rolling window at 35ms cadence
const VIZ_BAND_FREQS = [45, 70, 110, 165, 240, 350, 520, 760, 1100, 1600, 2300, 3300, 4800, 6800, 9600, 13500];
const vizDsp = {
  bassHist: new Float32Array(VIZ_HIST_LEN),
  fluxHist: new Float32Array(VIZ_HIST_LEN),
  rmsHist: new Float32Array(VIZ_HIST_LEN),
  idx: 0,
  count: 0,
  envPeak: 0.35,
  prevBass: 0,
  prevMid: 0,
  prevHigh: 0,
  lastKickAt: 0,
  lastSnareAt: 0,
  kickPulse: 0,
  snarePulse: 0
};

function resetVizDsp() {
  vizDsp.bassHist.fill(0);
  vizDsp.fluxHist.fill(0);
  vizDsp.rmsHist.fill(0);
  vizDsp.idx = 0;
  vizDsp.count = 0;
  vizDsp.envPeak = 0.35;
  vizDsp.prevBass = 0;
  vizDsp.prevMid = 0;
  vizDsp.prevHigh = 0;
  vizDsp.lastKickAt = 0;
  vizDsp.lastSnareAt = 0;
  vizDsp.kickPulse = 0;
  vizDsp.snarePulse = 0;
}

function dbToNorm(db, floorDb = -52, spanDb = 46) {
  if (!Number.isFinite(db) || db <= -70) return 0;
  return clamp01((db - floorDb) / spanDb);
}

function parseVizMetrics(data) {
  if (!data || typeof data !== "object") return null;
  const rmsDb = parseFloat(data["lavfi.astats.Overall.RMS_level"]);
  const peakDb = parseFloat(data["lavfi.astats.Overall.Peak_level"]);
  const rmsLDb = parseFloat(data["lavfi.astats.1.RMS_level"]);
  const rmsRDb = parseFloat(data["lavfi.astats.2.RMS_level"]);
  const peakLDb = parseFloat(data["lavfi.astats.1.Peak_level"]);
  const peakRDb = parseFloat(data["lavfi.astats.2.Peak_level"]);

  const centroid = parseFloat(data["lavfi.aspectralstats.1.centroid"]);
  const spread = parseFloat(data["lavfi.aspectralstats.1.spread"]);
  const flux = parseFloat(data["lavfi.aspectralstats.1.flux"]);
  const rolloff = parseFloat(data["lavfi.aspectralstats.1.rolloff"]);
  const flatness = parseFloat(data["lavfi.aspectralstats.1.flatness"]);
  const slope = parseFloat(data["lavfi.aspectralstats.1.slope"]);

  const rawRms = dbToNorm(rmsDb, -50, 44);
  const rawPeak = dbToNorm(peakDb, -44, 42);
  const rmsL = Number.isFinite(rmsLDb) ? dbToNorm(rmsLDb, -50, 44) : rawRms;
  const rmsR = Number.isFinite(rmsRDb) ? dbToNorm(rmsRDb, -50, 44) : rmsL;
  const peakL = Number.isFinite(peakLDb) ? dbToNorm(peakLDb, -44, 42) : rawPeak;
  const peakR = Number.isFinite(peakRDb) ? dbToNorm(peakRDb, -44, 42) : peakL;

  if (rawRms <= 0.008 && rawPeak <= 0.015) {
    vizDsp.kickPulse *= 0.7;
    vizDsp.snarePulse *= 0.7;
    return {
      rms: 0, peak: 0, rmsL: 0, rmsR: 0, flux: 0,
      low: 0, mid: 0, high: 0,
      sub: 0, bass: 0, lowMid: 0, highMid: 0, treble: 0,
      beat: 0, kick: 0, snare: 0, centroid: 0,
      bands: new Array(16).fill(0)
    };
  }

  // Adaptive auto-gain so both acoustic ballads & EDM drops use full visual dynamic range
  vizDsp.envPeak = Math.max(0.28, vizDsp.envPeak * 0.993, rawRms);
  const gain = Math.min(1.55, 0.78 / vizDsp.envPeak);
  const rms = clamp01(rawRms * gain);
  const peak = clamp01(Math.max(rawPeak, rawRms) * Math.min(1.35, gain));

  // Crest factor (dB difference between instantaneous peak and RMS — punch indicator!)
  const crestDb = (Number.isFinite(peakDb) && Number.isFinite(rmsDb)) ? Math.max(0, peakDb - rmsDb) : 0;
  const crest = clamp01((crestDb - 2.5) / 14);

  const cent = Number.isFinite(centroid) && centroid > 20 ? centroid : 950;
  const spr = Number.isFinite(spread) && spread > 50 ? spread : 1400;
  const roll = Number.isFinite(rolloff) && rolloff > 100 ? rolloff : 3200;
  const flat = Number.isFinite(flatness) ? clamp01(flatness * 4.5) : 0.15;
  const fluxNorm = Number.isFinite(flux) ? clamp01(Math.pow(flux * 65, 0.85)) : 0;
  // Negative spectral slope indicates bass-heavy tilt
  const bassTilt = Number.isFinite(slope) ? clamp01((-slope) * 900) : 0.35;
  const tonal = clamp01(1 - flat * 0.85);

  // 6 acoustic frequency zones derived from real spectral moments
  const lowFocus = clamp01(1 - (cent - 120) / 1700);
  const sub = clamp01(rms * (0.30 + 0.75 * lowFocus * (0.55 + 0.45 * bassTilt)) + crest * 0.35 * lowFocus);
  const bass = clamp01(rms * (0.38 + 0.72 * Math.exp(-Math.pow((cent - 260) / 720, 2))) + bassTilt * rms * 0.35 + crest * 0.42 + fluxNorm * 0.25);
  const lowMid = clamp01(rms * (0.35 + 0.70 * Math.exp(-Math.pow((cent - 620) / 850, 2))) + tonal * rms * 0.2);
  const mid = clamp01(rms * (0.32 + 0.78 * Math.exp(-Math.pow((cent - 1500) / 1350, 2))) * (0.65 + 0.45 * tonal) + fluxNorm * 0.22);
  const highMid = clamp01(rms * (0.22 + 0.75 * clamp01((roll - 1200) / 4800)) + fluxNorm * 0.45 + flat * rms * 0.35);
  const treble = clamp01(rms * (0.14 + 0.85 * clamp01((roll - 2400) / 7200) * (0.5 + 0.5 * clamp01(spr / 2800))) + flat * 0.38 + fluxNorm * 0.32);

  // Rolling history averages for adaptive beat / kick / snare onset detection
  let sumBass = 0, sumFlux = 0, sumRms = 0;
  const n = vizDsp.count || 1;
  for (let i = 0; i < n; i++) {
    sumBass += vizDsp.bassHist[i];
    sumFlux += vizDsp.fluxHist[i];
    sumRms += vizDsp.rmsHist[i];
  }
  const avgBass = sumBass / n;
  const avgFlux = sumFlux / n;
  const avgRms = sumRms / n;

  const bassEnergy = sub * 0.45 + bass * 0.55;
  const bassDelta = Math.max(0, bassEnergy - vizDsp.prevBass);
  const now = Date.now();

  // Kick / primary beat onset (low-end jump + crest/flux surge with 155ms refractory window)
  let kickHit = 0;
  if (
    vizDsp.count >= 6 &&
    now - vizDsp.lastKickAt >= 155 &&
    bassEnergy > 0.22 &&
    ((bassEnergy > avgBass * 1.18 + 0.035 && (bassDelta > 0.045 || crest > 0.28 || fluxNorm > avgFlux * 1.12)) ||
      (rms > avgRms * 1.24 + 0.04 && crest > 0.34))
  ) {
    kickHit = clamp01(0.45 + (bassEnergy - avgBass) * 2.4 + crest * 0.45 + bassDelta * 1.8);
    vizDsp.lastKickAt = now;
    vizDsp.kickPulse = Math.max(vizDsp.kickPulse, kickHit);
  } else {
    vizDsp.kickPulse *= 0.74;
  }

  // Snare / hi-hat transient onset (percussive flatness + high-mid/flux jump with 120ms refractory)
  let snareHit = 0;
  const highEnergy = highMid * 0.55 + treble * 0.45;
  const highDelta = Math.max(0, highEnergy - vizDsp.prevHigh);
  if (
    vizDsp.count >= 6 &&
    now - vizDsp.lastSnareAt >= 120 &&
    highEnergy > 0.18 &&
    fluxNorm > avgFlux * 1.26 + 0.04 &&
    (highDelta > 0.04 || flat > 0.22)
  ) {
    snareHit = clamp01(0.4 + (fluxNorm - avgFlux) * 2.2 + flat * 0.45);
    vizDsp.lastSnareAt = now;
    vizDsp.snarePulse = Math.max(vizDsp.snarePulse, snareHit);
  } else {
    vizDsp.snarePulse *= 0.72;
  }

  // Update rolling buffers
  vizDsp.bassHist[vizDsp.idx] = bassEnergy;
  vizDsp.fluxHist[vizDsp.idx] = fluxNorm;
  vizDsp.rmsHist[vizDsp.idx] = rms;
  vizDsp.idx = (vizDsp.idx + 1) % VIZ_HIST_LEN;
  if (vizDsp.count < VIZ_HIST_LEN) vizDsp.count++;
  vizDsp.prevBass = bassEnergy;
  vizDsp.prevMid = mid;
  vizDsp.prevHigh = highEnergy;

  const kick = clamp01(vizDsp.kickPulse);
  const snare = clamp01(vizDsp.snarePulse);
  const beat = clamp01(Math.max(kick, snare * 0.7));

  // Synthesize 16 logarithmic frequency-band energies locked directly to the real spectral envelope
  const logCent = Math.log2(Math.max(40, Math.min(14000, cent)));
  const logSpread = Math.max(0.75, Math.min(2.6, Math.log2(1 + spr / Math.max(120, cent)) * 1.45 + 0.65));
  const logRoll = Math.log2(Math.max(250, Math.min(16000, roll)));
  const zones = [sub, sub * 0.7 + bass * 0.3, bass, bass * 0.8 + lowMid * 0.2, lowMid, lowMid * 0.6 + mid * 0.4, mid, mid, mid * 0.7 + highMid * 0.3, highMid, highMid, highMid * 0.5 + treble * 0.5, treble, treble, treble * 0.88, treble * 0.75];

  const bands = new Array(16);
  for (let i = 0; i < 16; i++) {
    const lf = Math.log2(VIZ_BAND_FREQS[i]);
    const dist = (lf - logCent) / logSpread;
    const bell = Math.exp(-0.5 * dist * dist);
    const rollMask = lf <= logRoll ? 1 : Math.exp(-1.1 * (lf - logRoll));
    let v = zones[i] * (0.48 + 0.58 * bell) * (0.35 + 0.65 * rollMask);
    // Inject real rhythmic punch in matching frequency zones
    if (i <= 3) v += kick * (0.36 - i * 0.06);
    else if (i >= 8 && i <= 12) v += snare * 0.28;
    else if (i >= 13) v += snare * 0.20 + flat * 0.14;
    bands[i] = Number(clamp01(v).toFixed(3));
  }

  return {
    rms: Number(rms.toFixed(3)),
    peak: Number(peak.toFixed(3)),
    rmsL: Number(clamp01(rmsL * gain).toFixed(3)),
    rmsR: Number(clamp01(rmsR * gain).toFixed(3)),
    peakL: Number(clamp01(peakL * Math.min(1.35, gain)).toFixed(3)),
    peakR: Number(clamp01(peakR * Math.min(1.35, gain)).toFixed(3)),
    flux: Number(fluxNorm.toFixed(3)),
    low: Number(clamp01(bassEnergy + kick * 0.32).toFixed(3)),
    mid: Number(mid.toFixed(3)),
    high: Number(clamp01(highEnergy + snare * 0.28).toFixed(3)),
    sub: Number(sub.toFixed(3)),
    bass: Number(clamp01(bass + kick * 0.35).toFixed(3)),
    lowMid: Number(lowMid.toFixed(3)),
    highMid: Number(highMid.toFixed(3)),
    treble: Number(treble.toFixed(3)),
    beat: Number(beat.toFixed(3)),
    kick: Number(kick.toFixed(3)),
    snare: Number(snare.toFixed(3)),
    centroid: Math.round(cent),
    bands
  };
}

const fftAnalyzer = new RealFftAnalyzer();
let activeFftStream = null; // { url, headers }
let mpvClock = { pos: 0, at: 0, valid: false, buffering: false };
let clockSyncInFlight = false;
let lastClockSyncAt = 0;

function resetMpvClock() {
  mpvClock = { pos: 0, at: 0, valid: false, buffering: false };
  lastClockSyncAt = 0;
}

export function getEstimatedMpvPos() {
  if (!mpvClock.valid) return null;
  if (state !== "playing" || mpvClock.buffering) return mpvClock.pos;
  const elapsed = Math.max(0, (performance.now() - mpvClock.at) / 1000);
  return mpvClock.pos + elapsed * (currentSpeed || 1);
}

export function getRunningSonicFeatures() {
  return fftAnalyzer.getRunningFeatureSummary();
}

export function getCurrentBpm() {
  return fftAnalyzer.estimatedBpm;
}

async function syncMpvClockNow() {
  if (clockSyncInFlight || !playerProcess || !ipcClient || ipcClient.destroyed || state !== "playing") return;
  clockSyncInFlight = true;
  lastClockSyncAt = performance.now();
  try {
    const [posResp, bufResp] = await Promise.all([
      sendMpv({ command: ["get_property", "time-pos"] }, true).catch(() => null),
      sendMpv({ command: ["get_property", "paused-for-cache"] }, true).catch(() => null)
    ]);
    if (typeof posResp?.data === "number" && Number.isFinite(posResp.data)) {
      mpvClock.pos = posResp.data;
      mpvClock.at = performance.now();
      mpvClock.valid = true;
    }
    mpvClock.buffering = Boolean(bufResp?.data === true || !mpvFileLoaded);
  } catch {
  } finally {
    clockSyncInFlight = false;
  }
}

function ensureFftRunning() {
  if (!fftAnalyzer.isAvailable() || !activeFftStream?.url) return;
  if (state !== "playing" || playerEvents.listenerCount("audio-frame") === 0) return;
  if (fftAnalyzer.activeUrl === activeFftStream.url && (fftAnalyzer.proc || fftAnalyzer.chunks.size > 0)) return;
  const startAt = Math.max(0, Math.floor(getEstimatedMpvPos() || 0));
  fftAnalyzer.start(activeFftStream.url, activeFftStream.headers, startAt);
}

let vizTimer = null;
let vizInFlight = false;
let lastFallbackAt = 0;

function scheduleVizSample() {
  if (vizTimer) return;
  if (state !== "playing" || !playerProcess || playerEvents.listenerCount("audio-frame") === 0) {
    if (playerEvents.listenerCount("audio-frame") === 0) fftAnalyzer.stop();
    return;
  }

  ensureFftRunning();

  // 16ms (~60fps) cadence for true real-FFT; refreshes mpv time-pos every 240ms
  vizTimer = setTimeout(async () => {
    vizTimer = null;
    if (state !== "playing" || !playerProcess || playerEvents.listenerCount("audio-frame") === 0) {
      if (playerEvents.listenerCount("audio-frame") === 0) fftAnalyzer.stop();
      return;
    }

    const now = performance.now();
    if (now - lastClockSyncAt >= 240) {
      syncMpvClockNow();
    }

    const estPos = getEstimatedMpvPos();
    const fftFrame = (estPos !== null && !mpvClock.buffering) ? fftAnalyzer.analyzeAt(estPos) : null;

    if (fftFrame) {
      playerEvents.emit("audio-frame", fftFrame);
    } else if (!vizInFlight && now - lastFallbackAt >= 40 && ipcClient && !ipcClient.destroyed) {
      // Seamless fallback to mpv lavfi telemetry while opening 0.25s PCM buffers or if ffmpeg unavailable
      vizInFlight = true;
      lastFallbackAt = now;
      sendMpv({ command: ["get_property", "af-metadata/viz"] }, true)
        .then((resp) => {
          const metrics = parseVizMetrics(resp?.data);
          if (metrics && state === "playing") {
            playerEvents.emit("audio-frame", metrics);
          }
        })
        .catch(() => {})
        .finally(() => {
          vizInFlight = false;
        });
    }

    if (state === "playing" && playerProcess && playerEvents.listenerCount("audio-frame") > 0) {
      scheduleVizSample();
    }
  }, 16);
}

playerEvents.on("newListener", (event) => {
  if (event === "audio-frame") {
    setTimeout(() => {
      ensureFftRunning();
      scheduleVizSample();
    }, 30);
  }
});

playerEvents.on("removeListener", (event) => {
  if (event === "audio-frame" && playerEvents.listenerCount("audio-frame") === 0) {
    fftAnalyzer.stop();
  }
});

function assertDeps() {
  if (!YT_CMD) throw new Error("yt-dlp not found. Ensure it is on PATH or installed via winget.");
  if (!MPV_CMD) throw new Error("mpv not found. Ensure it is on PATH or installed via winget.");
}

function isUrl(text) {
  return /^https?:\/\//i.test(text);
}

function formatDuration(durationSeconds, existingStr = null) {
  if (existingStr) return existingStr;
  if (typeof durationSeconds !== "number" || !Number.isFinite(durationSeconds)) return null;
  const s = Math.max(0, Math.round(durationSeconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  return h > 0
    ? `${h}:${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}`
    : `${m}:${String(sec).padStart(2, "0")}`;
}

function runJson(args, errorMessage) {
  if (!YT_CMD) throw new Error("yt-dlp not found");
  return new Promise((resolve, reject) => {
    const chunks = [];
    const errChunks = [];
    const proc = spawn(YT_CMD, ["--ignore-config", "--no-warnings", ...args], {
      windowsHide: true,
      stdio: ["ignore", "pipe", "pipe"]
    });
    proc.stdout.on("data", d => chunks.push(d));
    proc.stderr.on("data", d => errChunks.push(d));
    proc.on("error", err => reject(err));
    proc.on("close", code => {
      if (code !== 0) return reject(new Error(Buffer.concat(errChunks).toString() || errorMessage));
      try { resolve(JSON.parse(Buffer.concat(chunks).toString())); }
      catch { reject(new Error(errorMessage)); }
    });
  });
}

function pickEntry(data) {
  if (!data) return null;
  if (Array.isArray(data.entries) && data.entries.length > 0) return data.entries.find(Boolean);
  return data;
}

function normalizeMeta(entry) {
  if (!entry) return null;
  const id = entry.id || null;
  const stableThumb = id && YT_ID_RE.test(id)
    ? `https://i.ytimg.com/vi/${id}/hqdefault.jpg`
    : null;
  const thumbnail = stableThumb ||
    (Array.isArray(entry.thumbnails) && entry.thumbnails.length > 0
      ? entry.thumbnails[entry.thumbnails.length - 1].url
      : null) || entry.thumbnail || null;
  const durationSeconds = typeof entry.duration === "number" ? entry.duration : null;
  const durationStr = formatDuration(durationSeconds, entry.duration_string || null);

  return {
    id,
    title: entry.title,
    uploader: entry.uploader || entry.channel || "",
    duration: durationStr,
    durationSeconds,
    thumbnail,
    webpageUrl: entry.webpage_url || entry.url
  };
}

const AUDIO_FORMAT_SEL =
  "bestaudio[acodec!=none][protocol^=http][protocol!=m3u8_native][protocol!=m3u8]/bestaudio[acodec!=none]/bestaudio/best";

function extractCaptions(entry) {
  if (!entry || !entry.id) return;
  const list = [];
  const collect = (mapObj, isAuto) => {
    if (!mapObj || typeof mapObj !== "object") return;
    for (const [lang, tracks] of Object.entries(mapObj)) {
      if (!Array.isArray(tracks)) continue;
      const picked =
        tracks.find(t => t.ext === "vtt" && t.url) ||
        tracks.find(t => t.ext === "json3" && t.url) ||
        tracks.find(t => t.url);
      if (picked) {
        list.push({ lang, ext: picked.ext || "vtt", url: picked.url, auto: isAuto });
      }
    }
  };
  collect(entry.subtitles, false);
  collect(entry.automatic_captions, true);
  if (list.length > 0) {
    captionsCache.set(entry.id, { t: Date.now(), tracks: list });
  }
}

export function getCachedCaptions(videoId) {
  if (!videoId) return [];
  const hit = captionsCache.get(videoId);
  if (hit && Date.now() - hit.t < 20 * 60 * 1000) return hit.tracks;
  return [];
}

function extractDirectAudioFromEntry(entry) {
  if (!entry) return { streamUrl: null, httpHeaders: null };
  // Prefer direct audio-only HTTP/HTTPS URL over HLS manifests
  const isDirectHttp = (u, proto) =>
    typeof u === "string" && /^https?:\/\//i.test(u) && !String(proto || "").includes("m3u8") && !u.includes(".m3u8");

  if (Array.isArray(entry.requested_formats) && entry.requested_formats.length > 0) {
    const audioFmt = entry.requested_formats.find(f => f.acodec && f.acodec !== "none" && (!f.vcodec || f.vcodec === "none"))
      || entry.requested_formats.find(f => f.acodec && f.acodec !== "none");
    if (audioFmt && isDirectHttp(audioFmt.url, audioFmt.protocol)) {
      return { streamUrl: audioFmt.url, httpHeaders: audioFmt.http_headers || entry.http_headers || null };
    }
  }

  if (isDirectHttp(entry.url, entry.protocol) && (!entry.acodec || entry.acodec !== "none")) {
    return { streamUrl: entry.url, httpHeaders: entry.http_headers || null };
  }

  if (Array.isArray(entry.formats)) {
    const audioOnly = entry.formats
      .filter(f => f.acodec && f.acodec !== "none" && (!f.vcodec || f.vcodec === "none") && isDirectHttp(f.url, f.protocol))
      .sort((a, b) => (Number(b.abr || b.tbr || 0) - Number(a.abr || a.tbr || 0)));
    if (audioOnly.length > 0) {
      return { streamUrl: audioOnly[0].url, httpHeaders: audioOnly[0].http_headers || entry.http_headers || null };
    }
  }

  if (typeof entry.url === "string" && /^https?:\/\//i.test(entry.url)) {
    return { streamUrl: entry.url, httpHeaders: entry.http_headers || null };
  }

  return { streamUrl: null, httpHeaders: null };
}

// Single-pass yt-dlp resolution: fetches metadata + direct audio stream + HTTP headers + captions in ONE call!
async function resolveTrackBundle(target) {
  if (!YT_CMD) throw new Error("yt-dlp not found");
  const cachedMeta = metaCache.get(target);
  const cachedUrl = urlCache.get(target);
  if (cachedMeta && Date.now() - cachedMeta.t < CACHE_MS && cachedUrl && Date.now() - cachedUrl.t < CACHE_MS) {
    return {
      meta: cachedMeta.v,
      streamUrl: cachedUrl.v.streamUrl,
      httpHeaders: cachedUrl.v.httpHeaders
    };
  }

  const data = await runJson(
    ["-J", "--no-playlist", "-f", AUDIO_FORMAT_SEL, target],
    "Unable to resolve track via yt-dlp"
  );
  const entry = pickEntry(data);
  if (!entry) throw new Error("No track data found");

  extractCaptions(entry);
  const meta = normalizeMeta(entry);
  const { streamUrl, httpHeaders } = extractDirectAudioFromEntry(entry);

  if (meta) metaCache.set(target, { t: Date.now(), v: meta });
  if (streamUrl) urlCache.set(target, { t: Date.now(), v: { streamUrl, httpHeaders } });

  return { meta, streamUrl, httpHeaders };
}

async function resolveUrl(target) {
  const bundle = await resolveTrackBundle(target);
  return bundle.streamUrl;
}

async function getMetadata(target) {
  const cached = metaCache.get(target);
  if (cached && Date.now() - cached.t < CACHE_MS) return cached.v;
  const bundle = await resolveTrackBundle(target);
  if (!bundle.meta) throw new Error("No metadata found");
  return bundle.meta;
}

function rejectPendingIpc(reason) {
  for (const [id, entry] of pendingIpcRequests.entries()) {
    if (entry.timer) clearTimeout(entry.timer);
    pendingIpcRequests.delete(id);
    entry.reject(new Error(reason));
  }
}

function cleanupIpc() {
  ipcBuffer = "";
  rejectPendingIpc("IPC connection closed");
  if (ipcClient) {
    try { ipcClient.destroy(); } catch {}
    ipcClient = null;
  }
}

function removeIpcSocket() {
  if (process.platform !== "win32") {
    try { if (fs.existsSync(IPC_PIPE)) fs.unlinkSync(IPC_PIPE); } catch {}
  }
}

function killMpvProcesses() {
  fftAnalyzer.stop();
  activeFftStream = null;
  resetMpvClock();
  // Capture proc BEFORE clearing playerProcess so we never lose the PID
  const proc = playerProcess;
  playerProcess = null;

  if (proc && !proc.killed) {
    const pid = proc.pid;
    try {
      if (process.platform === "win32" && pid) {
        spawnSync("taskkill", ["/PID", String(pid), "/F", "/T"], { windowsHide: true, stdio: "ignore" });
      } else if (pid) {
        try { process.kill(pid, "SIGKILL"); } catch {}
      }
    } catch {}
  }

  cleanupIpc();
  removeIpcSocket();
}

let shutdownRegistered = false;
function registerShutdown() {
  if (shutdownRegistered) return;
  shutdownRegistered = true;
  process.once("exit", () => { killMpvProcesses(); });
  process.once("SIGINT", () => { killMpvProcesses(); process.exit(0); });
  process.once("SIGTERM", () => { killMpvProcesses(); process.exit(0); });
}
registerShutdown();

async function forceStopPlayer(clearPending = true) {
  if (clearPending) {
    if (pendingPlayRequest) pendingPlayRequest.cancelled = true;
    pendingPlayRequest = null;
  }

  const hadProc = Boolean(playerProcess);
  killMpvProcesses();
  if (hadProc) await delay(150);

  state = "idle";
  lastUrl = null;
  lastMeta = null;
  cachedTelemetry = null;
  abLoop = { a: null, b: null };
}

function handleMpvEvent(obj) {
  if (!obj || typeof obj !== "object" || !obj.event) return;
  if (obj.event === "file-loaded" || obj.event === "playback-restart") {
    mpvFileLoaded = true;
    return;
  }
  if (obj.event === "end-file") {
    if (manualStopGuard || switchingTrackGuard || state === "idle") return;

    // Auto-fallback to mpv's built-in ytdl_hook if direct CDN stream errored or ended before loading
    if ((obj.reason === "error" || (obj.reason === "eof" && !mpvFileLoaded)) && !usedFallback && currentFallbackUrl) {
      const fbUrl = currentFallbackUrl;
      usedFallback = true;
      mpvFileLoaded = false;
      console.warn(`[mpv] Direct stream failed (${obj.reason}) — retrying via ytdl_hook: ${fbUrl}`);
      switchingTrackGuard = true;
      sendMpv({ command: ["set_property", "user-agent", ""] }).catch(() => {});
      sendMpv({ command: ["set_property", "referrer", ""] }).catch(() => {});
      sendMpv({ command: ["loadfile", fbUrl, "replace"] }, true)
        .then(() => sendMpv({ command: ["set_property", "pause", false] }).catch(() => {}))
        .catch(() => {
          state = "idle";
        })
        .finally(() => {
          switchingTrackGuard = false;
        });
      return;
    }

    // Stream genuinely failed even after fallback — stop lying about "playing"
    if (obj.reason === "error") {
      console.warn("[mpv] Playback error — marking idle");
      state = "idle";
      mpvFileLoaded = false;
      cachedTelemetry = null;
      abLoop = { a: null, b: null };
      return;
    }

    // Emit track-ended ONLY on genuine natural EOF after file loaded
    if (obj.reason === "eof" && mpvFileLoaded) {
      fftAnalyzer.stop();
      activeFftStream = null;
      resetMpvClock();
      state = "idle";
      mpvFileLoaded = false;
      lastUrl = null;
      lastMeta = null;
      cachedTelemetry = null;
      abLoop = { a: null, b: null };
      playerEvents.emit("track-ended", { reason: "eof" });
    }
  }
}

function onIpcData(chunk) {
  ipcBuffer += chunk.toString();
  const lines = ipcBuffer.split("\n");
  ipcBuffer = lines.pop() ?? "";
  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed) continue;
    let obj;
    try { obj = JSON.parse(trimmed); } catch { continue; }
    if (obj.request_id !== undefined && pendingIpcRequests.has(obj.request_id)) {
      const entry = pendingIpcRequests.get(obj.request_id);
      pendingIpcRequests.delete(obj.request_id);
      if (entry.timer) clearTimeout(entry.timer);
      entry.resolve(obj);
    } else if (obj.event) {
      handleMpvEvent(obj);
    }
  }
}

async function connectIpc(retries = 25) {
  if (ipcClient && !ipcClient.destroyed) return;
  cleanupIpc();
  for (let i = 0; i < retries; i++) {
    try {
      await new Promise((resolve, reject) => {
        const client = createConnection(IPC_PIPE, () => {
          ipcClient = client;
          ipcBuffer = "";
          ipcClient.setEncoding("utf8");
          ipcClient.on("data", onIpcData);
          ipcClient.once("close", () => {
            if (ipcClient === client) {
              ipcClient = null;
              ipcBuffer = "";
              rejectPendingIpc("IPC connection closed");
            }
          });
          ipcClient.on("error", () => {});
          resolve();
        });
        client.once("error", reject);
      });
      return;
    } catch {
      await delay(80);
    }
  }
  throw new Error("Could not connect to mpv IPC server");
}

function sendMpv(cmd, expectResponse = false) {
  return _rawSend(cmd, expectResponse);
}

async function _rawSend(cmd, expectResponse) {
  if (!ipcClient || ipcClient.destroyed) await connectIpc();
  return new Promise((resolve, reject) => {
    const id = ++requestId;
    const payload = { ...cmd, request_id: id };

    if (expectResponse) {
      const timer = setTimeout(() => {
        if (pendingIpcRequests.has(id)) {
          pendingIpcRequests.delete(id);
          reject(new Error("mpv IPC timeout"));
        }
      }, 2500);
      pendingIpcRequests.set(id, { resolve, reject, timer });
    }

    ipcClient.write(`${JSON.stringify(payload)}\n`, (err) => {
      if (err) {
        if (expectResponse && pendingIpcRequests.has(id)) {
          const entry = pendingIpcRequests.get(id);
          pendingIpcRequests.delete(id);
          if (entry.timer) clearTimeout(entry.timer);
        }
        reject(err);
        return;
      }
      if (!expectResponse) resolve(null);
    });
  });
}

function spawnWarmMpv() {
  if (!MPV_CMD) throw new Error("mpv not found");
  removeIpcSocket();
  const args = [
    "--no-video",
    "--force-window=no",
    "--idle=yes",
    "--keep-open=no",
    "--msg-level=all=error",
    "--cache=yes",
    "--cache-pause-initial=no",
    "--demuxer-readahead-secs=5",
    "--demuxer-max-bytes=32MiB",
    "--audio-stream-silence=no",
    `--ytdl-format=${AUDIO_FORMAT_SEL}`,
    `--volume=${getEffectiveVolume()}`,
    `--mute=${currentMuted ? "yes" : "no"}`,
    `--speed=${currentSpeed}`,
    `--audio-pitch-correction=${currentPitchCorrection ? "yes" : "no"}`,
    `--loop-file=${currentLoopOne ? "inf" : "no"}`,
    `--af=${buildAfArg()}`,
    `--input-ipc-server=${IPC_PIPE}`
  ];
  if (YT_CMD) {
    args.push(`--script-opts=ytdl_hook-ytdl_path=${YT_CMD}`);
  }

  const proc = spawn(MPV_CMD, args, { windowsHide: true, stdio: ["ignore", "ignore", "pipe"] });
  proc.stderr?.on("data", (d) => {
    const msg = d.toString().trim();
    if (msg) console.warn("[mpv]", msg);
  });
  proc.on("exit", () => {
    if (playerProcess === proc) {
      playerProcess = null;
      cleanupIpc();
      removeIpcSocket();
      state = "idle";
      mpvFileLoaded = false;
      lastUrl = null;
      lastMeta = null;
      cachedTelemetry = null;
      abLoop = { a: null, b: null };
    }
  });
  playerProcess = proc;
  return proc;
}

async function ensureMpvRunning() {
  if (playerProcess && !playerProcess.killed && playerProcess.exitCode === null) {
    try {
      await connectIpc(15);
      return;
    } catch {
      // Zombie or stale pipe — restart cleanly
      await forceStopPlayer(false);
    }
  }

  if (mpvStartingPromise) {
    await mpvStartingPromise;
    return;
  }

  mpvStartingPromise = (async () => {
    spawnWarmMpv();
    await connectIpc(30);
  })();

  try {
    await mpvStartingPromise;
  } finally {
    mpvStartingPromise = null;
  }
}

// ── Pre-resolve cache for next-track prefetch ─────────────────────────────
const prefetchCache = new Map();

function normalizeTarget(input) {
  if (!input) return null;
  if (isUrl(input)) return input;
  const id = input.replace(/^ytsearch\d+:/, "").trim();
  if (YT_ID_RE.test(id)) return `https://www.youtube.com/watch?v=${id}`;
  return `ytsearch1:${id}`;
}

export async function prefetchNext(input) {
  if (!input || !YT_CMD) return;
  const target = normalizeTarget(input);
  if (!target) return;

  const alreadyPrefetched = prefetchCache.get(target);
  if (alreadyPrefetched && alreadyPrefetched.streamUrl && Date.now() - alreadyPrefetched.t < CACHE_MS) return;

  prefetchCache.set(target, null);
  try {
    const bundle = await resolveTrackBundle(target);
    prefetchCache.set(target, { ...bundle, t: Date.now() });
    console.log(`[prefetch] cached next track: ${bundle.meta?.title || target}${bundle.streamUrl ? " (stream ready)" : ""}`);
  } catch {
    prefetchCache.delete(target);
  }
}

function consumePrefetch(target) {
  const hit = prefetchCache.get(target);
  if (hit && Date.now() - hit.t <= 4 * 60 * 1000) {
    prefetchCache.delete(target);
    return hit;
  }
  if (hit) prefetchCache.delete(target);
  const mc = metaCache.get(target);
  const uc = urlCache.get(target);
  if (mc && Date.now() - mc.t < CACHE_MS) {
    return {
      meta: mc.v,
      streamUrl: (uc && Date.now() - uc.t < CACHE_MS) ? uc.v.streamUrl : null,
      httpHeaders: (uc && Date.now() - uc.t < CACHE_MS) ? uc.v.httpHeaders : null,
      t: mc.t
    };
  }
  return null;
}

export async function play(input) {
  if (!MPV_CMD) throw new Error("mpv not found. Ensure it is on PATH or installed via winget.");
  const rawInput = typeof input === "string" ? input.trim() : "";
  if (!rawInput) throw new Error("Invalid input");

  // Hybrid Local Audio & Offline YouTube Cache check BEFORE yt-dlp resolution
  const localFilePath = resolveLocalFilePath(rawInput);
  const isLocalPlayback = Boolean(localFilePath);

  if (!isLocalPlayback) {
    assertDeps();
  }

  const target = isLocalPlayback ? localFilePath : normalizeTarget(rawInput);
  if (!target) throw new Error("Invalid input");

  const requestTimestamp = Date.now();
  if (lastPlayRequest.target === target && requestTimestamp - lastPlayRequest.time < 1000 && state !== "idle") {
    return { status: state, url: target, backend: isLocalPlayback ? "mpv+local" : "mpv+yt-dlp", meta: lastMeta };
  }
  lastPlayRequest = { target, time: requestTimestamp };

  const myRequestId = ++playRequestId;
  if (pendingPlayRequest) pendingPlayRequest.cancelled = true;
  const currentRequest = { id: myRequestId, cancelled: false, timestamp: requestTimestamp };
  pendingPlayRequest = currentRequest;

  // Reset track metadata immediately so UI never displays stale track info while resolving
  lastMeta = null;
  lastUrl = null;
  cachedTelemetry = null;
  abLoop = { a: null, b: null };
  mpvFileLoaded = false;
  currentFallbackUrl = null;
  usedFallback = false;
  state = "loading";

  // Stop any currently playing audio cleanly without tearing down persistent mpv
  if (playerProcess && ipcClient && !ipcClient.destroyed) {
    switchingTrackGuard = true;
    await sendMpv({ command: ["stop"] }).catch(() => {});
  }

  let meta = null;
  let cachedStreamUrl = null;
  let httpHeaders = null;

  if (isLocalPlayback) {
    // Extract track ID for metadata lookup (local:<hash> or 11-char YT ID)
    let lookupId = rawInput;
    const ytMatch = rawInput.match(/(?:youtube\.com\/watch\?[^#]*v=|youtu\.be\/)([A-Za-z0-9_-]{11})/);
    if (ytMatch) lookupId = ytMatch[1];
    const storedMeta = getLocalFileMeta(lookupId);
    const baseName = path.basename(localFilePath, path.extname(localFilePath));
    meta = storedMeta ? { ...storedMeta } : {
      id: YT_ID_RE.test(lookupId) ? lookupId : `local:${path.basename(localFilePath)}`,
      title: baseName,
      uploader: "Local File",
      duration: null,
      durationSeconds: null,
      thumbnail: YT_ID_RE.test(lookupId) ? `https://i.ytimg.com/vi/${lookupId}/hqdefault.jpg` : null,
      source: YT_ID_RE.test(lookupId) ? "offline" : "local"
    };
    meta.offline = true;
    cachedStreamUrl = localFilePath;
    httpHeaders = null;
    console.log(`[play] local/offline file ready -> ${meta.title} (${localFilePath})`);
  } else {
    try {
      const prefetched = consumePrefetch(target);
      if (prefetched && prefetched.streamUrl) {
        meta = prefetched.meta;
        cachedStreamUrl = prefetched.streamUrl;
        httpHeaders = prefetched.httpHeaders || null;
      } else {
        // Single-pass yt-dlp resolution (faster + exact matching headers!)
        const bundle = await resolveTrackBundle(target);
        meta = bundle.meta;
        cachedStreamUrl = bundle.streamUrl;
        httpHeaders = bundle.httpHeaders;
      }
    } catch (e) {
      console.warn("[play] resolution failed, falling back to ytdl_hook:", e.message);
    }
  }

  if (currentRequest.cancelled || myRequestId !== playRequestId) {
    switchingTrackGuard = false;
    return { status: "cancelled", url: null, backend: isLocalPlayback ? "mpv+local" : "mpv+yt-dlp", meta: null };
  }

  const webpageFallback = isLocalPlayback ? localFilePath : (meta?.webpageUrl || target);
  const playUrl = cachedStreamUrl || webpageFallback;
  currentFallbackUrl = isLocalPlayback ? null : webpageFallback;
  usedFallback = !isLocalPlayback && playUrl === webpageFallback;
  if (!isLocalPlayback && cachedStreamUrl) console.log(`[play] direct stream ready -> ${meta?.title || target}`);

  await ensureMpvRunning();

  if (currentRequest.cancelled || myRequestId !== playRequestId) {
    switchingTrackGuard = false;
    return { status: "cancelled", url: null, backend: isLocalPlayback ? "mpv+local" : "mpv+yt-dlp", meta: null };
  }

  switchingTrackGuard = true;
  manualStopGuard = false;
  mpvFileLoaded = false;
  abLoop = { a: null, b: null };
  currentFadeGain = 1.0;

  try {
    const ua = (httpHeaders && (httpHeaders["User-Agent"] || httpHeaders["user-agent"])) || "";
    const ref = (httpHeaders && (httpHeaders["Referer"] || httpHeaders["referer"])) || "";
    await sendMpv({ command: ["set_property", "user-agent", ua] }).catch(() => {});
    await sendMpv({ command: ["set_property", "referrer", ref] }).catch(() => {});
    await sendMpv({ command: ["set_property", "volume", getEffectiveVolume()] }).catch(() => {});
    await sendMpv({ command: ["set_property", "ab-loop-a", "no"] }).catch(() => {});
    await sendMpv({ command: ["set_property", "ab-loop-b", "no"] }).catch(() => {});
    await applyAfChainSafely();
    await sendMpv({ command: ["loadfile", playUrl, "replace"] }, true);
    await sendMpv({ command: ["set_property", "pause", false] }).catch(() => {});
  } finally {
    switchingTrackGuard = false;
  }

  if (currentRequest.cancelled || myRequestId !== playRequestId) {
    return { status: "cancelled", url: null, backend: isLocalPlayback ? "mpv+local" : "mpv+yt-dlp", meta: null };
  }

  lastUrl = playUrl;
  lastMeta = meta;
  state = "playing";
  if (pendingPlayRequest === currentRequest) pendingPlayRequest = null;

  resetVizDsp();
  resetMpvClock();
  fftAnalyzer.stop();
  activeFftStream = cachedStreamUrl ? { url: cachedStreamUrl, headers: httpHeaders } : null;
  if (activeFftStream && playerEvents.listenerCount("audio-frame") > 0) {
    fftAnalyzer.start(activeFftStream.url, activeFftStream.headers, 0);
  }
  playerEvents.emit("track-started", { meta });
  scheduleVizSample();

  return { status: state, url: playUrl, backend: isLocalPlayback ? "mpv+local" : "mpv+yt-dlp", meta };
}

export async function pause() {
  if (playerProcess && state === "idle") throw new Error("Nothing is playing");
  try {
    await sendMpv({ command: ["set_property", "pause", true] }, true);
    state = "paused";
    playerEvents.emit("track-paused", { meta: lastMeta });
    return { status: state, url: lastUrl, meta: lastMeta };
  } catch {
    throw new Error("Nothing is playing");
  }
}

export async function resume() {
  if (playerProcess && state === "idle") throw new Error("Nothing is playing");
  try {
    await sendMpv({ command: ["set_property", "pause", false] }, true);
    state = "playing";
    playerEvents.emit("track-resumed", { meta: lastMeta });
    scheduleVizSample();
    return { status: state, url: lastUrl, meta: lastMeta };
  } catch {
    throw new Error("Nothing is playing");
  }
}

export async function stop() {
  const url = lastUrl;
  const meta = lastMeta;

  resetVizDsp();
  fftAnalyzer.stop();
  activeFftStream = null;
  resetMpvClock();
  currentFadeGain = 1.0;
  playRequestId++;
  if (pendingPlayRequest) {
    pendingPlayRequest.cancelled = true;
    pendingPlayRequest = null;
  }
  lastPlayRequest = { target: null, time: 0 };

  manualStopGuard = true;
  abLoop = { a: null, b: null };
  state = "idle";
  lastUrl = null;
  lastMeta = null;
  cachedTelemetry = null;

  // Keep mpv warm/idle via IPC stop command
  if (playerProcess && !playerProcess.killed) {
    try {
      await sendMpv({ command: ["set_property", "ab-loop-a", "no"] }).catch(() => {});
      await sendMpv({ command: ["set_property", "ab-loop-b", "no"] }).catch(() => {});
      await sendMpv({ command: ["set_property", "volume", getEffectiveVolume()] }).catch(() => {});
      await sendMpv({ command: ["stop"] }, true);
    } catch {}
  } else {
    // Support CLI invoking stop against an already running mpv IPC pipe
    try {
      await sendMpv({ command: ["stop"] }, true);
    } catch {}
  }

  playerEvents.emit("track-stopped", { meta });
  setTimeout(() => { manualStopGuard = false; }, 120);
  return { status: state, url, meta };
}

export async function seek(seconds) {
  if (seconds === undefined || seconds === null) throw new Error("Seek value required");
  if (playerProcess && state === "idle") throw new Error("Nothing is playing");
  const targetSec = Number(seconds);
  if (!Number.isFinite(targetSec) || targetSec < 0) throw new Error("Invalid seek position");
  try {
    await sendMpv({ command: ["set_property", "time-pos", targetSec] }, true);
    mpvClock.pos = targetSec;
    mpvClock.at = performance.now();
    mpvClock.valid = true;
    mpvClock.buffering = false;
    playerEvents.emit("track-seeked", { position: targetSec, meta: lastMeta });
  } catch {
    throw new Error("Player not ready yet");
  }
  return { status: state, url: lastUrl, meta: lastMeta, position: targetSec };
}

export function getVolume() {
  return currentVolume;
}

export async function setFadeGain(mult) {
  const n = Number(mult);
  currentFadeGain = Number.isFinite(n) ? Math.max(0, Math.min(1, n)) : 1.0;
  const eff = getEffectiveVolume();
  if (playerProcess && !playerProcess.killed && ipcClient && !ipcClient.destroyed) {
    try {
      await sendMpv({ command: ["set_property", "volume", eff] });
    } catch {}
  }
  return { fadeGain: currentFadeGain, effectiveVolume: eff };
}

export async function setVolume(level) {
  const vol = Math.max(0, Math.min(100, Number(level)));
  if (Number.isNaN(vol)) throw new Error("Volume must be a number 0-100");
  currentVolume = Math.round(vol);
  const eff = getEffectiveVolume();

  if (playerProcess && !playerProcess.killed) {
    try {
      await sendMpv({ command: ["set_property", "volume", eff] });
    } catch {}
  } else if (ipcClient && !ipcClient.destroyed) {
    try {
      await sendMpv({ command: ["set_property", "volume", eff] });
    } catch {}
  }

  return { status: state, url: lastUrl, meta: lastMeta, volume: currentVolume, muted: currentMuted };
}

export async function setMute(muted) {
  currentMuted = typeof muted === "boolean" ? muted : !currentMuted;
  if (playerProcess && !playerProcess.killed) {
    try {
      await sendMpv({ command: ["set_property", "mute", currentMuted] });
    } catch {}
  }
  return { muted: currentMuted, volume: currentVolume };
}

export async function setLoopOne(enabled) {
  currentLoopOne = Boolean(enabled);
  if (playerProcess && !playerProcess.killed) {
    try {
      await sendMpv({ command: ["set_property", "loop-file", currentLoopOne ? "inf" : "no"] });
    } catch {}
  }
  return { loopOne: currentLoopOne };
}

export async function setAudioSettings({
  speed,
  pitchCorrection,
  pitchSemitones,
  reverbMix,
  reverbDecay,
  reverbDelay,
  vibe,
  loudnorm,
  autoEqProfile,
  preampDb,
  stereoBalance,
  monoDownmix,
  stereoWidth,
  haasWidener,
  subBassBoost,
  vocalPresence,
  tubeWarmth,
  compressorPunch,
  crossfeed,
  crossfeedStrength,
  vocalReduction,
  vocalCutStrength,
  lofiCassette,
  lofiGrit,
  orbit8d,
  orbitSpeed,
  resetDspRack
} = {}) {
  if (resetDspRack === true) {
    currentPreampDb = 0;
    currentStereoBalance = 0;
    currentMonoDownmix = false;
    currentStereoWidth = 100;
    currentHaasWidener = false;
    currentSubBassBoost = 0;
    currentVocalPresence = 0;
    currentTubeWarmth = 0;
    currentCompressorPunch = 0;
    currentCrossfeed = false;
    currentCrossfeedStrength = 55;
    currentVocalReduction = false;
    currentVocalCutStrength = 85;
    currentLofiCassette = false;
    currentLofiGrit = 55;
    currentOrbit8d = false;
    currentOrbitSpeed = 0.22;
    currentAutoEqProfile = "off";
    currentLoudnorm = false;
  }

  if (vibe === "slowed") {
    currentVibe = "slowed";
    currentSpeed = 0.85;
    currentPitchCorrection = false;
    currentPitchSemitones = 0;
    currentReverbMix = 48;
    currentReverbDecay = 0.62;
    currentReverbDelay = 68;
  } else if (vibe === "nightcore") {
    currentVibe = "nightcore";
    currentSpeed = 1.22;
    currentPitchCorrection = false;
    currentPitchSemitones = 0;
    currentReverbMix = 0;
    currentReverbDecay = 0.45;
    currentReverbDelay = 60;
  } else if (vibe === "normal") {
    currentVibe = "normal";
    currentSpeed = 1.0;
    currentPitchCorrection = true;
    currentPitchSemitones = 0;
    currentReverbMix = 0;
    currentReverbDecay = 0.45;
    currentReverbDelay = 60;
  } else if (vibe === "custom") {
    currentVibe = "custom";
  }

  // Fine-grained overrides (applied AFTER preset defaults so user can customize Slowed+Reverb / Nightcore!)
  if (speed !== undefined && speed !== null) {
    const parsedSpeed = Number(speed);
    if (Number.isFinite(parsedSpeed)) {
      currentSpeed = Math.round(Math.max(0.5, Math.min(2.0, parsedSpeed)) * 100) / 100;
    }
  }

  if (typeof pitchCorrection === "boolean") {
    currentPitchCorrection = pitchCorrection;
  }

  if (pitchSemitones !== undefined && pitchSemitones !== null) {
    const p = Number(pitchSemitones);
    if (Number.isFinite(p)) {
      currentPitchSemitones = Math.round(Math.max(-12, Math.min(12, p)) * 2) / 2;
    }
  }

  if (reverbMix !== undefined && reverbMix !== null) {
    const m = Number(reverbMix);
    if (Number.isFinite(m)) {
      currentReverbMix = Math.round(Math.max(0, Math.min(100, m)));
    }
  }

  if (reverbDecay !== undefined && reverbDecay !== null) {
    const d = Number(reverbDecay);
    if (Number.isFinite(d)) {
      currentReverbDecay = Math.round(Math.max(0.10, Math.min(0.90, d)) * 100) / 100;
    }
  }

  if (reverbDelay !== undefined && reverbDelay !== null) {
    const dl = Number(reverbDelay);
    if (Number.isFinite(dl)) {
      currentReverbDelay = Math.round(Math.max(20, Math.min(120, dl)));
    }
  }

  if (typeof loudnorm === "boolean") currentLoudnorm = loudnorm;
  if (typeof autoEqProfile === "string") currentAutoEqProfile = getAutoEqProfile(autoEqProfile).id;

  if (preampDb !== undefined && preampDb !== null && Number.isFinite(Number(preampDb))) {
    currentPreampDb = Math.round(Math.max(-12, Math.min(12, Number(preampDb))) * 10) / 10;
  }
  if (stereoBalance !== undefined && stereoBalance !== null && Number.isFinite(Number(stereoBalance))) {
    currentStereoBalance = Math.round(Math.max(-1, Math.min(1, Number(stereoBalance))) * 100) / 100;
  }
  if (typeof monoDownmix === "boolean") currentMonoDownmix = monoDownmix;
  if (stereoWidth !== undefined && stereoWidth !== null && Number.isFinite(Number(stereoWidth))) {
    currentStereoWidth = Math.round(Math.max(0, Math.min(200, Number(stereoWidth))));
  }
  if (typeof haasWidener === "boolean") currentHaasWidener = haasWidener;
  if (subBassBoost !== undefined && subBassBoost !== null && Number.isFinite(Number(subBassBoost))) {
    currentSubBassBoost = Math.round(Math.max(0, Math.min(100, Number(subBassBoost))));
  }
  if (vocalPresence !== undefined && vocalPresence !== null && Number.isFinite(Number(vocalPresence))) {
    currentVocalPresence = Math.round(Math.max(0, Math.min(100, Number(vocalPresence))));
  }
  if (tubeWarmth !== undefined && tubeWarmth !== null && Number.isFinite(Number(tubeWarmth))) {
    currentTubeWarmth = Math.round(Math.max(0, Math.min(100, Number(tubeWarmth))));
  }
  if (compressorPunch !== undefined && compressorPunch !== null && Number.isFinite(Number(compressorPunch))) {
    currentCompressorPunch = Math.round(Math.max(0, Math.min(100, Number(compressorPunch))));
  }

  if (typeof crossfeed === "boolean") currentCrossfeed = crossfeed;
  if (crossfeedStrength !== undefined && crossfeedStrength !== null && Number.isFinite(Number(crossfeedStrength))) {
    currentCrossfeedStrength = Math.round(Math.max(10, Math.min(100, Number(crossfeedStrength))));
  }
  if (typeof vocalReduction === "boolean") currentVocalReduction = vocalReduction;
  if (vocalCutStrength !== undefined && vocalCutStrength !== null && Number.isFinite(Number(vocalCutStrength))) {
    currentVocalCutStrength = Math.round(Math.max(20, Math.min(100, Number(vocalCutStrength))));
  }
  if (typeof lofiCassette === "boolean") currentLofiCassette = lofiCassette;
  if (lofiGrit !== undefined && lofiGrit !== null && Number.isFinite(Number(lofiGrit))) {
    currentLofiGrit = Math.round(Math.max(10, Math.min(100, Number(lofiGrit))));
  }
  if (typeof orbit8d === "boolean") currentOrbit8d = orbit8d;
  if (orbitSpeed !== undefined && orbitSpeed !== null && Number.isFinite(Number(orbitSpeed))) {
    currentOrbitSpeed = Math.round(Math.max(0.05, Math.min(0.60, Number(orbitSpeed))) * 100) / 100;
  }

  if (playerProcess && !playerProcess.killed) {
    try {
      await Promise.all([
        sendMpv({ command: ["set_property", "speed", currentSpeed] }).catch(() => {}),
        sendMpv({ command: ["set_property", "audio-pitch-correction", currentPitchCorrection] }).catch(() => {}),
        applyAfChainSafely()
      ]);
    } catch {}
  }

  const out = {
    speed: currentSpeed,
    pitchCorrection: currentPitchCorrection,
    pitchSemitones: currentPitchSemitones,
    reverbMix: currentReverbMix,
    reverbDecay: currentReverbDecay,
    reverbDelay: currentReverbDelay,
    vibe: currentVibe,
    loudnorm: currentLoudnorm,
    autoEqProfile: currentAutoEqProfile,
    preampDb: currentPreampDb,
    stereoBalance: currentStereoBalance,
    monoDownmix: currentMonoDownmix,
    stereoWidth: currentStereoWidth,
    haasWidener: currentHaasWidener,
    subBassBoost: currentSubBassBoost,
    vocalPresence: currentVocalPresence,
    tubeWarmth: currentTubeWarmth,
    compressorPunch: currentCompressorPunch,
    crossfeed: currentCrossfeed,
    crossfeedStrength: currentCrossfeedStrength,
    vocalReduction: currentVocalReduction,
    vocalCutStrength: currentVocalCutStrength,
    lofiCassette: currentLofiCassette,
    lofiGrit: currentLofiGrit,
    orbit8d: currentOrbit8d,
    orbitSpeed: currentOrbitSpeed
  };
  playerEvents.emit("audio-settings-changed", out);
  return out;
}

export async function setEq(input) {
  if (typeof input === "string") {
    currentEq = input.trim();
    currentEqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    currentEqPreset = currentEq ? "custom" : "flat";
  } else if (input && typeof input === "object") {
    if (Array.isArray(input.bands) && (input.bands.length === 10 || input.bands.length === 5)) {
      currentEqBands = normalizeEq10Bands(input.bands);
      currentEq = typeof input.filters === "string" ? input.filters.trim() : "";
      if (typeof input.preset === "string" && input.preset.trim()) {
        currentEqPreset = input.preset.trim();
      } else {
        currentEqPreset = currentEqBands.every(b => b === 0) ? "flat" : "custom";
      }
    } else if (typeof input.filters === "string") {
      currentEq = input.filters.trim();
      currentEqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
      currentEqPreset = (typeof input.preset === "string" && input.preset.trim())
        ? input.preset.trim()
        : (currentEq ? "custom" : "flat");
    } else if (typeof input.preset === "string") {
      currentEqPreset = input.preset.trim() || "flat";
      if (currentEqPreset === "flat") {
        currentEq = "";
        currentEqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
      }
    }
  } else {
    currentEq = "";
    currentEqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    currentEqPreset = "flat";
  }

  if (playerProcess && !playerProcess.killed) {
    try {
      if (!ipcClient || ipcClient.destroyed) await connectIpc(15);
      await applyAfChainSafely();
    } catch (err) {
      console.error("[eq] Failed to apply EQ:", err.message);
    }
  }

  const out = {
    eq: currentEq,
    bands: [...currentEqBands],
    preset: currentEqPreset
  };
  playerEvents.emit("audio-settings-changed", { eqBands: out.bands, eqPreset: out.preset });
  return out;
}

export async function setAbLoop({ a, b, clear } = {}) {
  if (clear === true) {
    abLoop = { a: null, b: null };
  } else {
    if (a === null) {
      abLoop.a = null;
    } else if (a !== undefined) {
      const na = Number(a);
      if (Number.isFinite(na) && na >= 0) abLoop.a = Math.round(na * 100) / 100;
    }

    if (b === null) {
      abLoop.b = null;
    } else if (b !== undefined) {
      const nb = Number(b);
      if (Number.isFinite(nb) && nb >= 0) abLoop.b = Math.round(nb * 100) / 100;
    }

    if (abLoop.a !== null && abLoop.b !== null && abLoop.b <= abLoop.a) {
      if (abLoop.b < abLoop.a) {
        const tmp = abLoop.a;
        abLoop.a = abLoop.b;
        abLoop.b = tmp;
      } else {
        abLoop.b = null;
      }
    }
  }

  if (playerProcess && !playerProcess.killed) {
    try {
      await Promise.all([
        sendMpv({ command: ["set_property", "ab-loop-a", abLoop.a !== null ? abLoop.a : "no"] }).catch(() => {}),
        sendMpv({ command: ["set_property", "ab-loop-b", abLoop.b !== null ? abLoop.b : "no"] }).catch(() => {})
      ]);
    } catch {}
  }

  return { a: abLoop.a, b: abLoop.b };
}

export async function importPlaylistUrl(rawUrl) {
  if (!YT_CMD) throw new Error("yt-dlp not found");
  if (!rawUrl || typeof rawUrl !== "string") throw new Error("Playlist URL is required");

  let parsed;
  try {
    parsed = new URL(rawUrl.trim());
  } catch {
    throw new Error("Invalid playlist URL");
  }

  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error("Playlist URL must use http or https");
  }

  if (!ALLOWED_YT_HOSTS.has(parsed.hostname.toLowerCase())) {
    throw new Error("Only YouTube playlist URLs are supported");
  }

  const data = await new Promise((resolve, reject) => {
    const chunks = [];
    const errChunks = [];
    const proc = spawn(
      YT_CMD,
      ["--flat-playlist", "-J", "--playlist-end", "100", "--no-warnings", parsed.toString()],
      { windowsHide: true, stdio: ["ignore", "pipe", "pipe"] }
    );
    proc.stdout.on("data", d => chunks.push(d));
    proc.stderr.on("data", d => errChunks.push(d));
    proc.on("error", err => reject(err));
    proc.on("close", code => {
      if (code !== 0) {
        return reject(new Error(Buffer.concat(errChunks).toString().trim() || "Failed to import YouTube playlist"));
      }
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString()));
      } catch {
        reject(new Error("Invalid JSON returned by yt-dlp"));
      }
    });
  });

  const title = data?.title || data?.playlist_title || "Imported Playlist";
  const rawEntries = Array.isArray(data?.entries) ? data.entries : (data?.id ? [data] : []);
  const tracks = [];

  for (const entry of rawEntries) {
    if (!entry || typeof entry.id !== "string" || !YT_ID_RE.test(entry.id)) continue;
    const durationSeconds = typeof entry.duration === "number" ? entry.duration : null;
    tracks.push({
      id: entry.id,
      title: entry.title || "Untitled",
      uploader: entry.uploader || entry.channel || data?.uploader || "",
      duration: formatDuration(durationSeconds, entry.duration_string || null),
      thumbnail: `https://i.ytimg.com/vi/${entry.id}/hqdefault.jpg`
    });
  }

  return { title, tracks };
}

export async function getStatus() {
  let position = null;
  let duration = lastMeta?.durationSeconds ?? null;
  let telemetry = {
    codec: null,
    bitrateKbps: null,
    sampleRateHz: null,
    buffering: false
  };

  if (playerProcess && !playerProcess.killed && (state === "playing" || state === "paused")) {
    if (!ipcClient || ipcClient.destroyed) {
      try { await connectIpc(10); } catch {}
    }
    if (ipcClient && !ipcClient.destroyed) {
      try {
        const [
          pauseResp,
          posResp,
          durResp,
          codecResp,
          bitrateResp,
          sampleRateResp,
          bufferingResp,
          idleActiveResp,
          coreIdleResp
        ] = await Promise.all([
          sendMpv({ command: ["get_property", "pause"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "time-pos"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "duration"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "audio-codec-name"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "audio-bitrate"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "audio-params/samplerate"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "paused-for-cache"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "idle-active"] }, true).catch(() => null),
          sendMpv({ command: ["get_property", "core-idle"] }, true).catch(() => null)
        ]);

        const idleActive = idleActiveResp?.data === true;
        const coreIdle = coreIdleResp?.data === true;

        if (idleActive && mpvFileLoaded && !switchingTrackGuard && state === "playing") {
          state = "idle";
          mpvFileLoaded = false;
        } else if (typeof pauseResp?.data === "boolean" && (state === "playing" || state === "paused")) {
          state = pauseResp.data ? "paused" : "playing";
        }
        if (typeof posResp?.data === "number") {
          position = posResp.data;
          mpvClock.pos = position;
          mpvClock.at = performance.now();
          mpvClock.valid = true;
        }
        if (typeof durResp?.data === "number" && durResp.data > 0) {
          duration = durResp.data;
          if (lastMeta) lastMeta.durationSeconds = duration;
        }

        const codec = typeof codecResp?.data === "string" && codecResp.data
          ? codecResp.data
          : (cachedTelemetry?.codec ?? null);
        const bitrateKbps = typeof bitrateResp?.data === "number" && bitrateResp.data > 0
          ? Math.round(bitrateResp.data / 1000)
          : (cachedTelemetry?.bitrateKbps ?? null);
        const sampleRateHz = typeof sampleRateResp?.data === "number" && sampleRateResp.data > 0
          ? sampleRateResp.data
          : (cachedTelemetry?.sampleRateHz ?? null);
        const pausedForCache = typeof bufferingResp?.data === "boolean" ? bufferingResp.data : false;
        const buffering = Boolean(
          pausedForCache ||
          (state === "playing" && (idleActive || coreIdle || position === null || !mpvFileLoaded))
        );

        telemetry = { codec, bitrateKbps, sampleRateHz, buffering };
        cachedTelemetry = telemetry;
      } catch {}
    }
  }

  if (position !== null && duration !== null) {
    position = Math.min(position, duration);
  }

  return {
    status: state,
    url: lastUrl,
    backend: playerProcess ? "mpv+yt-dlp" : null,
    meta: lastMeta,
    position,
    durationSeconds: duration,
    volume: currentVolume,
    muted: currentMuted,
    speed: currentSpeed,
    pitchCorrection: currentPitchCorrection,
    pitchSemitones: currentPitchSemitones,
    reverbMix: currentReverbMix,
    reverbDecay: currentReverbDecay,
    reverbDelay: currentReverbDelay,
    vibe: currentVibe,
    loopOne: currentLoopOne,
    loudnorm: currentLoudnorm,
    autoEqProfile: currentAutoEqProfile,
    preampDb: currentPreampDb,
    stereoBalance: currentStereoBalance,
    monoDownmix: currentMonoDownmix,
    stereoWidth: currentStereoWidth,
    haasWidener: currentHaasWidener,
    subBassBoost: currentSubBassBoost,
    vocalPresence: currentVocalPresence,
    tubeWarmth: currentTubeWarmth,
    compressorPunch: currentCompressorPunch,
    crossfeed: currentCrossfeed,
    crossfeedStrength: currentCrossfeedStrength,
    vocalReduction: currentVocalReduction,
    vocalCutStrength: currentVocalCutStrength,
    lofiCassette: currentLofiCassette,
    lofiGrit: currentLofiGrit,
    orbit8d: currentOrbit8d,
    orbitSpeed: currentOrbitSpeed,
    bpm: fftAnalyzer.estimatedBpm,
    eqBands: [...currentEqBands],
    eqPreset: currentEqPreset,
    abLoop: { ...abLoop },
    telemetry
  };
}

export async function search(query, limit = 30) {
  if (!query?.trim()) throw new Error("Search query is required");

  const safeLimit = Math.min(limit, YTSEARCH_MAX);
  const key = `${safeLimit}:${query}`;
  const cached = searchCache.get(key);
  if (cached && Date.now() - cached.t < CACHE_MS) return cached.v;

  const data = await runJson(
    ["-J", "--skip-download", "--flat-playlist", `ytsearch${safeLimit}:${query}`],
    "Unable to search via yt-dlp"
  );
  const entries = Array.isArray(data.entries) ? data.entries : [];

  const JUNK_PATTERN = /\b(reaction|reacts?|reacting|review|cover|covered|covers|compilation|mix(?:ed)?|mashup|parody|tribute|responds?|karaoke|tutorial|how to|lesson|drum|bass|guitar|piano|violin)\b/i;

  const results = entries
    .filter(Boolean)
    .map(entry => {
      const meta = normalizeMeta(entry);
      return {
        id: meta?.id,
        title: meta?.title,
        uploader: meta?.uploader,
        duration: meta?.duration,
        durationSeconds: meta?.durationSeconds,
        thumbnail: meta?.thumbnail,
        webpageUrl: meta?.webpageUrl
      };
    })
    .filter(item => {
      if (!item.id || !item.title) return false;
      const dur = item.durationSeconds;
      if (dur != null && (dur < 20 || dur > 1800)) return false;
      return true;
    })
    .sort((a, b) => {
      const aJunk = JUNK_PATTERN.test(a.title || "");
      const bJunk = JUNK_PATTERN.test(b.title || "");
      return aJunk - bJunk;
    })
    .slice(0, limit);

  searchCache.set(key, { t: Date.now(), v: results });
  return results;
}

export async function related(title, uploader, limit = 8) {
  if (!YT_CMD) throw new Error("yt-dlp not found");

  const seenTitles = new Set([title.toLowerCase()]);
  const seenUploaders = new Map();

  const cleanTitle = title.replace(/\(.*?\)|\[.*?\]|official|video|audio|lyrics|hd|4k/gi, "").trim();
  const genreKeywords = extractGenreKeywords(title);

  const queries = [];
  if (uploader) queries.push({ q: `${uploader} music`, weight: 3, type: "artist" });
  if (genreKeywords.length) queries.push({ q: genreKeywords.slice(0, 2).join(" ") + " music", weight: 2, type: "genre" });
  queries.push({ q: cleanTitle.substring(0, 40), weight: 1, type: "similar" });
  if (uploader && genreKeywords.length) queries.push({ q: `${uploader} ${genreKeywords[0]}`, weight: 2, type: "artist-genre" });

  const fetchCount = Math.min(limit + 8, YTSEARCH_MAX);
  const rawResults = await Promise.allSettled(
    queries.map(({ q }) => search(q, fetchCount))
  ).then(rs => rs.map((r, i) => ({ results: r.status === "fulfilled" ? r.value : [], weight: queries[i].weight })));

  const scored = new Map();
  for (const { results, weight } of rawResults) {
    for (const item of results) {
      if (!item.id || !item.title) continue;
      const titleKey = item.title.toLowerCase();
      if (seenTitles.has(titleKey)) continue;

      if (scored.has(item.id)) {
        scored.get(item.id).score += weight * 0.5;
      } else {
        scored.set(item.id, { item, score: weight });
      }
    }
  }

  const sorted = [...scored.values()].sort((a, b) => b.score - a.score);
  const final = [];
  for (const { item } of sorted) {
    const uploaderKey = (item.uploader || "").toLowerCase();
    const uploaderCount = seenUploaders.get(uploaderKey) || 0;
    if (uploaderCount >= 2) continue;
    const titleKey = item.title.toLowerCase();
    if (seenTitles.has(titleKey)) continue;
    seenTitles.add(titleKey);
    seenUploaders.set(uploaderKey, uploaderCount + 1);
    final.push(item);
    if (final.length >= limit) break;
  }

  return final;
}

function extractGenreKeywords(title) {
  if (!title) return [];
  const keywords = [];
  const lowerTitle = title.toLowerCase();
  const genres = [
    "rock", "pop", "jazz", "classical", "hip hop", "rap", "r&b", "rnb",
    "country", "folk", "blues", "reggae", "electronic", "edm", "house",
    "techno", "dubstep", "trap", "soul", "funk", "disco", "punk",
    "metal", "indie", "alternative", "ambient", "lofi", "lo-fi", "chill",
    "acoustic", "instrumental", "vocal", "remix", "cover", "live",
    "orchestral", "piano", "guitar", "violin", "drums", "bass",
    "ballad", "upbeat", "sad", "happy", "relaxing", "energetic",
    "dance", "synthwave", "vaporwave", "soundtrack", "ost", "anime",
    "k-pop", "kpop", "j-pop", "jpop", "latin", "spanish", "french"
  ];
  for (const genre of genres) {
    if (lowerTitle.includes(genre)) keywords.push(genre);
  }
  const yearMatch = title.match(/\b(19\d{2}|20\d{2})\b/);
  if (yearMatch) keywords.push((Math.floor(parseInt(yearMatch[1], 10) / 10) * 10) + "s");
  return keywords;
}
