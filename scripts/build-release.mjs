import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, "..");
const pkg = JSON.parse(fs.readFileSync(path.join(rootDir, "package.json"), "utf8"));
const version = pkg.version || "1.0.0";

const distDir = path.join(rootDir, "dist");
const stagingDir = path.join(distDir, "staging");
const icoPath = path.join(distDir, "resonance.ico");
const appZipPath = path.join(distDir, "ResonanceApp.zip");
const portableZipPath = path.join(distDir, `Resonance-v${version}-win-x64-portable.zip`);
const installerExePath = path.join(distDir, `Resonance-Setup-v${version}-win-x64.exe`);

const CSC_CANDIDATES = [
  "C:\\Windows\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe",
  "C:\\Windows\\Microsoft.NET\\Framework\\v4.0.30319\\csc.exe"
];

function findCsc() {
  for (const c of CSC_CANDIDATES) {
    if (fs.existsSync(c)) return c;
  }
  throw new Error("Windows .NET Framework 4.x csc.exe not found. This release builder targets Windows x64.");
}

// Generate a crisp Studio Hardware 32-bit BGRA multi-size .ico (32x32 + 48x48)
// Matte charcoal chassis (#0D0E10), 1px border (#2A2D34), 5 Signal Orange (#FF4F17) waveform bars
function renderIconBitmap(size) {
  const rgba = new Uint8Array(size * size * 4);
  const rCorner = Math.max(4, Math.round(size * 0.18));

  function setPx(x, y, r, g, b, a) {
    if (x < 0 || y < 0 || x >= size || y >= size) return;
    const idx = (y * size + x) * 4;
    rgba[idx] = r;
    rgba[idx + 1] = g;
    rgba[idx + 2] = b;
    rgba[idx + 3] = a;
  }

  function inRoundedRect(x, y, pad, rad) {
    const min = pad;
    const max = size - 1 - pad;
    if (x < min || x > max || y < min || y > max) return false;
    const cx = x < min + rad ? min + rad : (x > max - rad ? max - rad : x);
    const cy = y < min + rad ? min + rad : (y > max - rad ? max - rad : y);
    const dx = x - cx;
    const dy = y - cy;
    return dx * dx + dy * dy <= rad * rad;
  }

  // Chassis + hairline border
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      if (inRoundedRect(x, y, 1, rCorner)) {
        const inner = inRoundedRect(x, y, 2, Math.max(2, rCorner - 1));
        if (inner) {
          setPx(x, y, 13, 14, 16, 255); // #0D0E10
        } else {
          setPx(x, y, 48, 52, 60, 255); // subtle anodized rim
        }
      }
    }
  }

  // 5 hardware waveform bars centered in chassis
  const heights = [0.28, 0.56, 0.72, 0.44, 0.24];
  const barW = Math.max(2, Math.round(size * 0.085));
  const gap = Math.max(2, Math.round(size * 0.065));
  const totalW = heights.length * barW + (heights.length - 1) * gap;
  const startX = Math.floor((size - totalW) / 2);

  for (let i = 0; i < heights.length; i++) {
    const bh = Math.max(4, Math.round(size * heights[i]));
    const bx = startX + i * (barW + gap);
    const by = Math.floor((size - bh) / 2);
    const isOrange = i === 1 || i === 2 || i === 3;
    const cr = isOrange ? 255 : 228;
    const cg = isOrange ? 79 : 231;
    const cb = isOrange ? 23 : 236;
    for (let y = by; y < by + bh; y++) {
      for (let x = bx; x < bx + barW; x++) {
        setPx(x, y, cr, cg, cb, 255);
      }
    }
  }

  // Build ICO DIB (BITMAPINFOHEADER 40 bytes + bottom-up BGRA pixels + AND mask)
  const header = Buffer.alloc(40);
  header.writeUInt32LE(40, 0);          // biSize
  header.writeInt32LE(size, 4);         // biWidth
  header.writeInt32LE(size * 2, 8);     // biHeight (XOR + AND)
  header.writeUInt16LE(1, 12);          // biPlanes
  header.writeUInt16LE(32, 14);         // biBitCount
  header.writeUInt32LE(0, 16);          // BI_RGB
  const xorSize = size * size * 4;
  const andRowBytes = Math.ceil(size / 32) * 4;
  const andSize = andRowBytes * size;
  header.writeUInt32LE(xorSize + andSize, 20);

  const xorBuf = Buffer.alloc(xorSize);
  for (let y = 0; y < size; y++) {
    const srcY = size - 1 - y; // bottom-up
    for (let x = 0; x < size; x++) {
      const s = (srcY * size + x) * 4;
      const d = (y * size + x) * 4;
      xorBuf[d] = rgba[s + 2];     // B
      xorBuf[d + 1] = rgba[s + 1]; // G
      xorBuf[d + 2] = rgba[s];     // R
      xorBuf[d + 3] = rgba[s + 3]; // A
    }
  }

  const andBuf = Buffer.alloc(andSize, 0);
  for (let y = 0; y < size; y++) {
    const srcY = size - 1 - y;
    for (let x = 0; x < size; x++) {
      const a = rgba[(srcY * size + x) * 4 + 3];
      if (a === 0) {
        const byteIdx = y * andRowBytes + (x >> 3);
        andBuf[byteIdx] |= 0x80 >> (x & 7);
      }
    }
  }

  return Buffer.concat([header, xorBuf, andBuf]);
}

function writeStudioIcon(outPath) {
  const sizes = [32, 48];
  const images = sizes.map(s => ({ size: s, data: renderIconBitmap(s) }));
  const iconDir = Buffer.alloc(6);
  iconDir.writeUInt16LE(0, 0);
  iconDir.writeUInt16LE(1, 2); // ICO
  iconDir.writeUInt16LE(images.length, 4);

  const entries = [];
  let offset = 6 + images.length * 16;
  for (const img of images) {
    const e = Buffer.alloc(16);
    e[0] = img.size >= 256 ? 0 : img.size;
    e[1] = img.size >= 256 ? 0 : img.size;
    e[2] = 0;
    e[3] = 0;
    e.writeUInt16LE(1, 4);
    e.writeUInt16LE(32, 6);
    e.writeUInt32LE(img.data.length, 8);
    e.writeUInt32LE(offset, 12);
    entries.push(e);
    offset += img.data.length;
  }

  fs.writeFileSync(outPath, Buffer.concat([iconDir, ...entries, ...images.map(i => i.data)]));
}

function runOrThrow(cmd, args, label) {
  const res = spawnSync(cmd, args, { cwd: rootDir, encoding: "utf8", windowsHide: true });
  if (res.status !== 0) {
    console.error(`FAILED: ${label}`);
    if (res.stdout) console.error(res.stdout);
    if (res.stderr) console.error(res.stderr);
    process.exit(1);
  }
}

function copyDirClean(src, dest) {
  fs.mkdirSync(dest, { recursive: true });
  for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
    const srcPath = path.join(src, entry.name);
    const destPath = path.join(dest, entry.name);
    if (entry.isDirectory()) {
      copyDirClean(srcPath, destPath);
    } else {
      fs.copyFileSync(srcPath, destPath);
    }
  }
}

function createZip(sourceDir, outZip) {
  if (fs.existsSync(outZip)) fs.unlinkSync(outZip);
  const psScript = `Add-Type -AssemblyName System.IO.Compression.FileSystem; [System.IO.Compression.ZipFile]::CreateFromDirectory('${sourceDir.replace(/'/g, "''")}', '${outZip.replace(/'/g, "''")}', [System.IO.Compression.CompressionLevel]::Optimal, $false)`;
  runOrThrow("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command", psScript], `Create zip ${path.basename(outZip)}`);
}

function sha256(filePath) {
  const h = crypto.createHash("sha256");
  h.update(fs.readFileSync(filePath));
  return h.digest("hex");
}

function formatMB(filePath) {
  return `${(fs.statSync(filePath).size / (1024 * 1024)).toFixed(2)} MB`;
}

// ── Main Build Pipeline ───────────────────────────────────────────────────
console.log(`Building Resonance v${version} Windows release artifacts...`);

const csc = findCsc();
fs.mkdirSync(distDir, { recursive: true });
fs.rmSync(stagingDir, { recursive: true, force: true });
fs.rmSync(appZipPath, { force: true });
fs.rmSync(icoPath, { force: true });
fs.mkdirSync(stagingDir, { recursive: true });

// 1. Generate Studio Hardware .ico
writeStudioIcon(icoPath);
console.log("1/5 Generated Studio Hardware icon:", path.relative(rootDir, icoPath));

// 2. Compile Resonance.exe (Native Tray + PATH-First Dependency Launcher)
const launcherExe = path.join(stagingDir, "Resonance.exe");
runOrThrow(
  csc,
  [
    "/nologo",
    "/target:winexe",
    "/platform:x64",
    "/optimize+",
    `/win32icon:${icoPath}`,
    `/out:${launcherExe}`,
    "/r:System.dll",
    "/r:System.Core.dll",
    "/r:System.Drawing.dll",
    "/r:System.Windows.Forms.dll",
    "/r:System.IO.Compression.dll",
    "/r:System.IO.Compression.FileSystem.dll",
    path.join(rootDir, "launcher", "ResonanceLauncher.cs")
  ],
  "Compile Resonance.exe"
);
console.log("2/5 Compiled Resonance.exe");

// 3. Stage clean production app files (strictly excluding .env, user JSONs, .agents, .git)
copyDirClean(path.join(rootDir, "src"), path.join(stagingDir, "src"));
copyDirClean(path.join(rootDir, "public"), path.join(stagingDir, "public"));
copyDirClean(path.join(rootDir, "node_modules"), path.join(stagingDir, "node_modules"));
fs.copyFileSync(path.join(rootDir, "package.json"), path.join(stagingDir, "package.json"));
if (fs.existsSync(path.join(rootDir, "README.md"))) {
  fs.copyFileSync(path.join(rootDir, "README.md"), path.join(stagingDir, "README.md"));
}
console.log("3/5 Staged clean app payload (zero user data or secrets)");

// 4. Build Portable Zip + Embedded Resource Zip
createZip(stagingDir, portableZipPath);
fs.copyFileSync(portableZipPath, appZipPath);
console.log(`4/5 Packaged portable archive: ${path.basename(portableZipPath)} (${formatMB(portableZipPath)})`);

// 5. Compile Single-File Self-Extracting Windows Installer (.exe)
runOrThrow(
  csc,
  [
    "/nologo",
    "/target:winexe",
    "/platform:x64",
    "/optimize+",
    `/win32icon:${icoPath}`,
    `/resource:${appZipPath},ResonanceApp.zip`,
    `/out:${installerExePath}`,
    "/r:System.dll",
    "/r:System.Core.dll",
    "/r:System.Drawing.dll",
    "/r:System.Windows.Forms.dll",
    "/r:System.IO.Compression.dll",
    "/r:System.IO.Compression.FileSystem.dll",
    path.join(rootDir, "launcher", "ResonanceInstaller.cs")
  ],
  "Compile Resonance-Setup installer"
);

// Clean temporary build files in dist/, keeping final release artifacts
fs.rmSync(stagingDir, { recursive: true, force: true });
fs.rmSync(appZipPath, { force: true });
fs.rmSync(icoPath, { force: true });

const sumEntries = [
  `${sha256(installerExePath)}  ${path.basename(installerExePath)}`,
  `${sha256(portableZipPath)}  ${path.basename(portableZipPath)}`
];
const androidApkPath = path.join(distDir, `Resonance-v${version}-android.apk`);
if (fs.existsSync(androidApkPath)) {
  sumEntries.push(`${sha256(androidApkPath)}  ${path.basename(androidApkPath)}`);
}
const checksums = sumEntries.join("\n") + "\n";
const checksumsPath = path.join(distDir, `SHA256SUMS-v${version}.txt`);
fs.writeFileSync(checksumsPath, checksums, "utf8");

console.log(`5/5 Compiled single-file installer: ${path.basename(installerExePath)} (${formatMB(installerExePath)})`);
console.log("\nRelease artifacts ready in dist/:");
console.log(`  - ${path.basename(installerExePath)} (${formatMB(installerExePath)})`);
console.log(`  - ${path.basename(portableZipPath)} (${formatMB(portableZipPath)})`);
console.log(`  - ${path.basename(checksumsPath)}`);
