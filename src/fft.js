import { spawn } from "child_process";
import fs from "fs";
import os from "os";
import path from "path";

// =============================================================================
// Resonance True 60fps Real-FFT Audio Analyzer (Zero Dependencies)
// - Decodes active track to 32kHz Stereo s16le PCM via backpressured ffmpeg
// - Runs Hann-windowed 2048-pt Radix-2 Cooley-Tukey FFT at 60Hz synced to mpv
// - Extracts true Sub, Kick, Bass, Vocal, Snare, Hi-Hat bands, 32-band log
//   spectrum, true spectral-flux beat onsets, stereo L/R RMS, and real PCM wave
// =============================================================================

const SAMPLE_RATE = 32000; // 16 kHz Nyquist — covers 20Hz sub-bass through 15.5kHz hi-hats
const CHANNELS = 2;
const BYTES_PER_FRAME = CHANNELS * 2; // s16le stereo = 4 bytes/frame
const BYTES_PER_SEC = SAMPLE_RATE * BYTES_PER_FRAME; // 128 KB/s
const FFT_SIZE = 2048; // 15.625 Hz per bin, 64ms analysis window
const HALF_FFT = FFT_SIZE / 2; // 1024 bins
const BIN_HZ = SAMPLE_RATE / FFT_SIZE; // 15.625 Hz

// Backpressure & sliding window limits (keeps RAM <= ~10 MB even on 10-hour mixes)
const LEAD_SECONDS = 40;
const KEEP_BEHIND_SECONDS = 18;
const MAX_CHUNKS = 72; // ~72 seconds * 128 KB = ~9.2 MB cap

const clamp01 = (v) => Math.max(0, Math.min(1, v));

// ── Precomputed Hann Window & Bit-Reversal / Twiddle Tables for Radix-2 FFT ─
const HANN = new Float32Array(FFT_SIZE);
for (let i = 0; i < FFT_SIZE; i++) {
  HANN[i] = 0.5 * (1 - Math.cos((2 * Math.PI * i) / (FFT_SIZE - 1)));
}

const BIT_REV = new Uint16Array(FFT_SIZE);
{
  const bits = Math.log2(FFT_SIZE);
  for (let i = 0; i < FFT_SIZE; i++) {
    let r = 0;
    let x = i;
    for (let b = 0; b < bits; b++) {
      r = (r << 1) | (x & 1);
      x >>= 1;
    }
    BIT_REV[i] = r;
  }
}

const COS_TBL = new Float32Array(HALF_FFT);
const SIN_TBL = new Float32Array(HALF_FFT);
for (let i = 0; i < HALF_FFT; i++) {
  const angle = (-2 * Math.PI * i) / FFT_SIZE;
  COS_TBL[i] = Math.cos(angle);
  SIN_TBL[i] = Math.sin(angle);
}

// Reusable scratch buffers (zero GC pressure at 60fps!)
const fftRe = new Float32Array(FFT_SIZE);
const fftIm = new Float32Array(FFT_SIZE);
const magSpec = new Float32Array(HALF_FFT);
const prevMagSpec = new Float32Array(HALF_FFT);

// In-place Radix-2 Cooley-Tukey FFT (~0.08ms in V8 for N=2048)
function computeRadix2Fft(inputMono) {
  for (let i = 0; i < FFT_SIZE; i++) {
    fftRe[BIT_REV[i]] = inputMono[i] * HANN[i];
    fftIm[BIT_REV[i]] = 0;
  }

  for (let size = 2; size <= FFT_SIZE; size <<= 1) {
    const half = size >> 1;
    const step = FFT_SIZE / size;
    for (let i = 0; i < FFT_SIZE; i += size) {
      let twIdx = 0;
      for (let j = i; j < i + half; j++) {
        const k = j + half;
        const wr = COS_TBL[twIdx];
        const wi = SIN_TBL[twIdx];
        twIdx += step;

        const tr = wr * fftRe[k] - wi * fftIm[k];
        const ti = wr * fftIm[k] + wi * fftRe[k];

        fftRe[k] = fftRe[j] - tr;
        fftIm[k] = fftIm[j] - ti;
        fftRe[j] += tr;
        fftIm[j] += ti;
      }
    }
  }

  const invScale = 2 / (FFT_SIZE * 0.5); // compensate Hann window coherent gain
  for (let i = 0; i < HALF_FFT; i++) {
    const re = fftRe[i];
    const im = fftIm[i];
    magSpec[i] = Math.sqrt(re * re + im * im) * invScale;
  }
}

// 32 logarithmic spectrum band edges (32Hz -> 15kHz) mapped to exact FFT bin ranges
const NUM_BANDS = 32;
const BAND_BINS = [];
{
  const minHz = 32;
  const maxHz = 15200;
  for (let b = 0; b < NUM_BANDS; b++) {
    const f0 = minHz * Math.pow(maxHz / minHz, b / NUM_BANDS);
    const f1 = minHz * Math.pow(maxHz / minHz, (b + 1) / NUM_BANDS);
    let bin0 = Math.max(1, Math.floor(f0 / BIN_HZ));
    let bin1 = Math.min(HALF_FFT - 1, Math.ceil(f1 / BIN_HZ));
    if (bin1 < bin0) bin1 = bin0;
    // Slight pink-noise tilt compensation so treble hi-hats remain crisp alongside booming bass
    const tilt = 1 + (b / (NUM_BANDS - 1)) * 1.65;
    BAND_BINS.push({ bin0, bin1, tilt });
  }
}

function resolveFfmpegBinary() {
  const isWin = process.platform === "win32";
  const exe = isWin ? "ffmpeg.exe" : "ffmpeg";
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

export const FFMPEG_CMD = resolveFfmpegBinary();

// ── Analyzer Class ────────────────────────────────────────────────────────
export class RealFftAnalyzer {
  constructor() {
    this.proc = null;
    this.activeUrl = null;
    this.activeHeaders = null;
    this.chunks = new Map(); // secondIndex -> Buffer (exact BYTES_PER_SEC)
    this.pendingBuf = Buffer.alloc(0);
    this.writeSec = 0;
    this.decodedUntilSec = 0;
    this.streamStartSec = 0;
    this.pausedReading = false;
    this.decodingDone = false;
    this.lastSeekRestartAt = 0;

    // Reusable analysis buffers
    this.monoWin = new Float32Array(FFT_SIZE);
    this.waveOut = new Array(64).fill(0);
    this.bandsOut = new Array(NUM_BANDS).fill(0);

    // Adaptive spectral-flux beat/onset history (45 frames = ~0.75s @ 60fps)
    this.histLen = 45;
    this.kickFluxHist = new Float32Array(this.histLen);
    this.snareFluxHist = new Float32Array(this.histLen);
    this.hatFluxHist = new Float32Array(this.histLen);
    this.histIdx = 0;
    this.histCount = 0;
    this.lastKickAt = 0;
    this.lastSnareAt = 0;
    this.lastHatAt = 0;
    this.kickPulse = 0;
    this.snarePulse = 0;
    this.hatPulse = 0;
    this.envPeak = 0.25;
    this.hasPrevSpec = false;

    // Live BPM estimator (24-slot rolling kick-onset buffer)
    this.kickTimes = [];
    this.estimatedBpm = null;
    this.bpmConfidence = 0;

    // Running 4D sonic fingerprint accumulators for current track
    this.featureFrames = 0;
    this.sumEnergy = 0;
    this.sumBrightness = 0;
    this.sumBass = 0;
  }

  isAvailable() {
    return Boolean(FFMPEG_CMD);
  }

  resetDspState() {
    this.kickFluxHist.fill(0);
    this.snareFluxHist.fill(0);
    this.hatFluxHist.fill(0);
    prevMagSpec.fill(0);
    this.histIdx = 0;
    this.histCount = 0;
    this.lastKickAt = 0;
    this.lastSnareAt = 0;
    this.lastHatAt = 0;
    this.kickPulse = 0;
    this.snarePulse = 0;
    this.hatPulse = 0;
    this.envPeak = 0.25;
    this.hasPrevSpec = false;
    this.kickTimes = [];
    this.estimatedBpm = null;
    this.bpmConfidence = 0;
    this.featureFrames = 0;
    this.sumEnergy = 0;
    this.sumBrightness = 0;
    this.sumBass = 0;
  }

  updateBpmEstimate(kickTimestampMs) {
    if (this.kickTimes.length > 0 && kickTimestampMs - this.kickTimes[this.kickTimes.length - 1] > 3500) {
      this.kickTimes = [];
    }
    this.kickTimes.push(kickTimestampMs);
    if (this.kickTimes.length > 24) {
      this.kickTimes.shift();
    }
    if (this.kickTimes.length < 4) return;

    const candidates = [];
    for (let i = 1; i < this.kickTimes.length; i++) {
      const dt = this.kickTimes[i] - this.kickTimes[i - 1];
      if (dt >= 220 && dt <= 1850) {
        let bpm = 60000 / dt;
        while (bpm < 65) bpm *= 2;
        while (bpm > 185) bpm /= 2;
        candidates.push(bpm);
      }
    }
    if (candidates.length < 3) return;

    candidates.sort((a, b) => a - b);
    const mid = Math.floor(candidates.length / 2);
    const median = candidates.length % 2 === 1
      ? candidates[mid]
      : (candidates[mid - 1] + candidates[mid]) * 0.5;

    let closeCount = 0;
    let closeSum = 0;
    for (const c of candidates) {
      if (Math.abs(c - median) <= median * 0.08) {
        closeCount++;
        closeSum += c;
      }
    }
    const avg = closeCount > 0 ? (closeSum / closeCount) : median;
    const confidence = clamp01((closeCount / candidates.length) * Math.min(1, candidates.length / 8));

    if (this.estimatedBpm === null) {
      this.estimatedBpm = Math.round(avg);
    } else if (confidence >= 0.35) {
      this.estimatedBpm = Math.round(this.estimatedBpm * 0.65 + avg * 0.35);
    }
    this.bpmConfidence = Number(confidence.toFixed(2));
  }

  getRunningFeatureSummary() {
    if (this.featureFrames < 10) return null;
    const n = this.featureFrames;
    return {
      frames: n,
      bpm: this.estimatedBpm,
      energy: Number(clamp01(this.sumEnergy / n).toFixed(3)),
      brightness: Number(clamp01(this.sumBrightness / n).toFixed(3)),
      bass: Number(clamp01(this.sumBass / n).toFixed(3))
    };
  }

  stop() {
    this.killProc();
    this.activeUrl = null;
    this.activeHeaders = null;
    this.chunks.clear();
    this.pendingBuf = Buffer.alloc(0);
    this.writeSec = 0;
    this.decodedUntilSec = 0;
    this.streamStartSec = 0;
    this.decodingDone = false;
    this.pausedReading = false;
    this.resetDspState();
  }

  killProc() {
    const p = this.proc;
    this.proc = null;
    if (p && !p.killed) {
      try { p.stdout?.destroy(); } catch {}
      try { p.kill("SIGKILL"); } catch {}
    }
  }

  start(streamUrl, httpHeaders = null, startSec = 0) {
    const isHttp = typeof streamUrl === "string" && /^https?:\/\//i.test(streamUrl);
    const isLocalFile = typeof streamUrl === "string" && !isHttp && fs.existsSync(streamUrl);
    if (!FFMPEG_CMD || !streamUrl || (!isHttp && !isLocalFile)) {
      this.stop();
      return false;
    }

    this.killProc();
    this.activeUrl = streamUrl;
    this.activeHeaders = isLocalFile ? null : httpHeaders;
    this.chunks.clear();
    this.pendingBuf = Buffer.alloc(0);
    const sec0 = Math.max(0, Math.floor(startSec));
    this.streamStartSec = sec0;
    this.writeSec = sec0;
    this.decodedUntilSec = sec0;
    this.decodingDone = false;
    this.pausedReading = false;
    if (sec0 === 0) this.resetDspState();

    const args = ["-hide_banner", "-loglevel", "error", "-nostdin"];

    if (!isLocalFile) {
      // Pass matching CDN headers so YouTube streams never return 403
      if (httpHeaders && typeof httpHeaders === "object") {
        const ua = httpHeaders["User-Agent"] || httpHeaders["user-agent"];
        if (ua) args.push("-user_agent", ua);
        const ref = httpHeaders["Referer"] || httpHeaders["referer"];
        if (ref) args.push("-headers", `Referer: ${ref}\r\n`);
      }

      args.push("-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "3");
    }
    if (sec0 > 0) {
      args.push("-ss", String(sec0));
    }
    args.push(
      "-i", streamUrl,
      "-vn", "-sn", "-dn",
      "-ac", String(CHANNELS),
      "-ar", String(SAMPLE_RATE),
      "-f", "s16le",
      "pipe:1"
    );

    try {
      const proc = spawn(FFMPEG_CMD, args, {
        windowsHide: true,
        stdio: ["ignore", "pipe", "pipe"]
      });
      this.proc = proc;

      proc.stdout.on("data", (chunk) => {
        if (this.proc !== proc) return;
        this.ingestPcm(chunk);
      });

      proc.stderr.on("data", () => {});

      proc.on("close", () => {
        if (this.proc === proc) {
          this.proc = null;
          this.decodingDone = true;
          // Flush final partial second padded with silence so track tail stays readable
          if (this.pendingBuf.length > 0) {
            const padded = Buffer.alloc(BYTES_PER_SEC);
            this.pendingBuf.copy(padded, 0, 0, Math.min(this.pendingBuf.length, BYTES_PER_SEC));
            this.chunks.set(this.writeSec, padded);
            this.writeSec++;
            this.decodedUntilSec = this.writeSec;
            this.pendingBuf = Buffer.alloc(0);
          }
        }
      });

      proc.on("error", () => {
        if (this.proc === proc) {
          this.proc = null;
          this.decodingDone = true;
        }
      });

      return true;
    } catch {
      return false;
    }
  }

  ingestPcm(chunk) {
    this.pendingBuf = this.pendingBuf.length ? Buffer.concat([this.pendingBuf, chunk]) : chunk;
    while (this.pendingBuf.length >= BYTES_PER_SEC) {
      const slice = Buffer.allocUnsafe(BYTES_PER_SEC);
      this.pendingBuf.copy(slice, 0, 0, BYTES_PER_SEC);
      this.pendingBuf = this.pendingBuf.subarray(BYTES_PER_SEC);
      this.chunks.set(this.writeSec, slice);
      this.writeSec++;
      this.decodedUntilSec = this.writeSec;
    }
    // Pause ffmpeg stdout if we're far ahead of playback (bounded RAM)
    if (this.chunks.size >= MAX_CHUNKS && this.proc && !this.pausedReading) {
      this.pausedReading = true;
      try { this.proc.stdout.pause(); } catch {}
    }
  }

  maintainWindow(posSec) {
    const curSec = Math.floor(Math.max(0, posSec));

    // Evict stale chunks older than KEEP_BEHIND_SECONDS to keep RAM tight
    const minKeep = curSec - KEEP_BEHIND_SECONDS;
    if (this.chunks.size > 24) {
      for (const secKey of this.chunks.keys()) {
        if (secKey < minKeep) this.chunks.delete(secKey);
      }
    }

    // Resume ffmpeg decoding when playback approaches buffered frontier
    if (this.proc && this.pausedReading && this.decodedUntilSec < curSec + LEAD_SECONDS && this.chunks.size < MAX_CHUNKS) {
      this.pausedReading = false;
      try { this.proc.stdout.resume(); } catch {}
    }

    // Handle seek outside buffered PCM window
    const now = Date.now();
    const hasCurrent = this.chunks.has(curSec);
    const farBehind = curSec < this.streamStartSec - 1;
    const farAhead = curSec > this.decodedUntilSec + 6;
    if (!hasCurrent && (farBehind || farAhead) && this.activeUrl && now - this.lastSeekRestartAt > 900) {
      this.lastSeekRestartAt = now;
      this.start(this.activeUrl, this.activeHeaders, curSec);
    }
  }

  // Read FFT_SIZE stereo frames starting at samplePos, writing mono mix into this.monoWin
  // and returning { ok, rmsL, rmsR, peakL, peakR }
  readWindow(posSec) {
    if (!Number.isFinite(posSec) || posSec < 0) return null;
    this.maintainWindow(posSec);

    const startSample = Math.max(0, Math.floor(posSec * SAMPLE_RATE) - (FFT_SIZE >> 1));
    let sumSqL = 0;
    let sumSqR = 0;
    let peakL = 0;
    let peakR = 0;

    let secIdx = Math.floor(startSample / SAMPLE_RATE);
    let offsetInSec = startSample - secIdx * SAMPLE_RATE;
    let buf = this.chunks.get(secIdx);
    if (!buf) return null;

    const inv16 = 1 / 32768;
    for (let i = 0; i < FFT_SIZE; i++) {
      if (offsetInSec >= SAMPLE_RATE) {
        secIdx++;
        offsetInSec = 0;
        buf = this.chunks.get(secIdx);
        if (!buf) {
          // Fill tail gracefully if at exact end of buffer
          this.monoWin[i] = 0;
          continue;
        }
      }
      const byteOff = offsetInSec * BYTES_PER_FRAME;
      const l = buf.readInt16LE(byteOff) * inv16;
      const r = buf.readInt16LE(byteOff + 2) * inv16;
      const m = (l + r) * 0.5;
      this.monoWin[i] = m;

      sumSqL += l * l;
      sumSqR += r * r;
      const al = Math.abs(l);
      const ar = Math.abs(r);
      if (al > peakL) peakL = al;
      if (ar > peakR) peakR = ar;
      offsetInSec++;
    }

    const rmsL = Math.sqrt(sumSqL / FFT_SIZE);
    const rmsR = Math.sqrt(sumSqR / FFT_SIZE);
    return { rmsL, rmsR, peakL, peakR };
  }

  // Compute one real 60fps FFT telemetry frame at exact playback timestamp `posSec`
  analyzeAt(posSec) {
    const stats = this.readWindow(posSec);
    if (!stats) return null;

    const rawRms = Math.sqrt(0.5 * (stats.rmsL * stats.rmsL + stats.rmsR * stats.rmsR));
    const rawPeak = Math.max(stats.peakL, stats.peakR);

    if (rawRms < 0.0012 && rawPeak < 0.004) {
      prevMagSpec.fill(0);
      this.hasPrevSpec = true;
      this.kickFluxHist[this.histIdx] = 0;
      this.snareFluxHist[this.histIdx] = 0;
      this.hatFluxHist[this.histIdx] = 0;
      this.histIdx = (this.histIdx + 1) % this.histLen;
      if (this.histCount < this.histLen) this.histCount++;
      this.kickPulse *= 0.78;
      this.snarePulse *= 0.78;
      this.hatPulse *= 0.78;
      return {
        fft: true,
        rms: 0, peak: 0, rmsL: 0, rmsR: 0, peakL: 0, peakR: 0,
        flux: 0, low: 0, mid: 0, high: 0,
        sub: 0, bass: 0, lowMid: 0, vocal: 0, highMid: 0, treble: 0, hihat: 0,
        beat: 0, kick: 0, snare: 0, centroid: 0,
        bpm: this.estimatedBpm,
        bpmConfidence: this.bpmConfidence,
        bands: new Array(NUM_BANDS).fill(0),
        wave: new Array(64).fill(0)
      };
    }

    // Run real 2048-point Radix-2 FFT on the actual PCM audio frame
    computeRadix2Fft(this.monoWin);

    // Adaptive auto-gain so quiet intros & loud choruses both animate with full musical contrast
    this.envPeak = Math.max(0.14, this.envPeak * 0.996, rawRms * 1.45);
    const gain = Math.min(2.6, 0.42 / this.envPeak);

    // Helper: RMS energy across a real FFT frequency range [minHz, maxHz]
    const bandEnergy = (hz0, hz1, boost = 1) => {
      const b0 = Math.max(1, Math.floor(hz0 / BIN_HZ));
      const b1 = Math.min(HALF_FFT - 1, Math.ceil(hz1 / BIN_HZ));
      let sumSq = 0;
      let peakBin = 0;
      const count = Math.max(1, b1 - b0 + 1);
      for (let k = b0; k <= b1; k++) {
        const m = magSpec[k];
        sumSq += m * m;
        if (m > peakBin) peakBin = m;
      }
      const e = Math.sqrt(sumSq / count) * 0.65 + peakBin * 0.35;
      // Perceptual compression (dB-like curve)
      return clamp01(Math.pow(e * gain * boost, 0.62));
    };

    // True acoustic frequency zones from real FFT bins
    const sub = bandEnergy(22, 65, 2.2);         // 808 sub-bass
    const kickZone = bandEnergy(65, 140, 2.4);   // Kick drum thump
    const bass = bandEnergy(140, 280, 2.5);      // Bass guitar / synth bass
    const lowMid = bandEnergy(280, 620, 2.8);    // Body / snare warmth
    const vocal = bandEnergy(620, 2800, 3.4);    // Lead vocals / melody formants
    const highMid = bandEnergy(2800, 6000, 4.4); // Snare crack / guitar presence
    const hihat = bandEnergy(6000, 15200, 6.2);  // Hi-hats / cymbals / air

    // True Half-Wave Rectified Spectral Flux per percussive frequency band!
    const fluxRange = (hz0, hz1) => {
      if (!this.hasPrevSpec) return 0;
      const b0 = Math.max(1, Math.floor(hz0 / BIN_HZ));
      const b1 = Math.min(HALF_FFT - 1, Math.ceil(hz1 / BIN_HZ));
      let f = 0;
      for (let k = b0; k <= b1; k++) {
        const diff = magSpec[k] - prevMagSpec[k];
        if (diff > 0) f += diff;
      }
      return f / Math.max(1, b1 - b0 + 1);
    };

    const rawKickFlux = fluxRange(35, 145);
    const rawSnareFlux = fluxRange(1600, 5800);
    const rawHatFlux = fluxRange(6200, 15000);

    // Copy current spectrum to prevMagSpec for next 16.6ms frame
    prevMagSpec.set(magSpec);
    this.hasPrevSpec = true;

    // Adaptive local mean + std-dev thresholding (true onset detection!)
    const detectOnset = (hist, val, mult, floorVal) => {
      const n = this.histCount;
      if (n < 8) return 0;
      let sum = 0;
      for (let i = 0; i < n; i++) sum += hist[i];
      const mean = sum / n;
      let varSum = 0;
      for (let i = 0; i < n; i++) {
        const d = hist[i] - mean;
        varSum += d * d;
      }
      const std = Math.sqrt(varSum / n);
      const thresh = mean + std * mult + floorVal;
      if (val > thresh) {
        return clamp01(0.42 + ((val - thresh) / (mean + std + 0.005)) * 0.65);
      }
      return 0;
    };

    const now = Date.now();
    const kickHit = (now - this.lastKickAt >= 145 && kickZone > 0.22)
      ? detectOnset(this.kickFluxHist, rawKickFlux, 1.35, 0.0025)
      : 0;
    if (kickHit > 0) {
      this.lastKickAt = now;
      this.kickPulse = Math.max(this.kickPulse, kickHit);
      this.updateBpmEstimate(now);
    } else {
      this.kickPulse *= 0.84;
    }

    const snareHit = (now - this.lastSnareAt >= 115 && highMid > 0.16)
      ? detectOnset(this.snareFluxHist, rawSnareFlux, 1.45, 0.0009)
      : 0;
    if (snareHit > 0) {
      this.lastSnareAt = now;
      this.snarePulse = Math.max(this.snarePulse, snareHit);
    } else {
      this.snarePulse *= 0.82;
    }

    const hatHit = (now - this.lastHatAt >= 75 && hihat > 0.12)
      ? detectOnset(this.hatFluxHist, rawHatFlux, 1.4, 0.00045)
      : 0;
    if (hatHit > 0) {
      this.lastHatAt = now;
      this.hatPulse = Math.max(this.hatPulse, hatHit);
    } else {
      this.hatPulse *= 0.80;
    }

    // Update circular onset history
    this.kickFluxHist[this.histIdx] = rawKickFlux;
    this.snareFluxHist[this.histIdx] = rawSnareFlux;
    this.hatFluxHist[this.histIdx] = rawHatFlux;
    this.histIdx = (this.histIdx + 1) % this.histLen;
    if (this.histCount < this.histLen) this.histCount++;

    // True 32-band logarithmic FFT spectrum
    let centNum = 0;
    let centDen = 0;
    for (let k = 1; k < HALF_FFT; k++) {
      centNum += k * BIN_HZ * magSpec[k];
      centDen += magSpec[k];
    }
    const centroid = centDen > 1e-6 ? Math.round(centNum / centDen) : 0;

    for (let b = 0; b < NUM_BANDS; b++) {
      const { bin0, bin1, tilt } = BAND_BINS[b];
      let sumSq = 0;
      let maxB = 0;
      const count = bin1 - bin0 + 1;
      for (let k = bin0; k <= bin1; k++) {
        const m = magSpec[k];
        sumSq += m * m;
        if (m > maxB) maxB = m;
      }
      const val = (Math.sqrt(sumSq / count) * 0.58 + maxB * 0.42) * gain * 2.55 * tilt;
      this.bandsOut[b] = Number(clamp01(Math.pow(val, 0.60)).toFixed(3));
    }

    // Zero-crossing stabilized 64-sample real PCM oscilloscope waveform!
    // Search center region for rising zero-crossing so the scope locks rock-steady
    let trig = 256;
    for (let i = 256; i < FFT_SIZE - 520; i++) {
      if (this.monoWin[i - 1] <= 0 && this.monoWin[i] > 0) {
        trig = i;
        break;
      }
    }
    const waveStride = 6; // 64 * 6 = 384 samples (~12ms crisp CRT window)
    const waveScale = Math.min(2.4, 0.85 / Math.max(0.18, rawPeak));
    for (let i = 0; i < 64; i++) {
      const s = this.monoWin[trig + i * waveStride] * waveScale;
      this.waveOut[i] = Number(Math.max(-1, Math.min(1, s)).toFixed(3));
    }

    const rms = clamp01(Math.pow(rawRms * gain * 1.4, 0.72));
    const peak = clamp01(Math.pow(rawPeak * Math.min(1.8, gain), 0.75));
    const rmsL = clamp01(Math.pow(stats.rmsL * gain * 1.4, 0.72));
    const rmsR = clamp01(Math.pow(stats.rmsR * gain * 1.4, 0.72));
    const peakL = clamp01(Math.pow(stats.peakL * Math.min(1.8, gain), 0.75));
    const peakR = clamp01(Math.pow(stats.peakR * Math.min(1.8, gain), 0.75));
    const kick = clamp01(this.kickPulse);
    const snare = clamp01(this.snarePulse);
    const beat = clamp01(Math.max(kick, snare * 0.65));
    const low = clamp01(Math.max(sub * 0.5 + kickZone * 0.5, bass * 0.85) + kick * 0.22);
    const bassOut = clamp01(Math.max(kickZone, bass) + kick * 0.22);

    // Accumulate running 4D sonic fingerprint for the active track
    this.featureFrames++;
    this.sumEnergy += rms;
    this.sumBrightness += clamp01((centroid - 300) / 4500);
    this.sumBass += bassOut;

    return {
      fft: true,
      rms: Number(rms.toFixed(3)),
      peak: Number(peak.toFixed(3)),
      rmsL: Number(rmsL.toFixed(3)),
      rmsR: Number(rmsR.toFixed(3)),
      peakL: Number(peakL.toFixed(3)),
      peakR: Number(peakR.toFixed(3)),
      flux: Number(clamp01((rawKickFlux + rawSnareFlux * 2 + rawHatFlux * 3) * 18).toFixed(3)),
      low: Number(low.toFixed(3)),
      mid: Number(vocal.toFixed(3)),
      high: Number(clamp01(Math.max(highMid * 0.6 + hihat * 0.5, hihat) + this.hatPulse * 0.25).toFixed(3)),
      sub: Number(sub.toFixed(3)),
      bass: Number(bassOut.toFixed(3)),
      lowMid: Number(lowMid.toFixed(3)),
      vocal: Number(vocal.toFixed(3)),
      highMid: Number(highMid.toFixed(3)),
      treble: Number(hihat.toFixed(3)),
      hihat: Number(clamp01(hihat + this.hatPulse * 0.30).toFixed(3)),
      beat: Number(beat.toFixed(3)),
      kick: Number(kick.toFixed(3)),
      snare: Number(snare.toFixed(3)),
      centroid,
      bpm: this.estimatedBpm,
      bpmConfidence: this.bpmConfidence,
      bands: this.bandsOut.slice(),
      wave: this.waveOut.slice()
    };
  }
}
