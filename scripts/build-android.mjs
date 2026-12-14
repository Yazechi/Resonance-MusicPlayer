import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, "..");
const androidDir = path.join(rootDir, "android");
const distDir = path.join(rootDir, "dist");
const pkg = JSON.parse(fs.readFileSync(path.join(rootDir, "package.json"), "utf8"));
const version = pkg.version || "1.0.0";

// Keep ALL toolchain, caches, SDK, and temp files strictly on D:\ (zero C: drive usage!)
const toolRoot = process.env.RESONANCE_ANDROID_TOOLS || "D:\\android-toolchain";
const tmpDir = path.join(toolRoot, "tmp");
const jdkRoot = path.join(toolRoot, "jdk17");
const sdkRoot = path.join(toolRoot, "sdk");
const gradleHome = path.join(toolRoot, "gradle-8.7");
const gradleCache = path.join(toolRoot, "gradle-cache");
const keystorePath = path.join(toolRoot, "resonance-release.jks");

fs.mkdirSync(tmpDir, { recursive: true });
fs.mkdirSync(sdkRoot, { recursive: true });
fs.mkdirSync(gradleCache, { recursive: true });
fs.mkdirSync(distDir, { recursive: true });

function run(cmd, args, opts = {}) {
  const res = spawnSync(cmd, args, {
    stdio: "inherit",
    windowsHide: true,
    ...opts
  });
  if (res.status !== 0) {
    throw new Error(`Command failed (${res.status}): ${cmd} ${args.join(" ")}`);
  }
}

function downloadFile(url, dest) {
  console.log(`Downloading ${path.basename(dest)} ...`);
  run("curl.exe", ["-fSL", "--retry", "3", "-o", dest, url]);
}

function extractZip(zipPath, destDir) {
  console.log(`Extracting ${path.basename(zipPath)} -> ${destDir} ...`);
  fs.mkdirSync(destDir, { recursive: true });
  run("tar.exe", ["-xf", zipPath, "-C", destDir]);
}

function findFileRecursive(dir, fileName) {
  if (!fs.existsSync(dir)) return null;
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      const hit = findFileRecursive(full, fileName);
      if (hit) return hit;
    } else if (entry.name.toLowerCase() === fileName.toLowerCase()) {
      return full;
    }
  }
  return null;
}

// 1. Portable OpenJDK 17 on D:\ (~185 MB)
let javaExe = findFileRecursive(jdkRoot, "java.exe");
if (!javaExe) {
  const jdkZip = path.join(tmpDir, "temurin-jdk17.zip");
  downloadFile(
    "https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse",
    jdkZip
  );
  extractZip(jdkZip, jdkRoot);
  fs.rmSync(jdkZip, { force: true });
  javaExe = findFileRecursive(jdkRoot, "java.exe");
}
if (!javaExe) throw new Error("Failed to locate java.exe inside D:\\android-toolchain\\jdk17");
const javaHome = path.resolve(path.dirname(javaExe), "..");
const keytoolExe = path.join(javaHome, "bin", "keytool.exe");
console.log("JDK 17 ready:", javaHome);

// 2. Portable Gradle 8.7 on D:\ (~130 MB)
let gradleBat = findFileRecursive(gradleHome, "gradle.bat");
if (!gradleBat) {
  const grZip = path.join(tmpDir, "gradle-8.7-bin.zip");
  downloadFile("https://services.gradle.org/distributions/gradle-8.7-bin.zip", grZip);
  extractZip(grZip, gradleHome);
  fs.rmSync(grZip, { force: true });
  gradleBat = findFileRecursive(gradleHome, "gradle.bat");
}
if (!gradleBat) throw new Error("Failed to locate gradle.bat");
console.log("Gradle 8.7 ready:", gradleBat);

// 3. Android SDK Command-Line Tools + platform-34 + build-tools;34.0.0 on D:\
const cmdlineLatest = path.join(sdkRoot, "cmdline-tools", "latest");
let sdkManager = path.join(cmdlineLatest, "bin", "sdkmanager.bat");
if (!fs.existsSync(sdkManager)) {
  const cliZip = path.join(tmpDir, "cmdline-tools.zip");
  downloadFile(
    "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip",
    cliZip
  );
  const unpackDir = path.join(tmpDir, "cli-unpack");
  fs.rmSync(unpackDir, { recursive: true, force: true });
  extractZip(cliZip, unpackDir);
  fs.rmSync(cliZip, { force: true });
  fs.mkdirSync(path.join(sdkRoot, "cmdline-tools"), { recursive: true });
  const extractedInner = path.join(unpackDir, "cmdline-tools");
  fs.rmSync(cmdlineLatest, { recursive: true, force: true });
  fs.renameSync(extractedInner, cmdlineLatest);
  fs.rmSync(unpackDir, { recursive: true, force: true });
}

const buildEnv = {
  ...process.env,
  JAVA_HOME: javaHome,
  ANDROID_HOME: sdkRoot,
  ANDROID_SDK_ROOT: sdkRoot,
  GRADLE_USER_HOME: gradleCache,
  TEMP: tmpDir,
  TMP: tmpDir,
  RESONANCE_KEYSTORE: keystorePath,
  PATH: `${path.join(javaHome, "bin")};${path.dirname(gradleBat)};${path.join(cmdlineLatest, "bin")};${process.env.PATH || ""}`
};

// Install Android 34 SDK & Build-Tools if missing
const hasPlatform = fs.existsSync(path.join(sdkRoot, "platforms", "android-34", "android.jar"));
const hasBuildTools = fs.existsSync(path.join(sdkRoot, "build-tools", "34.0.0", "aapt2.exe"));
if (!hasPlatform || !hasBuildTools) {
  console.log("Accepting Android SDK licenses & installing android-34 + build-tools;34.0.0 on D:\\ ...");
  const yesInput = "y\n".repeat(30);
  spawnSync("cmd.exe", ["/c", sdkManager, `--sdk_root=${sdkRoot}`, "--licenses"], {
    input: yesInput,
    env: buildEnv,
    stdio: ["pipe", "inherit", "inherit"],
    windowsHide: true
  });
  run(
    "cmd.exe",
    ["/c", sdkManager, `--sdk_root=${sdkRoot}`, "platforms;android-34", "build-tools;34.0.0"],
    { env: buildEnv }
  );
}
console.log("Android SDK 34 ready:", sdkRoot);

// 4. Generate persistent release signing keystore on D:\ if missing
if (!fs.existsSync(keystorePath)) {
  console.log("Generating release signing keystore on D:\\ ...");
  run(
    keytoolExe,
    [
      "-genkeypair", "-v",
      "-keystore", keystorePath,
      "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
      "-alias", "resonance",
      "-storepass", "resonance2026",
      "-keypass", "resonance2026",
      "-dname", "CN=Resonance, OU=Audio, O=Resonance, L=Local, S=NA, C=US"
    ],
    { env: buildEnv }
  );
}

// Write local.properties pointing to D:\android-toolchain\sdk
fs.writeFileSync(
  path.join(androidDir, "local.properties"),
  `sdk.dir=${sdkRoot.replace(/\\/g, "\\\\")}\n`,
  "utf8"
);

// 5. Compile Signed Release APK
console.log("Compiling Resonance Standalone Android Release APK...");
run("cmd.exe", ["/c", gradleBat, "assembleRelease", "--no-daemon", "--console=plain"], {
  cwd: androidDir,
  env: buildEnv
});

const builtApk = path.join(androidDir, "app", "build", "outputs", "apk", "release", "app-release.apk");
if (!fs.existsSync(builtApk)) {
  throw new Error("Expected APK not found at: " + builtApk);
}

const outApk = path.join(distDir, `Resonance-v${version}-android.apk`);
fs.copyFileSync(builtApk, outApk);

const hash = crypto.createHash("sha256").update(fs.readFileSync(outApk)).digest("hex");
const mb = (fs.statSync(outApk).size / (1024 * 1024)).toFixed(2);

// Append/update SHA256SUMS-v<version>.txt
const sumsPath = path.join(distDir, `SHA256SUMS-v${version}.txt`);
const existingLines = fs.existsSync(sumsPath)
  ? fs.readFileSync(sumsPath, "utf8").split(/\r?\n/).filter(l => l.trim() && !l.includes("-android.apk"))
  : [];
existingLines.push(`${hash}  ${path.basename(outApk)}`);
fs.writeFileSync(sumsPath, existingLines.join("\n") + "\n", "utf8");

console.log(`\nSUCCESS! Signed standalone Android APK ready:`);
console.log(`  - dist/${path.basename(outApk)} (${mb} MB)`);
console.log(`  - SHA256: ${hash}`);
