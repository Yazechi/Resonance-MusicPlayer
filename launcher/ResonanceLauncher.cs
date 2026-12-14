using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

namespace ResonanceLauncher
{
    public class DepStatus
    {
        public string Name;
        public string ExeName;
        public string FoundPath;
        public string Source; // "PATH", "LOCAL", "MISSING"
        public string Note;
    }

    public class TransferProgress
    {
        public string Phase;      // "downloading", "extracting", "winget", "done", "error"
        public long BytesDone;
        public long TotalBytes;   // <= 0 if unknown
        public double BytesPerSec;
        public int Percent;       // 0..100, or -1 for indeterminate
        public string Detail;
    }

    internal static class Theme
    {
        public static readonly Color BgCanvas = Color.FromArgb(13, 14, 16);      // #0D0E10
        public static readonly Color BgPanel = Color.FromArgb(20, 21, 24);       // #141518
        public static readonly Color BgElevated = Color.FromArgb(28, 30, 34);    // #1C1E22
        public static readonly Color BgInset = Color.FromArgb(8, 9, 11);         // #08090B
        public static readonly Color Border = Color.FromArgb(36, 38, 43);        // #24262B
        public static readonly Color TextPrimary = Color.FromArgb(241, 242, 244);// #F1F2F4
        public static readonly Color TextSecondary = Color.FromArgb(142, 147, 158);
        public static readonly Color Accent = Color.FromArgb(255, 79, 23);       // #FF4F17
        public static readonly Color SignalGreen = Color.FromArgb(34, 197, 94);  // #22C55E
        public static readonly Color Danger = Color.FromArgb(229, 72, 77);       // #E5484D
    }

    // Crisp custom-painted Studio Hardware progress bar (supports determinate 0..100 and animated indeterminate pulse)
    internal class HardwareProgressBar : Control
    {
        private int _value;
        private bool _indeterminate;
        private float _pulsePos;
        private readonly System.Windows.Forms.Timer _animTimer;

        public HardwareProgressBar()
        {
            this.SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint, true);
            this.Height = 14;
            _animTimer = new System.Windows.Forms.Timer { Interval = 30 };
            _animTimer.Tick += (s, e) =>
            {
                _pulsePos += 0.035f;
                if (_pulsePos > 1.3f) _pulsePos = -0.3f;
                this.Invalidate();
            };
        }

        public void SetProgress(int percent, bool indeterminate)
        {
            _indeterminate = indeterminate;
            _value = Math.Max(0, Math.Min(100, percent));
            if (_indeterminate && !_animTimer.Enabled) _animTimer.Start();
            else if (!_indeterminate && _animTimer.Enabled) _animTimer.Stop();
            this.Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            Rectangle rc = this.ClientRectangle;
            using (var bg = new SolidBrush(Theme.BgInset))
            {
                g.FillRectangle(bg, rc);
            }

            Rectangle inner = new Rectangle(1, 1, Math.Max(0, rc.Width - 2), Math.Max(0, rc.Height - 2));
            if (_indeterminate)
            {
                int barW = Math.Max(36, inner.Width / 4);
                int x = inner.X + (int)(_pulsePos * inner.Width);
                Rectangle pulse = Rectangle.Intersect(inner, new Rectangle(x, inner.Y, barW, inner.Height));
                if (pulse.Width > 0)
                {
                    using (var fill = new SolidBrush(Theme.Accent))
                    {
                        g.FillRectangle(fill, pulse);
                    }
                }
            }
            else if (_value > 0)
            {
                int fillW = (int)Math.Round(inner.Width * (_value / 100.0));
                if (fillW > 0)
                {
                    using (var fill = new SolidBrush(_value >= 100 ? Theme.SignalGreen : Theme.Accent))
                    {
                        g.FillRectangle(fill, new Rectangle(inner.X, inner.Y, fillW, inner.Height));
                    }
                }
            }

            using (var pen = new Pen(Theme.Border))
            {
                g.DrawRectangle(pen, 0, 0, rc.Width - 1, rc.Height - 1);
            }
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing && _animTimer != null)
            {
                _animTimer.Stop();
                _animTimer.Dispose();
            }
            base.Dispose(disposing);
        }
    }

    internal static class DepManager
    {
        public static string FormatBytes(long bytes)
        {
            if (bytes < 1024) return bytes + " B";
            double kb = bytes / 1024.0;
            if (kb < 1024.0) return kb.ToString("0.0") + " KB";
            double mb = kb / 1024.0;
            return mb.ToString("0.0") + " MB";
        }

        public static string FormatSpeed(double bytesPerSec)
        {
            if (bytesPerSec <= 0) return "";
            double kb = bytesPerSec / 1024.0;
            if (kb < 1024.0) return kb.ToString("0") + " KB/s";
            return (kb / 1024.0).ToString("0.0") + " MB/s";
        }

        public static string GetAppDir()
        {
            return AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
        }

        public static string GetLocalToolsRoot()
        {
            string appDir = GetAppDir();
            string localBin = Path.Combine(appDir, "bin");
            try
            {
                if (!Directory.Exists(localBin)) Directory.CreateDirectory(localBin);
                string probe = Path.Combine(localBin, ".write_test");
                File.WriteAllText(probe, "ok");
                File.Delete(probe);
                return appDir;
            }
            catch
            {
                string fallback = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "Resonance"
                );
                if (!Directory.Exists(fallback)) Directory.CreateDirectory(fallback);
                return fallback;
            }
        }

        public static string GetLocalBinDir()
        {
            return Path.Combine(GetLocalToolsRoot(), "bin");
        }

        public static string GetLocalNodeDir()
        {
            return Path.Combine(GetLocalToolsRoot(), "node");
        }

        public static bool ExeExists(string fullPath)
        {
            if (string.IsNullOrEmpty(fullPath)) return false;
            try
            {
                if (File.Exists(fullPath)) return true;
                string dir = Path.GetDirectoryName(fullPath);
                string name = Path.GetFileName(fullPath);
                if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir))
                {
                    string[] matches = Directory.GetFiles(dir, name);
                    if (matches != null && matches.Length > 0) return true;
                }
            }
            catch { }
            return false;
        }

        public static List<string> GetSystemPathDirs()
        {
            var dirs = new List<string>();
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

            string[] sources = new string[]
            {
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.Process),
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.User),
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.Machine)
            };

            foreach (string raw in sources)
            {
                if (string.IsNullOrEmpty(raw)) continue;
                string[] parts = raw.Split(';');
                foreach (string part in parts)
                {
                    string p = (part ?? "").Trim().Trim('"');
                    if (string.IsNullOrEmpty(p)) continue;
                    try { p = Environment.ExpandEnvironmentVariables(p); } catch { }
                    if (seen.Add(p)) dirs.Add(p);
                }
            }
            return dirs;
        }

        public static string FindOnPath(string exeName)
        {
            List<string> dirs = GetSystemPathDirs();
            foreach (string dir in dirs)
            {
                string candidate = Path.Combine(dir, exeName);
                if (ExeExists(candidate)) return candidate;
            }
            return null;
        }

        public static string FindLocal(string exeName)
        {
            string binDir = GetLocalBinDir();
            string nodeDir = GetLocalNodeDir();
            string appDir = GetAppDir();
            string appDataBin = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "Resonance", "bin"
            );

            string[] candidates = new string[]
            {
                Path.Combine(binDir, exeName),
                Path.Combine(nodeDir, exeName),
                Path.Combine(appDir, "bin", exeName),
                Path.Combine(appDir, "node", exeName),
                Path.Combine(appDataBin, exeName)
            };

            foreach (string c in candidates)
            {
                if (ExeExists(c)) return c;
            }
            return null;
        }

        public static int GetNodeMajorVersion(string nodePath)
        {
            try
            {
                var psi = new ProcessStartInfo(nodePath, "-v");
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                using (Process p = Process.Start(psi))
                {
                    string outStr = p.StandardOutput.ReadToEnd().Trim();
                    p.WaitForExit(5000);
                    Match m = Regex.Match(outStr, @"v?(\d+)\.");
                    if (m.Success) return int.Parse(m.Groups[1].Value);
                }
            }
            catch { }
            return 0;
        }

        public static List<DepStatus> CheckAll()
        {
            var list = new List<DepStatus>();
            string[][] defs = new string[][]
            {
                new string[] { "node", "node.exe" },
                new string[] { "yt-dlp", "yt-dlp.exe" },
                new string[] { "mpv", "mpv.exe" },
                new string[] { "ffmpeg", "ffmpeg.exe" }
            };

            foreach (string[] d in defs)
            {
                var st = new DepStatus { Name = d[0], ExeName = d[1], Source = "MISSING", FoundPath = null, Note = "" };

                // 1. Check PATH FIRST — if present, DO NOT download
                string onPath = FindOnPath(d[1]);
                if (!string.IsNullOrEmpty(onPath))
                {
                    if (d[0] == "node")
                    {
                        int maj = GetNodeMajorVersion(onPath);
                        if (maj >= 18)
                        {
                            st.FoundPath = onPath;
                            st.Source = "PATH";
                            st.Note = "v" + maj + "+ on PATH";
                        }
                        else
                        {
                            st.Note = maj > 0 ? ("Found Node v" + maj + " (<18 required)") : "Unreadable Node version";
                        }
                    }
                    else
                    {
                        st.FoundPath = onPath;
                        st.Source = "PATH";
                        st.Note = "Found on PATH";
                    }
                }

                // 2. Check Resonance local cache if not on PATH
                if (st.Source == "MISSING")
                {
                    string local = FindLocal(d[1]);
                    if (!string.IsNullOrEmpty(local))
                    {
                        st.FoundPath = local;
                        st.Source = "LOCAL";
                        st.Note = "Installed in Resonance local bin";
                    }
                }

                list.Add(st);
            }
            return list;
        }

        public static void DownloadFile(string url, string destPath, Action<string> log, Action<TransferProgress> onProgress)
        {
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            string dir = Path.GetDirectoryName(destPath);
            if (!Directory.Exists(dir)) Directory.CreateDirectory(dir);

            HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
            req.UserAgent = "Resonance-Launcher/1.0";
            req.AllowAutoRedirect = true;
            req.Timeout = 30000;

            using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
            using (Stream input = resp.GetResponseStream())
            using (FileStream output = new FileStream(destPath, FileMode.Create, FileAccess.Write))
            {
                long total = resp.ContentLength;
                byte[] buffer = new byte[65536];
                long downloaded = 0;
                Stopwatch sw = Stopwatch.StartNew();
                long lastEmitMs = -1000;
                int read;

                while ((read = input.Read(buffer, 0, buffer.Length)) > 0)
                {
                    output.Write(buffer, 0, read);
                    downloaded += read;

                    long elapsedMs = sw.ElapsedMilliseconds;
                    if (onProgress != null && (elapsedMs - lastEmitMs >= 120 || (total > 0 && downloaded >= total)))
                    {
                        lastEmitMs = elapsedMs;
                        double sec = Math.Max(0.05, elapsedMs / 1000.0);
                        double speed = downloaded / sec;
                        int pct = total > 0 ? (int)Math.Min(100, (downloaded * 100) / total) : -1;
                        onProgress(new TransferProgress
                        {
                            Phase = "downloading",
                            BytesDone = downloaded,
                            TotalBytes = total,
                            BytesPerSec = speed,
                            Percent = pct,
                            Detail = total > 0
                                ? (FormatBytes(downloaded) + " / " + FormatBytes(total))
                                : (FormatBytes(downloaded) + " downloaded")
                        });
                    }
                }

                if (onProgress != null)
                {
                    double sec = Math.Max(0.05, sw.ElapsedMilliseconds / 1000.0);
                    onProgress(new TransferProgress
                    {
                        Phase = "downloading",
                        BytesDone = downloaded,
                        TotalBytes = total > 0 ? total : downloaded,
                        BytesPerSec = downloaded / sec,
                        Percent = 100,
                        Detail = FormatBytes(downloaded) + " complete"
                    });
                }
            }
        }

        public static string FetchString(string url)
        {
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
            req.UserAgent = "Resonance-Launcher/1.0";
            req.Accept = "application/vnd.github+json";
            req.Timeout = 20000;
            using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
            using (StreamReader sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
            {
                return sr.ReadToEnd();
            }
        }

        private static bool RunHiddenCommand(string exe, string args, Action<string> log, int timeoutMs)
        {
            try
            {
                var psi = new ProcessStartInfo(exe, args);
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                using (Process p = Process.Start(psi))
                {
                    p.OutputDataReceived += (s, e) => { if (!string.IsNullOrEmpty(e.Data) && log != null) log("  " + e.Data); };
                    p.ErrorDataReceived += (s, e) => { if (!string.IsNullOrEmpty(e.Data) && log != null) log("  " + e.Data); };
                    p.BeginOutputReadLine();
                    p.BeginErrorReadLine();
                    bool exited = p.WaitForExit(timeoutMs);
                    if (!exited)
                    {
                        try { p.Kill(); } catch { }
                        return false;
                    }
                    return p.ExitCode == 0;
                }
            }
            catch (Exception ex)
            {
                if (log != null) log("  Command failed (" + exe + "): " + ex.Message);
                return false;
            }
        }

        private static bool TryWingetInstall(string packageId, Action<string> log, Action<TransferProgress> onProgress)
        {
            string winget = FindOnPath("winget.exe");
            if (string.IsNullOrEmpty(winget)) return false;
            log("Trying winget install " + packageId + " ...");
            if (onProgress != null)
            {
                onProgress(new TransferProgress { Phase = "winget", Percent = -1, Detail = "Installing via winget (" + packageId + ")..." });
            }
            return RunHiddenCommand(
                winget,
                "install --id " + packageId + " -e --silent --accept-source-agreements --accept-package-agreements",
                log,
                300000
            );
        }

        public static bool InstallMissing(DepStatus dep, Action<string> log, Action<TransferProgress> onProgress)
        {
            string binDir = GetLocalBinDir();
            if (!Directory.Exists(binDir)) Directory.CreateDirectory(binDir);
            string tempDir = Path.Combine(Path.GetTempPath(), "resonance-setup-" + Guid.NewGuid().ToString("N").Substring(0, 8));
            Directory.CreateDirectory(tempDir);

            try
            {
                if (dep.Name == "yt-dlp")
                {
                    string target = Path.Combine(binDir, "yt-dlp.exe");
                    log("Downloading latest yt-dlp.exe from GitHub...");
                    try
                    {
                        DownloadFile("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe", target, log, onProgress);
                        if (ExeExists(target))
                        {
                            dep.FoundPath = target;
                            dep.Source = "LOCAL";
                            log("Installed yt-dlp -> " + target);
                            return true;
                        }
                    }
                    catch (Exception ex)
                    {
                        log("Direct yt-dlp download failed: " + ex.Message);
                    }
                    return TryWingetInstall("yt-dlp.yt-dlp", log, onProgress);
                }

                if (dep.Name == "ffmpeg")
                {
                    string zipPath = Path.Combine(tempDir, "ffmpeg.zip");
                    log("Downloading FFmpeg Windows GPL build...");
                    try
                    {
                        DownloadFile("https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip", zipPath, log, onProgress);
                        log("Extracting ffmpeg.exe and ffprobe.exe...");
                        if (onProgress != null) onProgress(new TransferProgress { Phase = "extracting", Percent = -1, Detail = "Extracting ffmpeg.exe..." });
                        using (ZipArchive archive = ZipFile.OpenRead(zipPath))
                        {
                            foreach (ZipArchiveEntry entry in archive.Entries)
                            {
                                string fn = Path.GetFileName(entry.FullName);
                                if (fn.Equals("ffmpeg.exe", StringComparison.OrdinalIgnoreCase) ||
                                    fn.Equals("ffprobe.exe", StringComparison.OrdinalIgnoreCase))
                                {
                                    entry.ExtractToFile(Path.Combine(binDir, fn), true);
                                }
                            }
                        }
                        string target = Path.Combine(binDir, "ffmpeg.exe");
                        if (ExeExists(target))
                        {
                            dep.FoundPath = target;
                            dep.Source = "LOCAL";
                            log("Installed ffmpeg -> " + target);
                            return true;
                        }
                    }
                    catch (Exception ex)
                    {
                        log("Direct FFmpeg download failed: " + ex.Message);
                    }
                    return TryWingetInstall("Gyan.FFmpeg", log, onProgress);
                }

                if (dep.Name == "mpv")
                {
                    log("Resolving latest mpv Windows x64 build from GitHub...");
                    if (onProgress != null) onProgress(new TransferProgress { Phase = "downloading", Percent = -1, Detail = "Querying GitHub latest release..." });
                    try
                    {
                        string json = FetchString("https://api.github.com/repos/shinchiro/mpv-winbuild-cmake/releases/latest");
                        MatchCollection matches = Regex.Matches(json, "\"browser_download_url\"\\s*:\\s*\"([^\"]+mpv-x86_64[^\"]+\\.7z)\"");
                        string chosenUrl = null;
                        foreach (Match m in matches)
                        {
                            string u = m.Groups[1].Value;
                            if (u.IndexOf("v3", StringComparison.OrdinalIgnoreCase) < 0 &&
                                u.IndexOf("debug", StringComparison.OrdinalIgnoreCase) < 0 &&
                                u.IndexOf("dev", StringComparison.OrdinalIgnoreCase) < 0)
                            {
                                chosenUrl = u;
                                break;
                            }
                        }
                        if (chosenUrl == null && matches.Count > 0) chosenUrl = matches[0].Groups[1].Value;

                        if (!string.IsNullOrEmpty(chosenUrl))
                        {
                            string archivePath = Path.Combine(tempDir, "mpv.7z");
                            log("Downloading " + Path.GetFileName(chosenUrl) + "...");
                            DownloadFile(chosenUrl, archivePath, log, onProgress);
                            log("Extracting mpv archive with Windows tar...");
                            if (onProgress != null) onProgress(new TransferProgress { Phase = "extracting", Percent = -1, Detail = "Extracting mpv archive..." });
                            string extractDir = Path.Combine(tempDir, "mpv_out");
                            Directory.CreateDirectory(extractDir);
                            bool ok = RunHiddenCommand("tar.exe", "-xf \"" + archivePath + "\" -C \"" + extractDir + "\"", log, 180000);
                            if (ok)
                            {
                                string[] mpvFiles = Directory.GetFiles(extractDir, "mpv.exe", SearchOption.AllDirectories);
                                if (mpvFiles.Length > 0)
                                {
                                    string mpvRoot = Path.GetDirectoryName(mpvFiles[0]);
                                    foreach (string file in Directory.GetFiles(mpvRoot))
                                    {
                                        string dest = Path.Combine(binDir, Path.GetFileName(file));
                                        File.Copy(file, dest, true);
                                    }
                                    string target = Path.Combine(binDir, "mpv.exe");
                                    if (ExeExists(target))
                                    {
                                        dep.FoundPath = target;
                                        dep.Source = "LOCAL";
                                        log("Installed mpv -> " + target);
                                        return true;
                                    }
                                }
                            }
                        }
                    }
                    catch (Exception ex)
                    {
                        log("Direct mpv download failed: " + ex.Message);
                    }
                    return TryWingetInstall("shinchiro.mpv", log, onProgress);
                }

                if (dep.Name == "node")
                {
                    string nodeDir = GetLocalNodeDir();
                    string zipPath = Path.Combine(tempDir, "node.zip");
                    log("Downloading portable Node.js v22 LTS...");
                    try
                    {
                        DownloadFile("https://nodejs.org/dist/v22.17.0/node-v22.17.0-win-x64.zip", zipPath, log, onProgress);
                        log("Extracting Node.js...");
                        if (onProgress != null) onProgress(new TransferProgress { Phase = "extracting", Percent = -1, Detail = "Extracting Node.js..." });
                        string extractDir = Path.Combine(tempDir, "node_out");
                        ZipFile.ExtractToDirectory(zipPath, extractDir);
                        string[] nodeFiles = Directory.GetFiles(extractDir, "node.exe", SearchOption.AllDirectories);
                        if (nodeFiles.Length > 0)
                        {
                            string srcRoot = Path.GetDirectoryName(nodeFiles[0]);
                            if (!Directory.Exists(nodeDir)) Directory.CreateDirectory(nodeDir);
                            CopyDirectory(srcRoot, nodeDir);
                            string target = Path.Combine(nodeDir, "node.exe");
                            if (ExeExists(target))
                            {
                                dep.FoundPath = target;
                                dep.Source = "LOCAL";
                                log("Installed Node.js -> " + target);
                                return true;
                            }
                        }
                    }
                    catch (Exception ex)
                    {
                        log("Direct Node.js download failed: " + ex.Message);
                    }
                    return TryWingetInstall("OpenJS.NodeJS.LTS", log, onProgress);
                }
            }
            finally
            {
                try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, true); } catch { }
            }
            return false;
        }

        private static void CopyDirectory(string sourceDir, string destDir)
        {
            Directory.CreateDirectory(destDir);
            foreach (string file in Directory.GetFiles(sourceDir))
            {
                File.Copy(file, Path.Combine(destDir, Path.GetFileName(file)), true);
            }
            foreach (string dir in Directory.GetDirectories(sourceDir))
            {
                CopyDirectory(dir, Path.Combine(destDir, Path.GetFileName(dir)));
            }
        }
    }

    internal class FirstRunForm : Form
    {
        private readonly List<DepStatus> _deps;
        private readonly Dictionary<string, Label> _rowBadges = new Dictionary<string, Label>(StringComparer.OrdinalIgnoreCase);
        private readonly Dictionary<string, Label> _rowDetails = new Dictionary<string, Label>(StringComparer.OrdinalIgnoreCase);
        private readonly TextBox _logBox;
        private readonly HardwareProgressBar _progressBar;
        private readonly Label _statusLabel;
        private readonly Label _telemetryLabel;
        private readonly Button _actionBtn;
        private readonly Button _cancelBtn;
        private bool _installing;
        public bool SetupSucceeded;

        public FirstRunForm(List<DepStatus> deps)
        {
            _deps = deps;
            this.Text = "Resonance — First-Run Dependency Setup";
            this.Size = new Size(620, 468);
            this.StartPosition = FormStartPosition.CenterScreen;
            this.FormBorderStyle = FormBorderStyle.FixedDialog;
            this.MaximizeBox = false;
            this.BackColor = Theme.BgCanvas;
            this.ForeColor = Theme.TextPrimary;
            this.Font = new Font("Segoe UI", 9.5f);

            try { this.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            var title = new Label
            {
                Text = "RESONANCE  //  FIRST-RUN ENVIRONMENT CHECK",
                Location = new Point(22, 18),
                Size = new Size(560, 24),
                Font = new Font("Consolas", 11f, FontStyle.Bold),
                ForeColor = Theme.TextPrimary
            };

            var subtitle = new Label
            {
                Text = "Tools already found on your system PATH are preserved and skipped. Only missing components will be downloaded locally.",
                Location = new Point(22, 44),
                Size = new Size(560, 34),
                ForeColor = Theme.TextSecondary
            };

            var listPanel = new Panel
            {
                Location = new Point(22, 86),
                Size = new Size(560, 120),
                BackColor = Theme.BgPanel,
                BorderStyle = BorderStyle.FixedSingle
            };

            int y = 12;
            foreach (DepStatus d in _deps)
            {
                bool found = d.Source != "MISSING";
                var rowName = new Label
                {
                    Text = d.Name.ToUpperInvariant(),
                    Location = new Point(12, y),
                    Size = new Size(80, 20),
                    Font = new Font("Consolas", 9.5f, FontStyle.Bold),
                    ForeColor = Theme.TextPrimary
                };
                var rowBadge = new Label
                {
                    Text = found ? ("FOUND (" + d.Source + ") — SKIP") : "MISSING — WILL INSTALL",
                    Location = new Point(96, y),
                    Size = new Size(192, 20),
                    Font = new Font("Consolas", 8.8f, FontStyle.Bold),
                    ForeColor = found ? Theme.SignalGreen : Theme.Accent
                };
                var rowDetail = new Label
                {
                    Text = found ? d.FoundPath : (string.IsNullOrEmpty(d.Note) ? "Queued for local download" : d.Note),
                    Location = new Point(292, y),
                    Size = new Size(256, 20),
                    AutoEllipsis = true,
                    Font = new Font("Consolas", 8.5f),
                    ForeColor = Theme.TextSecondary
                };
                _rowBadges[d.Name] = rowBadge;
                _rowDetails[d.Name] = rowDetail;
                listPanel.Controls.Add(rowName);
                listPanel.Controls.Add(rowBadge);
                listPanel.Controls.Add(rowDetail);
                y += 25;
            }

            _statusLabel = new Label
            {
                Text = "Ready to download missing dependencies.",
                Location = new Point(22, 218),
                Size = new Size(340, 20),
                AutoEllipsis = true,
                ForeColor = Theme.TextPrimary
            };

            _telemetryLabel = new Label
            {
                Text = "0%",
                Location = new Point(366, 218),
                Size = new Size(216, 20),
                TextAlign = ContentAlignment.MiddleRight,
                Font = new Font("Consolas", 9f, FontStyle.Bold),
                ForeColor = Theme.Accent
            };

            _progressBar = new HardwareProgressBar
            {
                Location = new Point(22, 242),
                Size = new Size(560, 14)
            };

            _logBox = new TextBox
            {
                Location = new Point(22, 266),
                Size = new Size(560, 102),
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                BackColor = Theme.BgInset,
                ForeColor = Theme.TextSecondary,
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 8.5f)
            };

            _actionBtn = new Button
            {
                Text = "Install Missing & Launch",
                Location = new Point(392, 382),
                Size = new Size(190, 34),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.Accent,
                ForeColor = Color.White,
                Font = new Font("Segoe UI", 9.5f, FontStyle.Bold),
                Cursor = Cursors.Hand
            };
            _actionBtn.FlatAppearance.BorderSize = 0;
            _actionBtn.Click += OnInstallClick;

            _cancelBtn = new Button
            {
                Text = "Cancel",
                Location = new Point(294, 382),
                Size = new Size(90, 34),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.BgElevated,
                ForeColor = Theme.TextPrimary,
                Cursor = Cursors.Hand
            };
            _cancelBtn.FlatAppearance.BorderColor = Theme.Border;
            _cancelBtn.Click += (s, e) => { this.DialogResult = DialogResult.Cancel; this.Close(); };

            this.Controls.Add(title);
            this.Controls.Add(subtitle);
            this.Controls.Add(listPanel);
            this.Controls.Add(_statusLabel);
            this.Controls.Add(_telemetryLabel);
            this.Controls.Add(_progressBar);
            this.Controls.Add(_logBox);
            this.Controls.Add(_actionBtn);
            this.Controls.Add(_cancelBtn);
        }

        private void AppendLog(string msg)
        {
            if (this.IsDisposed) return;
            if (this.InvokeRequired) { this.BeginInvoke(new Action<string>(AppendLog), msg); return; }
            _logBox.AppendText(msg + Environment.NewLine);
        }

        private void UpdateRow(string depName, string badge, Color badgeColor, string detail)
        {
            if (this.IsDisposed) return;
            if (this.InvokeRequired) { this.BeginInvoke(new Action<string, string, Color, string>(UpdateRow), depName, badge, badgeColor, detail); return; }
            Label b;
            if (_rowBadges.TryGetValue(depName, out b))
            {
                b.Text = badge;
                b.ForeColor = badgeColor;
            }
            Label d;
            if (detail != null && _rowDetails.TryGetValue(depName, out d))
            {
                d.Text = detail;
            }
        }

        private void UpdateProgressUI(string statusText, string telemetryText, int pct, bool indeterminate)
        {
            if (this.IsDisposed) return;
            if (this.InvokeRequired) { this.BeginInvoke(new Action<string, string, int, bool>(UpdateProgressUI), statusText, telemetryText, pct, indeterminate); return; }
            if (statusText != null) _statusLabel.Text = statusText;
            if (telemetryText != null) _telemetryLabel.Text = telemetryText;
            _progressBar.SetProgress(pct < 0 ? 0 : pct, indeterminate);
        }

        private void OnInstallClick(object sender, EventArgs e)
        {
            if (_installing) return;
            _installing = true;
            _actionBtn.Enabled = false;
            _cancelBtn.Enabled = false;

            ThreadPool.QueueUserWorkItem(state =>
            {
                int totalMissing = 0;
                foreach (DepStatus d in _deps) if (d.Source == "MISSING") totalMissing++;
                int stepIdx = 0;
                bool allOk = true;

                foreach (DepStatus dep in _deps)
                {
                    if (dep.Source != "MISSING")
                    {
                        AppendLog("[SKIP] " + dep.Name + " already present at " + dep.FoundPath);
                        continue;
                    }

                    stepIdx++;
                    string stepPrefix = "Installing " + dep.Name + " (" + stepIdx + "/" + totalMissing + ")";
                    UpdateRow(dep.Name, "DOWNLOADING...", Theme.Accent, "Connecting...");
                    UpdateProgressUI(stepPrefix + " — Connecting...", "0%", 0, true);
                    AppendLog("[INSTALL] " + dep.Name + " missing from PATH — starting download...");

                    bool ok = DepManager.InstallMissing(dep, AppendLog, tp =>
                    {
                        string speedStr = DepManager.FormatSpeed(tp.BytesPerSec);
                        if (tp.Phase == "extracting")
                        {
                            UpdateRow(dep.Name, "EXTRACTING...", Theme.Accent, tp.Detail);
                            UpdateProgressUI(stepPrefix + " — " + tp.Detail, "EXTRACTING", 0, true);
                        }
                        else if (tp.Phase == "winget")
                        {
                            UpdateRow(dep.Name, "WINGET...", Theme.Accent, tp.Detail);
                            UpdateProgressUI(stepPrefix + " — " + tp.Detail, "WINGET", 0, true);
                        }
                        else if (tp.Percent >= 0)
                        {
                            string badgeTxt = "DOWNLOADING " + tp.Percent + "%";
                            string detailTxt = tp.Detail + (string.IsNullOrEmpty(speedStr) ? "" : ("  ·  " + speedStr));
                            string teleTxt = tp.Percent + "%" + (string.IsNullOrEmpty(speedStr) ? "" : ("  ·  " + speedStr));
                            UpdateRow(dep.Name, badgeTxt, Theme.Accent, detailTxt);
                            UpdateProgressUI(stepPrefix + " — " + tp.Detail, teleTxt, tp.Percent, false);
                        }
                        else
                        {
                            string detailTxt = tp.Detail + (string.IsNullOrEmpty(speedStr) ? "" : ("  ·  " + speedStr));
                            UpdateRow(dep.Name, "DOWNLOADING...", Theme.Accent, detailTxt);
                            UpdateProgressUI(stepPrefix + " — " + tp.Detail, speedStr, 0, true);
                        }
                    });

                    if (!ok)
                    {
                        allOk = false;
                        UpdateRow(dep.Name, "FAILED", Theme.Danger, "See log below");
                        AppendLog("[ERROR] Failed to install " + dep.Name + ". Please check internet connection or install manually.");
                    }
                    else
                    {
                        UpdateRow(dep.Name, "INSTALLED (LOCAL)", Theme.SignalGreen, dep.FoundPath ?? "Ready");
                        UpdateProgressUI(stepPrefix + " — Complete", "100%", 100, false);
                        AppendLog("[OK] " + dep.Name + " ready.");
                    }
                }

                this.BeginInvoke(new Action(() =>
                {
                    _installing = false;
                    if (allOk)
                    {
                        SetupSucceeded = true;
                        UpdateProgressUI("All dependencies ready! Launching Resonance...", "100%", 100, false);
                        this.DialogResult = DialogResult.OK;
                        this.Close();
                    }
                    else
                    {
                        UpdateProgressUI("Some dependencies failed to install. See log below.", "ERROR", 0, false);
                        _actionBtn.Text = "Retry";
                        _actionBtn.Enabled = true;
                        _cancelBtn.Enabled = true;
                    }
                }));
            });
        }
    }

    internal class ApiKeyDialog : Form
    {
        private readonly TextBox _keyBox;
        public string ApiKey { get; private set; }

        public ApiKeyDialog(string existing)
        {
            this.Text = "Resonance — Gemini API Key";
            this.Size = new Size(470, 200);
            this.StartPosition = FormStartPosition.CenterScreen;
            this.FormBorderStyle = FormBorderStyle.FixedDialog;
            this.MaximizeBox = false;
            this.MinimizeBox = false;
            this.BackColor = Theme.BgCanvas;
            this.ForeColor = Theme.TextPrimary;
            this.Font = new Font("Segoe UI", 9.5f);

            var lbl = new Label
            {
                Text = "Enter your Google Gemini API key to enable AI Curator (stored locally in .env):",
                Location = new Point(20, 18),
                Size = new Size(415, 34),
                ForeColor = Theme.TextSecondary
            };

            _keyBox = new TextBox
            {
                Location = new Point(20, 60),
                Size = new Size(415, 26),
                BackColor = Theme.BgInset,
                ForeColor = Theme.TextPrimary,
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 9.5f),
                Text = existing ?? ""
            };

            var saveBtn = new Button
            {
                Text = "Save & Restart",
                Location = new Point(305, 108),
                Size = new Size(130, 32),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.Accent,
                ForeColor = Color.White,
                Font = new Font("Segoe UI", 9.5f, FontStyle.Bold),
                Cursor = Cursors.Hand
            };
            saveBtn.FlatAppearance.BorderSize = 0;
            saveBtn.Click += (s, e) => { ApiKey = _keyBox.Text.Trim(); this.DialogResult = DialogResult.OK; this.Close(); };

            var cancelBtn = new Button
            {
                Text = "Cancel",
                Location = new Point(215, 108),
                Size = new Size(82, 32),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.BgElevated,
                ForeColor = Theme.TextPrimary,
                Cursor = Cursors.Hand
            };
            cancelBtn.FlatAppearance.BorderColor = Theme.Border;
            cancelBtn.Click += (s, e) => { this.DialogResult = DialogResult.Cancel; this.Close(); };

            this.Controls.Add(lbl);
            this.Controls.Add(_keyBox);
            this.Controls.Add(saveBtn);
            this.Controls.Add(cancelBtn);
        }
    }

    internal class ResonanceAppContext : ApplicationContext
    {
        private readonly NotifyIcon _tray;
        private Process _serverProc;
        private readonly int _port;
        private readonly bool _noBrowser;
        private readonly string _appDir;
        private bool _exiting;

        public ResonanceAppContext(bool noBrowser)
        {
            _noBrowser = noBrowser;
            _appDir = DepManager.GetAppDir();
            _port = ReadPortFromEnv(_appDir);

            Icon appIcon = null;
            try { appIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
            if (appIcon == null) appIcon = SystemIcons.Application;

            var menu = new ContextMenuStrip();
            menu.Items.Add("Open Resonance (http://localhost:" + _port + ")", null, (s, e) => OpenBrowser());
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("Check Dependencies (PATH)", null, (s, e) => ShowDepsStatus());
            menu.Items.Add("Configure Gemini API Key...", null, (s, e) => ConfigureApiKey());
            menu.Items.Add("Open App Folder", null, (s, e) => OpenFolder());
            menu.Items.Add("Restart Server", null, (s, e) => RestartServer());
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("Exit Resonance", null, (s, e) => ExitApp());

            _tray = new NotifyIcon
            {
                Icon = appIcon,
                Text = "Resonance Music Player (localhost:" + _port + ")",
                ContextMenuStrip = menu,
                Visible = true
            };
            _tray.DoubleClick += (s, e) => OpenBrowser();

            StartServerAndOpen();
        }

        private static int ReadPortFromEnv(string appDir)
        {
            string envPort = Environment.GetEnvironmentVariable("PORT");
            int parsed;
            if (!string.IsNullOrEmpty(envPort) && int.TryParse(envPort, out parsed) && parsed > 0) return parsed;
            string envFile = Path.Combine(appDir, ".env");
            if (File.Exists(envFile))
            {
                try
                {
                    foreach (string line in File.ReadAllLines(envFile))
                    {
                        string t = line.Trim();
                        if (t.StartsWith("PORT="))
                        {
                            if (int.TryParse(t.Substring(5).Trim().Trim('"'), out parsed) && parsed > 0) return parsed;
                        }
                    }
                }
                catch { }
            }
            return 3000;
        }

        private string ReadGeminiKey()
        {
            string envFile = Path.Combine(_appDir, ".env");
            if (!File.Exists(envFile)) return "";
            try
            {
                foreach (string line in File.ReadAllLines(envFile))
                {
                    string t = line.Trim();
                    if (t.StartsWith("GEMINI_API_KEY="))
                    {
                        return t.Substring("GEMINI_API_KEY=".Length).Trim().Trim('"');
                    }
                }
            }
            catch { }
            return "";
        }

        private void WriteGeminiKey(string key)
        {
            string envFile = Path.Combine(_appDir, ".env");
            var lines = new List<string>();
            bool replaced = false;
            if (File.Exists(envFile))
            {
                foreach (string line in File.ReadAllLines(envFile))
                {
                    if (line.Trim().StartsWith("GEMINI_API_KEY="))
                    {
                        lines.Add("GEMINI_API_KEY=" + key);
                        replaced = true;
                    }
                    else
                    {
                        lines.Add(line);
                    }
                }
            }
            if (!replaced) lines.Add("GEMINI_API_KEY=" + key);
            File.WriteAllLines(envFile, lines.ToArray(), new UTF8Encoding(false));
        }

        private void StartServerAndOpen()
        {
            StopServer();
            List<DepStatus> deps = DepManager.CheckAll();
            DepStatus nodeDep = deps.Find(d => d.Name == "node");
            string nodeExe = (nodeDep != null && !string.IsNullOrEmpty(nodeDep.FoundPath)) ? nodeDep.FoundPath : "node.exe";
            string serverJs = Path.Combine(_appDir, "src", "server.js");

            if (!File.Exists(serverJs))
            {
                MessageBox.Show(
                    "Could not find src\\server.js in:\n" + _appDir,
                    "Resonance — Missing Application Files",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error
                );
                ExitApp();
                return;
            }

            var psi = new ProcessStartInfo(nodeExe, "\"" + serverJs + "\"");
            psi.WorkingDirectory = _appDir;
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;

            string existingPath = string.Join(";", DepManager.GetSystemPathDirs().ToArray());
            string localBin = DepManager.GetLocalBinDir();
            string localNode = DepManager.GetLocalNodeDir();
            psi.EnvironmentVariables["PATH"] = existingPath + ";" + localBin + ";" + localNode;

            try
            {
                _serverProc = Process.Start(psi);
                _serverProc.BeginOutputReadLine();
                _serverProc.BeginErrorReadLine();
            }
            catch (Exception ex)
            {
                MessageBox.Show("Failed to start Resonance server:\n" + ex.Message, "Resonance", MessageBoxButtons.OK, MessageBoxIcon.Error);
                ExitApp();
                return;
            }

            ThreadPool.QueueUserWorkItem(state =>
            {
                bool ready = WaitForServerReady(30000);
                if (ready && !_exiting)
                {
                    if (!_noBrowser) OpenBrowser();
                    try
                    {
                        _tray.ShowBalloonTip(2500, "Resonance Running", "Streaming at http://localhost:" + _port + " (right-click tray icon to exit).", ToolTipIcon.Info);
                    }
                    catch { }
                }
                else if (!_exiting)
                {
                    MessageBox.Show(
                        "Resonance server did not respond on port " + _port + " within 30 seconds.\nCheck if another app is using port " + _port + ".",
                        "Resonance",
                        MessageBoxButtons.OK,
                        MessageBoxIcon.Warning
                    );
                }
            });
        }

        private bool WaitForServerReady(int timeoutMs)
        {
            Stopwatch sw = Stopwatch.StartNew();
            string url = "http://127.0.0.1:" + _port + "/api/status";
            while (sw.ElapsedMilliseconds < timeoutMs && !_exiting)
            {
                if (_serverProc != null && _serverProc.HasExited) return false;
                try
                {
                    HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
                    req.Timeout = 1500;
                    using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                    {
                        if ((int)resp.StatusCode == 200) return true;
                    }
                }
                catch { }
                Thread.Sleep(350);
            }
            return false;
        }

        private void OpenBrowser()
        {
            try { Process.Start("http://localhost:" + _port); } catch { }
        }

        private void OpenFolder()
        {
            try { Process.Start("explorer.exe", _appDir); } catch { }
        }

        private void ShowDepsStatus()
        {
            List<DepStatus> deps = DepManager.CheckAll();
            var sb = new StringBuilder();
            sb.AppendLine("Resonance Dependency Resolution (PATH checked first):");
            sb.AppendLine();
            foreach (DepStatus d in deps)
            {
                sb.AppendFormat("{0,-8} [{1}] {2}\r\n", d.Name, d.Source, d.FoundPath ?? "Not found");
            }
            MessageBox.Show(sb.ToString(), "Resonance — Dependencies", MessageBoxButtons.OK, MessageBoxIcon.Information);
        }

        private void ConfigureApiKey()
        {
            using (var dlg = new ApiKeyDialog(ReadGeminiKey()))
            {
                if (dlg.ShowDialog() == DialogResult.OK)
                {
                    WriteGeminiKey(dlg.ApiKey);
                    RestartServer();
                }
            }
        }

        private void RestartServer()
        {
            StartServerAndOpen();
        }

        private void StopServer()
        {
            if (_serverProc == null) return;
            try
            {
                try
                {
                    HttpWebRequest req = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + _port + "/api/stop");
                    req.Method = "POST";
                    req.Timeout = 1200;
                    using (req.GetResponse()) { }
                }
                catch { }

                if (!_serverProc.HasExited)
                {
                    try
                    {
                        var tk = new ProcessStartInfo("taskkill", "/PID " + _serverProc.Id + " /T /F");
                        tk.UseShellExecute = false;
                        tk.CreateNoWindow = true;
                        using (Process p = Process.Start(tk)) { p.WaitForExit(3000); }
                    }
                    catch
                    {
                        try { _serverProc.Kill(); } catch { }
                    }
                }
            }
            catch { }
            finally
            {
                try { _serverProc.Dispose(); } catch { }
                _serverProc = null;
            }
        }

        private void ExitApp()
        {
            _exiting = true;
            StopServer();
            _tray.Visible = false;
            _tray.Dispose();
            ExitThread();
        }
    }

    internal static class Program
    {
        [STAThread]
        static int Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);

            bool checkDepsOnly = false;
            bool noBrowser = false;
            foreach (string a in args)
            {
                if (a.Equals("--check-deps", StringComparison.OrdinalIgnoreCase)) checkDepsOnly = true;
                if (a.Equals("--no-browser", StringComparison.OrdinalIgnoreCase)) noBrowser = true;
            }

            if (checkDepsOnly)
            {
                List<DepStatus> statusList = DepManager.CheckAll();
                bool anyMissing = false;
                var sb = new StringBuilder();
                sb.Append("{\"ok\":true,\"deps\":[");
                for (int i = 0; i < statusList.Count; i++)
                {
                    DepStatus d = statusList[i];
                    if (d.Source == "MISSING") anyMissing = true;
                    if (i > 0) sb.Append(",");
                    sb.AppendFormat(
                        "{{\"name\":\"{0}\",\"source\":\"{1}\",\"path\":{2}}}",
                        EscapeJson(d.Name),
                        EscapeJson(d.Source),
                        d.FoundPath == null ? "null" : ("\"" + EscapeJson(d.FoundPath) + "\"")
                    );
                }
                sb.Append("],\"allPresent\":");
                sb.Append(anyMissing ? "false" : "true");
                sb.Append("}");

                string outFile = null;
                foreach (string a in args)
                {
                    if (a.StartsWith("--out=", StringComparison.OrdinalIgnoreCase)) outFile = a.Substring(6);
                }
                if (!string.IsNullOrEmpty(outFile))
                {
                    File.WriteAllText(outFile, sb.ToString(), new UTF8Encoding(false));
                }
                else
                {
                    Console.WriteLine(sb.ToString());
                }
                return anyMissing ? 2 : 0;
            }

            bool createdNew;
            using (var mutex = new Mutex(true, "Local\\ResonanceMusicPlayerSingleInstance", out createdNew))
            {
                if (!createdNew)
                {
                    try { Process.Start("http://localhost:3000"); } catch { }
                    return 0;
                }

                List<DepStatus> deps = DepManager.CheckAll();
                bool needsInstall = false;
                foreach (DepStatus d in deps)
                {
                    if (d.Source == "MISSING") { needsInstall = true; break; }
                }

                if (needsInstall)
                {
                    using (var form = new FirstRunForm(deps))
                    {
                        if (form.ShowDialog() != DialogResult.OK || !form.SetupSucceeded)
                        {
                            return 1;
                        }
                    }
                }

                Application.Run(new ResonanceAppContext(noBrowser));
                return 0;
            }
        }

        private static string EscapeJson(string s)
        {
            if (s == null) return "";
            return s.Replace("\\", "\\\\").Replace("\"", "\\\"");
        }
    }
}
