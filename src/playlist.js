import fs from "fs";
import path from "path";
import { fileURLToPath } from "url";
import crypto from "crypto";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PLAYLISTS_PATH = path.join(__dirname, "..", "playlists.json");
const FAVORITES_PATH = path.join(__dirname, "..", "favorites.json");
const YT_ID_RE = /^[A-Za-z0-9_-]{11}$/;

/**
 * Derive a stable, non-expiring thumbnail URL from a YouTube video ID.
 * CDN URLs with query params (sqp=, rs=) expire after a few hours.
 * The standard i.ytimg.com/vi/{id}/mqdefault.jpg never expires.
 */
function stableThumbnail(id, fallbackUrl) {
  if (id && YT_ID_RE.test(id)) {
    return `https://i.ytimg.com/vi/${id}/mqdefault.jpg`;
  }
  return fallbackUrl || null;
}

function writeJsonAtomic(filePath, data) {
  const payload = JSON.stringify(data, null, 2);
  const tmpPath = `${filePath}.tmp`;
  try {
    fs.writeFileSync(tmpPath, payload, "utf8");
    fs.renameSync(tmpPath, filePath);
  } catch {
    // Fallback if rename is momentarily blocked on Windows
    try { fs.unlinkSync(tmpPath); } catch {}
    fs.writeFileSync(filePath, payload, "utf8");
  }
}

/* ---- Playlists state ---- */

let playlists = [];
try {
  const loaded = JSON.parse(fs.readFileSync(PLAYLISTS_PATH, "utf8"));
  playlists = Array.isArray(loaded) ? loaded : [];
} catch (e) {
  if (e.code !== "ENOENT") {
    console.error("[playlist] Failed to parse playlists.json, starting fresh:", e.message);
  }
  playlists = [];
}

let saveTimeout = null;

function save(immediate = false) {
  if (immediate) {
    try { writeJsonAtomic(PLAYLISTS_PATH, playlists); }
    catch (e) { console.error("[playlist] Failed to save:", e.message); }
    return;
  }
  if (saveTimeout) clearTimeout(saveTimeout);
  saveTimeout = setTimeout(() => {
    saveTimeout = null;
    try { writeJsonAtomic(PLAYLISTS_PATH, playlists); }
    catch (e) { console.error("[playlist] Failed to save:", e.message); }
  }, 300);
}

/* ---- Favorites state ---- */

let favorites = [];
try {
  const loaded = JSON.parse(fs.readFileSync(FAVORITES_PATH, "utf8"));
  favorites = Array.isArray(loaded) ? loaded : [];
} catch (e) {
  if (e.code !== "ENOENT") {
    console.error("[playlist] Failed to parse favorites.json, starting fresh:", e.message);
  }
  favorites = [];
}

let favSaveTimeout = null;

function saveFavorites(immediate = false) {
  if (immediate) {
    try { writeJsonAtomic(FAVORITES_PATH, favorites); }
    catch (e) { console.error("[playlist] Failed to save favorites:", e.message); }
    return;
  }
  if (favSaveTimeout) clearTimeout(favSaveTimeout);
  favSaveTimeout = setTimeout(() => {
    favSaveTimeout = null;
    try { writeJsonAtomic(FAVORITES_PATH, favorites); }
    catch (e) { console.error("[playlist] Failed to save favorites:", e.message); }
  }, 300);
}

function generateId() {
  return crypto.randomBytes(8).toString("hex");
}

function normalizeTrack(track) {
  return {
    ...track,
    thumbnail: stableThumbnail(track.id, track.thumbnail)
  };
}

function parseDurationToSeconds(duration, durationSeconds) {
  if (typeof durationSeconds === "number" && Number.isFinite(durationSeconds)) {
    return Math.max(0, Math.round(durationSeconds));
  }
  if (typeof duration === "number" && Number.isFinite(duration)) {
    return Math.max(0, Math.round(duration));
  }
  if (typeof duration === "string" && duration.includes(":")) {
    const parts = duration.split(":").map(Number);
    if (parts.every(n => Number.isFinite(n))) {
      if (parts.length === 2) return parts[0] * 60 + parts[1];
      if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
    }
  }
  return -1;
}

/* ---- Playlist API ---- */

export function listPlaylists() {
  return playlists.map(({ id, name, description, tracks = [], coverUrl, createdAt, updatedAt }) => {
    const normalizedThumbs = tracks
      .map(t => stableThumbnail(t.id, t.thumbnail))
      .filter(Boolean);
    const previewThumbs = [...new Set(normalizedThumbs)].slice(0, 4);
    const stableCover = previewThumbs[0] || coverUrl || null;
    return {
      id,
      name,
      description,
      trackCount: tracks.length,
      trackIds: tracks.map(t => t.id),
      coverUrl: stableCover,
      previewThumbs,
      createdAt,
      updatedAt
    };
  });
}

export function getPlaylist(id) {
  const pl = playlists.find(p => p.id === id);
  if (!pl) throw new Error("Playlist not found");
  const normalizedTracks = (pl.tracks || []).map(normalizeTrack);
  const stableCover = normalizedTracks.find(t => t.thumbnail)?.thumbnail || pl.coverUrl || null;
  return {
    ...pl,
    coverUrl: stableCover,
    tracks: normalizedTracks
  };
}

export function createPlaylist(name, description = "") {
  if (!name?.trim()) throw new Error("Playlist name is required");
  const now = Date.now();
  const pl = {
    id: generateId(),
    name: name.trim(),
    description: typeof description === "string" ? description.trim() : "",
    tracks: [],
    coverUrl: null,
    createdAt: now,
    updatedAt: now
  };
  playlists.push(pl);
  save();
  return getPlaylist(pl.id);
}

export function updatePlaylist(id, updates) {
  const pl = playlists.find(p => p.id === id);
  if (!pl) throw new Error("Playlist not found");
  if (updates.name !== undefined) pl.name = String(updates.name).trim();
  if (updates.description !== undefined) pl.description = String(updates.description).trim();
  pl.updatedAt = Date.now();
  save();
  return getPlaylist(pl.id);
}

export function deletePlaylist(id) {
  const idx = playlists.findIndex(p => p.id === id);
  if (idx === -1) throw new Error("Playlist not found");
  const [removed] = playlists.splice(idx, 1);
  save();
  return removed;
}

export function addTrack(playlistId, track) {
  const pl = playlists.find(p => p.id === playlistId);
  if (!pl) throw new Error("Playlist not found");
  if (!track?.id || !track?.title) throw new Error("Track must have id and title");
  if (pl.tracks.some(t => t.id === track.id)) throw new Error("Track already in playlist");
  const thumb = stableThumbnail(track.id, track.thumbnail);
  const entry = {
    id: track.id,
    title: track.title,
    uploader: track.uploader || "",
    duration: track.duration || null,
    thumbnail: thumb,
    addedAt: Date.now()
  };
  if (track.source) entry.source = String(track.source);
  if (typeof track.durationSeconds === "number" && Number.isFinite(track.durationSeconds)) {
    entry.durationSeconds = track.durationSeconds;
  }
  pl.tracks.push(entry);
  if (!pl.coverUrl && thumb) pl.coverUrl = thumb;
  pl.updatedAt = Date.now();
  save();
  return getPlaylist(pl.id);
}

export function bulkAddTracks(playlistId, tracks) {
  const pl = playlists.find(p => p.id === playlistId);
  if (!pl) throw new Error("Playlist not found");
  if (!Array.isArray(tracks)) throw new Error("tracks must be an array");

  const existingIds = new Set(pl.tracks.map(t => t.id));
  const now = Date.now();
  let importedCount = 0;

  for (const track of tracks) {
    if (!track || typeof track.id !== "string" || !track.id.trim()) continue;
    if (!track.title || typeof track.title !== "string") continue;
    const trackId = track.id.trim();
    if (existingIds.has(trackId)) continue;

    existingIds.add(trackId);
    const thumb = stableThumbnail(trackId, track.thumbnail);
    const entry = {
      id: trackId,
      title: track.title.trim(),
      uploader: typeof track.uploader === "string" ? track.uploader.trim() : "",
      duration: track.duration || null,
      thumbnail: thumb,
      addedAt: now + importedCount
    };
    if (track.source) entry.source = String(track.source);
    if (typeof track.durationSeconds === "number" && Number.isFinite(track.durationSeconds)) {
      entry.durationSeconds = track.durationSeconds;
    }
    pl.tracks.push(entry);
    if (!pl.coverUrl && thumb) pl.coverUrl = thumb;
    importedCount++;
  }

  if (importedCount > 0) {
    pl.updatedAt = Date.now();
    save();
  }

  return {
    playlist: getPlaylist(pl.id),
    importedCount
  };
}

export function removeTrack(playlistId, trackId) {
  const pl = playlists.find(p => p.id === playlistId);
  if (!pl) throw new Error("Playlist not found");
  const idx = pl.tracks.findIndex(t => t.id === trackId);
  if (idx === -1) throw new Error("Track not found in playlist");
  pl.tracks.splice(idx, 1);
  const firstThumb = pl.tracks.map(t => stableThumbnail(t.id, t.thumbnail)).find(Boolean) || null;
  pl.coverUrl = firstThumb;
  pl.updatedAt = Date.now();
  save();
  return getPlaylist(pl.id);
}

export function reorderTrack(playlistId, trackId, newIndex) {
  const pl = playlists.find(p => p.id === playlistId);
  if (!pl) throw new Error("Playlist not found");
  const idx = pl.tracks.findIndex(t => t.id === trackId);
  if (idx === -1) throw new Error("Track not found in playlist");
  const clamped = Math.max(0, Math.min(pl.tracks.length - 1, newIndex));
  const [track] = pl.tracks.splice(idx, 1);
  pl.tracks.splice(clamped, 0, track);
  pl.updatedAt = Date.now();
  save();
  return getPlaylist(pl.id);
}

export function exportPlaylistM3U(id) {
  const pl = getPlaylist(id);
  const sanitize = (s) => String(s || "").replace(/[\r\n]+/g, " ").trim();
  const lines = ["#EXTM3U", `#PLAYLIST:${sanitize(pl.name)}`];
  for (const track of pl.tracks) {
    const secs = parseDurationToSeconds(track.duration, track.durationSeconds);
    const uploader = sanitize(track.uploader);
    const title = sanitize(track.title);
    const label = uploader ? `${uploader} - ${title}` : title;
    const url = YT_ID_RE.test(track.id)
      ? `https://www.youtube.com/watch?v=${track.id}`
      : track.id;
    lines.push(`#EXTINF:${secs},${label}`);
    lines.push(url);
  }
  return lines.join("\n") + "\n";
}

/* ---- Favorites API ---- */

export function listFavorites() {
  return favorites.map(f => {
    const out = {
      id: f.id,
      title: f.title,
      uploader: f.uploader || "",
      duration: f.duration || null,
      thumbnail: stableThumbnail(f.id, f.thumbnail),
      addedAt: f.addedAt || 0
    };
    if (f.source) out.source = f.source;
    if (typeof f.durationSeconds === "number" && Number.isFinite(f.durationSeconds)) {
      out.durationSeconds = f.durationSeconds;
    }
    return out;
  });
}

export function isFavorite(id) {
  if (!id) return false;
  return favorites.some(f => f.id === id);
}

export function toggleFavorite(track) {
  if (!track?.id || typeof track.id !== "string") {
    throw new Error("Track must have id");
  }
  const trackId = track.id.trim();
  const existingIdx = favorites.findIndex(f => f.id === trackId);
  let favState;

  if (existingIdx !== -1) {
    favorites.splice(existingIdx, 1);
    favState = false;
  } else {
    const favEntry = {
      id: trackId,
      title: track.title || "Untitled",
      uploader: track.uploader || "",
      duration: track.duration || null,
      thumbnail: stableThumbnail(trackId, track.thumbnail),
      addedAt: Date.now()
    };
    if (track.source) favEntry.source = String(track.source);
    if (typeof track.durationSeconds === "number" && Number.isFinite(track.durationSeconds)) {
      favEntry.durationSeconds = track.durationSeconds;
    }
    favorites.unshift(favEntry);
    favState = true;
  }

  saveFavorites();
  return {
    isFavorite: favState,
    favorites: listFavorites()
  };
}

/* ---- Full Library Export & Two-Way LWW Merge (Resonance Link Sync) ---- */

export function exportLibraryState() {
  return {
    playlists: playlists.map(pl => ({
      ...pl,
      tracks: (pl.tracks || []).map(normalizeTrack)
    })),
    favorites: listFavorites()
  };
}

export function mergeLibraryState({ playlists: incomingPlaylists, favorites: incomingFavorites } = {}) {
  let plChanged = false;
  let favChanged = false;

  if (Array.isArray(incomingPlaylists)) {
    const localById = new Map(playlists.map(p => [p.id, p]));
    for (const inc of incomingPlaylists) {
      if (!inc || typeof inc.id !== "string" || !inc.id.trim() || !inc.name) continue;
      const existing = localById.get(inc.id);
      const incTracks = Array.isArray(inc.tracks) ? inc.tracks.filter(t => t && t.id && t.title) : [];

      if (!existing) {
        const deduped = [];
        const seen = new Set();
        for (const t of incTracks) {
          if (seen.has(t.id)) continue;
          seen.add(t.id);
          deduped.push(normalizeTrack(t));
        }
        const cover = deduped.find(t => t.thumbnail)?.thumbnail || inc.coverUrl || null;
        const created = {
          id: inc.id.trim(),
          name: String(inc.name).trim(),
          description: typeof inc.description === "string" ? inc.description.trim() : "",
          tracks: deduped,
          coverUrl: cover,
          createdAt: Number(inc.createdAt) || Date.now(),
          updatedAt: Number(inc.updatedAt) || Date.now()
        };
        playlists.push(created);
        localById.set(created.id, created);
        plChanged = true;
      } else {
        const incUpdated = Number(inc.updatedAt) || 0;
        const locUpdated = Number(existing.updatedAt) || 0;
        if (incUpdated > locUpdated) {
          existing.name = String(inc.name).trim();
          if (typeof inc.description === "string") existing.description = inc.description.trim();
          existing.updatedAt = incUpdated;
          plChanged = true;
        }
        // Union tracks preserving order and deduping by track.id
        const existingIds = new Set((existing.tracks || []).map(t => t.id));
        for (const t of incTracks) {
          if (!existingIds.has(t.id)) {
            existingIds.add(t.id);
            existing.tracks.push(normalizeTrack(t));
            if (!existing.coverUrl && t.thumbnail) existing.coverUrl = stableThumbnail(t.id, t.thumbnail);
            plChanged = true;
          }
        }
      }
    }
  }

  if (Array.isArray(incomingFavorites)) {
    const favById = new Map(favorites.map(f => [f.id, f]));
    for (const f of incomingFavorites) {
      if (!f || typeof f.id !== "string" || !f.id.trim()) continue;
      const id = f.id.trim();
      const prev = favById.get(id);
      if (!prev) {
        const entry = {
          id,
          title: f.title || "Untitled",
          uploader: f.uploader || "",
          duration: f.duration || null,
          thumbnail: stableThumbnail(id, f.thumbnail),
          addedAt: Number(f.addedAt) || Date.now()
        };
        if (f.source) entry.source = String(f.source);
        if (typeof f.durationSeconds === "number" && Number.isFinite(f.durationSeconds)) {
          entry.durationSeconds = f.durationSeconds;
        }
        favorites.push(entry);
        favById.set(id, entry);
        favChanged = true;
      } else if ((Number(f.addedAt) || 0) > (Number(prev.addedAt) || 0)) {
        prev.addedAt = Number(f.addedAt);
        favChanged = true;
      }
    }
    if (favChanged) {
      favorites.sort((a, b) => (Number(b.addedAt) || 0) - (Number(a.addedAt) || 0));
    }
  }

  if (plChanged) save(true);
  if (favChanged) saveFavorites(true);
  return exportLibraryState();
}
