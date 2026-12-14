import { GoogleGenerativeAI } from "@google/generative-ai";
import fs from "fs";
import path from "path";
import { fileURLToPath } from "url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const HISTORY_PATH = path.join(__dirname, "..", "listening-history.json");
const ENV_PATH = path.join(__dirname, "..", ".env");
const MAX_HISTORY = 500;
export const AI_MODEL = "gemini-2.5-flash";

/* ---- Listening history ---- */

let history = [];
try {
  const loaded = JSON.parse(fs.readFileSync(HISTORY_PATH, "utf8"));
  history = Array.isArray(loaded) ? loaded : [];
} catch {
  /* fresh start — file doesn't exist yet */
}

/**
 * Derive a stable thumbnail URL directly from the YouTube video ID
 * using YouTube's standard thumbnail format which never expires.
 */
function stableThumbnail(id, fallbackUrl) {
  if (id && /^[A-Za-z0-9_-]{11}$/.test(id)) {
    return `https://i.ytimg.com/vi/${id}/mqdefault.jpg`;
  }
  return fallbackUrl || "";
}

export function recordPlay(meta) {
  if (!meta?.title) return false;
  // Avoid accidental double-click duplicates within 20s, while still counting genuine replays!
  const now = Date.now();
  if (
    history[0] &&
    ((history[0].id && meta.id && history[0].id === meta.id) ||
      history[0].title.toLowerCase() === meta.title.toLowerCase()) &&
    now - (Number(history[0].ts) || 0) < 20000
  ) {
    return false;
  }
  const dur = Number(meta.durationSeconds);
  history.unshift({
    title: meta.title,
    uploader: meta.uploader || "",
    id: meta.id || "",
    thumbnail: stableThumbnail(meta.id, meta.thumbnail),
    durationSeconds: Number.isFinite(dur) && dur > 0 ? Math.round(dur) : null,
    ts: now
  });
  if (history.length > MAX_HISTORY) history.length = MAX_HISTORY;
  fs.writeFile(HISTORY_PATH, JSON.stringify(history, null, 2), () => {});
  return true;
}

export function getHistory(limit = 20) {
  return history.slice(0, limit).map(item => ({
    ...item,
    thumbnail: stableThumbnail(item.id, item.thumbnail)
  }));
}

function localDateKey(ts) {
  const d = new Date(ts);
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

export function getInsights(range = "all") {
  const normRange = range === "7d" || range === "30d" ? range : "all";
  const now = Date.now();
  const cutoff = normRange === "7d"
    ? now - 7 * 86400000
    : normRange === "30d"
      ? now - 30 * 86400000
      : 0;

  const filtered = cutoff > 0
    ? history.filter(item => item && item.title && (Number(item.ts) || 0) >= cutoff)
    : history.filter(item => item && item.title);

  const totalPlays = filtered.length;
  const hourlyDistribution = new Array(24).fill(0);
  const weekdayDistribution = new Array(7).fill(0); // 0=Sun..6=Sat
  const dayCounts = new Map();
  const trackMap = new Map();
  const artistMap = new Map();
  let unknownArtistPlays = 0;
  let totalSeconds = 0;

  for (const item of filtered) {
    const ts = typeof item.ts === "number" && Number.isFinite(item.ts) ? item.ts : 0;
    const dur = Number(item.durationSeconds);
    totalSeconds += (Number.isFinite(dur) && dur > 0) ? dur : 210; // ~3.5m fallback for legacy entries

    if (ts > 0) {
      const dt = new Date(ts);
      const hour = dt.getHours();
      if (hour >= 0 && hour < 24) hourlyDistribution[hour]++;
      weekdayDistribution[dt.getDay()]++;
      const dk = localDateKey(ts);
      dayCounts.set(dk, (dayCounts.get(dk) || 0) + 1);
    }

    const trackKey = (item.id && item.id.trim()) || item.title.trim().toLowerCase();
    const existingTrack = trackMap.get(trackKey);
    const thumb = stableThumbnail(item.id, item.thumbnail);
    if (existingTrack) {
      existingTrack.count++;
      if (ts > existingTrack.lastPlayed) existingTrack.lastPlayed = ts;
      if (!existingTrack.thumbnail && thumb) existingTrack.thumbnail = thumb;
      if (!existingTrack.uploader && item.uploader) existingTrack.uploader = item.uploader;
      if (!existingTrack.durationSeconds && Number.isFinite(dur) && dur > 0) existingTrack.durationSeconds = dur;
    } else {
      trackMap.set(trackKey, {
        id: item.id || "",
        title: item.title,
        uploader: item.uploader || "",
        thumbnail: thumb,
        durationSeconds: Number.isFinite(dur) && dur > 0 ? dur : null,
        count: 1,
        lastPlayed: ts
      });
    }

    const rawArtist = (item.uploader || "").trim().replace(/\s*-\s*Topic$/i, "");
    const isUnknown = !rawArtist || /^unknown(\s+artist)?$/i.test(rawArtist);
    if (isUnknown) {
      unknownArtistPlays++;
    } else {
      const artistKey = rawArtist.toLowerCase();
      const existingArtist = artistMap.get(artistKey);
      if (existingArtist) {
        existingArtist.count++;
      } else {
        artistMap.set(artistKey, { artist: rawArtist, count: 1 });
      }
    }
  }

  // Last 14 calendar days daily trend (always anchored to today so live plays light up today's bar!)
  const dailyActivity = [];
  const monthShort = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
  for (let offset = 13; offset >= 0; offset--) {
    const d = new Date(now - offset * 86400000);
    const dk = localDateKey(d.getTime());
    dailyActivity.push({
      date: dk,
      label: offset === 0 ? "Today" : `${monthShort[d.getMonth()]} ${d.getDate()}`,
      count: dayCounts.get(dk) || 0
    });
  }

  // Compute current & longest active listening streak (from full history dates)
  const allDaysSet = new Set();
  for (const item of history) {
    if (item && typeof item.ts === "number" && item.ts > 0) allDaysSet.add(localDateKey(item.ts));
  }
  const sortedDays = [...allDaysSet].sort();
  let longestStreakDays = 0;
  let run = 0;
  let prevDayMs = null;
  for (const dk of sortedDays) {
    const ms = new Date(`${dk}T00:00:00`).getTime();
    if (prevDayMs !== null && Math.round((ms - prevDayMs) / 86400000) === 1) {
      run++;
    } else {
      run = 1;
    }
    if (run > longestStreakDays) longestStreakDays = run;
    prevDayMs = ms;
  }
  let currentStreakDays = 0;
  const todayKey = localDateKey(now);
  const yesterdayKey = localDateKey(now - 86400000);
  let cursorOffset = allDaysSet.has(todayKey) ? 0 : (allDaysSet.has(yesterdayKey) ? 1 : -1);
  if (cursorOffset >= 0) {
    while (allDaysSet.has(localDateKey(now - cursorOffset * 86400000))) {
      currentStreakDays++;
      cursorOffset++;
    }
  }

  const sortByCountThenRecent = (a, b) => (b.count - a.count) || (b.lastPlayed - a.lastPlayed);
  const allTracks = [...trackMap.values()].sort(sortByCountThenRecent).map(t => ({
    ...t,
    sharePct: totalPlays > 0 ? Math.round((t.count / totalPlays) * 100) : 0
  }));
  const topTracks = allTracks.slice(0, 10);
  const onRepeat = allTracks.filter(t => t.count >= 2).slice(0, 8);

  const artistEntries = [...artistMap.values()].sort((a, b) => b.count - a.count);
  if (artistEntries.length === 0 && unknownArtistPlays > 0) {
    artistEntries.push({ artist: "Unknown", count: unknownArtistPlays });
  }
  const topArtists = artistEntries.slice(0, 8).map(a => ({
    ...a,
    sharePct: totalPlays > 0 ? Math.round((a.count / totalPlays) * 100) : 0
  }));

  let peakHour = null;
  if (totalPlays > 0) {
    let bestHour = 0;
    let bestCount = -1;
    for (let h = 0; h < 24; h++) {
      if (hourlyDistribution[h] > bestCount) {
        bestCount = hourlyDistribution[h];
        bestHour = h;
      }
    }
    peakHour = bestCount > 0 ? bestHour : null;
  }

  const dayNames = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
  let peakDay = null;
  if (totalPlays > 0) {
    let bestD = 0;
    let bestDC = -1;
    for (let i = 0; i < 7; i++) {
      if (weekdayDistribution[i] > bestDC) {
        bestDC = weekdayDistribution[i];
        bestD = i;
      }
    }
    peakDay = bestDC > 0 ? dayNames[bestD] : null;
  }

  const uniqueTracks = trackMap.size;
  const uniqueArtists = artistMap.size;
  const discoveryRate = totalPlays > 0 ? Math.round((uniqueTracks / totalPlays) * 100) : 0;
  const totalMinutes = Math.round(totalSeconds / 60);
  const activeDaysInRange = dayCounts.size;
  const avgPlaysPerDay = activeDaysInRange > 0 ? Math.round((totalPlays / activeDaysInRange) * 10) / 10 : 0;

  // Dynamic listening persona
  let timeVibe = "ALL-DAY LISTENER";
  if (peakHour !== null) {
    if (peakHour >= 22 || peakHour < 4) timeVibe = "NIGHT OWL";
    else if (peakHour >= 4 && peakHour < 11) timeVibe = "MORNING RITUAL";
    else if (peakHour >= 11 && peakHour < 17) timeVibe = "DAYTIME FOCUS";
    else timeVibe = "EVENING SESSIONS";
  }
  const styleVibe = totalPlays === 0
    ? "STANDBY"
    : discoveryRate >= 72
      ? "CRATE DIGGER"
      : discoveryRate <= 42
        ? "LOYAL REPEATER"
        : "BALANCED CURATOR";

  return {
    range: normRange,
    updatedAt: now,
    totalPlays,
    totalMinutes,
    uniqueTracks,
    uniqueArtists,
    discoveryRate,
    avgPlaysPerDay,
    currentStreakDays,
    longestStreakDays,
    topTracks,
    topArtists,
    hourlyDistribution,
    weekdayDistribution,
    dailyActivity,
    peakHour,
    peakDay,
    persona: `${timeVibe} · ${styleVibe}`,
    onRepeat
  };
}

/* ---- Gemini AI chat ---- */

let genModel = null;

function maskApiKey(key) {
  if (!key || typeof key !== "string") return null;
  const trimmed = key.trim();
  if (!trimmed) return null;
  if (trimmed.length <= 8) return "••••" + trimmed.slice(-2);
  return `${trimmed.slice(0, 4)}•••••••${trimmed.slice(-4)}`;
}

export function getApiKeyStatus() {
  const key = (process.env.GEMINI_API_KEY || "").trim();
  return {
    configured: Boolean(key),
    maskedKey: maskApiKey(key),
    model: AI_MODEL
  };
}

export function setApiKey(rawKey) {
  if (rawKey !== undefined && typeof rawKey !== "string") {
    throw new Error("apiKey must be a string");
  }
  const cleanKey = (rawKey || "").replace(/[\r\n]/g, "").trim();

  // Hot-update in-memory env & reset cached Gemini client (zero restart needed)
  if (cleanKey) {
    process.env.GEMINI_API_KEY = cleanKey;
  } else {
    delete process.env.GEMINI_API_KEY;
  }
  genModel = null;

  // Persist safely to .env preserving all other keys (e.g. PORT)
  let lines = [];
  if (fs.existsSync(ENV_PATH)) {
    lines = fs.readFileSync(ENV_PATH, "utf8").split(/\r?\n/);
  }
  let replaced = false;
  const nextLines = [];
  for (const line of lines) {
    if (/^\s*GEMINI_API_KEY\s*=/.test(line)) {
      if (cleanKey && !replaced) {
        nextLines.push(`GEMINI_API_KEY=${cleanKey}`);
        replaced = true;
      }
      // If clearing key, omit the line cleanly
    } else {
      nextLines.push(line);
    }
  }
  if (cleanKey && !replaced) {
    // Trim trailing blank lines before appending
    while (nextLines.length > 0 && nextLines[nextLines.length - 1] === "") nextLines.pop();
    nextLines.push(`GEMINI_API_KEY=${cleanKey}`);
  }
  const content = nextLines.join("\n").replace(/\n*$/, "") + (nextLines.length ? "\n" : "");
  fs.writeFileSync(ENV_PATH, content, "utf8");

  return getApiKeyStatus();
}

function getModel() {
  if (genModel) return genModel;
  const key = (process.env.GEMINI_API_KEY || "").trim();
  if (!key) throw new Error("GEMINI_API_KEY not set. Click API Key in AI Curator to add your key.");
  const genAI = new GoogleGenerativeAI(key);
  genModel = genAI.getGenerativeModel({ model: AI_MODEL });
  return genModel;
}

const SYSTEM_PROMPT = `You are Resonance AI, an expert music curator and recommendation assistant. Suggest real SONGS (music tracks) tailored to the user's request, mood, current track, conversation context, and listening history.
Respond with ONLY valid JSON with NO markdown, NO backticks, NO extra text. Use this exact format:
{"message":"short friendly curator reply","suggestions":[{"query":"Artist - Song Title","reason":"brief reason"}]}
Include 3 to 10 suggestions: use 3-5 for quick or specific requests, and 6-10 when the user asks for a playlist, mix, session, or full set.
Each suggestion MUST be a real music track (song), NOT a podcast, interview, movie, TV show, or general video.
Be specific with artist name + song title so it resolves accurately on YouTube Music. Avoid repeating tracks already recommended in the recent conversation unless requested.
If unrelated to music, redirect politely with a few relevant vibe picks or an empty suggestions array.
CRITICAL: Your entire response must be valid JSON. Do not include any text before or after the JSON object.`;

function cleanJsonResponse(text) {
  let cleaned = text.trim();
  const jsonMatch = cleaned.match(/```(?:json)?\s*([\s\S]*?)```/);
  if (jsonMatch) cleaned = jsonMatch[1].trim();
  const jsonStart = cleaned.indexOf("{");
  const jsonEnd = cleaned.lastIndexOf("}");
  if (jsonStart !== -1 && jsonEnd !== -1) cleaned = cleaned.substring(jsonStart, jsonEnd + 1);
  return cleaned;
}

function validateResponse(parsed) {
  if (!parsed || typeof parsed !== "object") return false;
  if (!parsed.message || typeof parsed.message !== "string") return false;
  if (!Array.isArray(parsed.suggestions)) return false;
  for (const s of parsed.suggestions) {
    if (!s || !s.query || typeof s.query !== "string") return false;
  }
  return true;
}

export async function chat(userMessage, recentHistory = [], conversation = [], currentTrack = null) {
  const model = getModel();

  const sections = [SYSTEM_PROMPT];

  if (currentTrack && currentTrack.title) {
    const artistPart = currentTrack.uploader ? ` by ${currentTrack.uploader}` : "";
    sections.push(`\nCurrently Playing:\n"${currentTrack.title}"${artistPart}`);
  }

  if (Array.isArray(recentHistory) && recentHistory.length > 0) {
    const historyLines = recentHistory
      .slice(0, 10)
      .map((h, i) => `${i + 1}. "${h.title}"${h.uploader ? ` by ${h.uploader}` : ""}`)
      .join("\n");
    sections.push(`\nRecent Listening History:\n${historyLines}`);
  }

  if (Array.isArray(conversation) && conversation.length > 0) {
    const turns = conversation
      .slice(-6)
      .map(t => {
        const txt = typeof t?.text === "string"
          ? t.text
          : (typeof t?.content === "string" ? t.content : "");
        if (!txt.trim()) return null;
        const speaker = t.role === "model" || t.role === "assistant" ? "Assistant" : "User";
        return `${speaker}: ${txt.trim()}`;
      })
      .filter(Boolean);
    if (turns.length > 0) {
      sections.push(`\nConversation History:\n${turns.join("\n")}`);
    }
  }

  sections.push(`\nUser: ${userMessage}`);
  const prompt = sections.join("\n");

  const MAX_ATTEMPTS = 3;
  let lastErr;

  for (let attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
    try {
      const result = await model.generateContent(prompt);
      const text = result.response.text();
      const cleaned = cleanJsonResponse(text);

      let parsed;
      try {
        parsed = JSON.parse(cleaned);
      } catch (parseErr) {
        console.error(`[ai] JSON parse error (attempt ${attempt + 1}):`, parseErr.message);
        throw new Error("AI returned invalid JSON format");
      }

      if (!validateResponse(parsed)) throw new Error("AI response missing required fields");

      return {
        message: parsed.message.trim(),
        suggestions: parsed.suggestions.slice(0, 10).map(s => ({
          query: String(s.query).trim(),
          reason: typeof s.reason === "string" ? s.reason.trim() : ""
        }))
      };
    } catch (err) {
      lastErr = err;
      console.error(`[ai] chat attempt ${attempt + 1}/${MAX_ATTEMPTS} failed:`, err.message);

      const isRateLimit = err.message?.includes("429") || err.message?.includes("quota");
      const isJsonErr = err.message?.includes("JSON") || err.message?.includes("required fields");

      if (attempt < MAX_ATTEMPTS - 1) {
        if (isRateLimit) {
          const wait = 2000 * Math.pow(2, attempt);
          console.error(`[ai] rate limited, waiting ${wait}ms before retry`);
          await new Promise(r => setTimeout(r, wait));
        } else if (isJsonErr) {
          if (attempt > 0) break;
          await new Promise(r => setTimeout(r, 500));
        } else {
          break;
        }
      }
    }
  }

  const msg = lastErr?.message || "";
  if (msg.includes("429") || msg.includes("quota")) {
    throw new Error("Gemini API quota exceeded — try again later or enable billing at https://ai.google.dev");
  }
  if (msg.includes("JSON") || msg.includes("required fields")) {
    throw new Error("AI generated an invalid response. Please try rephrasing your request.");
  }
  if (msg.includes("GEMINI_API_KEY")) throw lastErr;
  throw new Error("Failed to get AI response. Please try again.");
}
