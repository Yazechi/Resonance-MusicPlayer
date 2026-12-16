using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows.Forms;

namespace ResonanceInstaller
{
    internal static class Theme
    {
        public static readonly Color BgCanvas = Color.FromArgb(13, 14, 16);
        public static readonly Color BgPanel = Color.FromArgb(20, 21, 24);
        public static readonly Color BgElevated = Color.FromArgb(28, 30, 34);
        public static readonly Color BgInset = Color.FromArgb(8, 9, 11);
        public static readonly Color Border = Color.FromArgb(36, 38, 43);
        public static readonly Color TextPrimary = Color.FromArgb(241, 242, 244);
        public static readonly Color TextSecondary = Color.FromArgb(142, 147, 158);
        public static readonly Color Accent = Color.FromArgb(255, 79, 23);
        public static readonly Color SignalGreen = Color.FromArgb(34, 197, 94);
    }

    internal static class PathProbe
    {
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

        public static string FindOnPath(string exeName)
        {
            string[] sources = new string[]
            {
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.Process),
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.User),
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.Machine)
            };
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (string raw in sources)
            {
                if (string.IsNullOrEmpty(raw)) continue;
                foreach (string part in raw.Split(';'))
                {
                    string p = (part ?? "").Trim().Trim('"');
                    if (string.IsNullOrEmpty(p)) continue;
                    try { p = Environment.ExpandEnvironmentVariables(p); } catch { }
                    if (!seen.Add(p)) continue;
                    string candidate = Path.Combine(p, exeName);
                    if (ExeExists(candidate)) return candidate;
                }
            }
            return null;
        }
    }

    internal static class InstallerCore
    {
        public static readonly string[] PreservedUserFiles = new string[]
        {
            ".env",
            "playlists.json",
            "favorites.json",
            "listening-history.json",
            "hot-cues.json",
            "track-audio-memory.json",
            "track-features.json",
            "local-library.json",
            "lore-cache.json",
            "feature-settings.json",
            "offline-index.json"
        };

        public static bool InstallTo(string targetDir, string geminiKey, bool createDesktop, bool createStartMenu, Action<string> log, Action<int> progress)
        {
            Directory.CreateDirectory(targetDir);

            // Preserve user data files during upgrades
            var preserved = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (string pf in PreservedUserFiles)
            {
                if (File.Exists(Path.Combine(targetDir, pf))) preserved.Add(pf);
            }

            Assembly asm = Assembly.GetExecutingAssembly();
            Stream resStream = asm.GetManifestResourceStream("ResonanceApp.zip");
            if (resStream == null)
            {
                if (log != null) log("[ERROR] Embedded ResonanceApp.zip resource not found.");
                return false;
            }

            if (log != null) log("Extracting Resonance v1.1.1 to " + targetDir + " ...");
            using (resStream)
            using (ZipArchive archive = new ZipArchive(resStream, ZipArchiveMode.Read))
            {
                int total = archive.Entries.Count;
                int done = 0;
                foreach (ZipArchiveEntry entry in archive.Entries)
                {
                    done++;
                    if (progress != null && total > 0) progress((done * 85) / total);

                    string rel = entry.FullName.Replace('/', '\\').TrimStart('\\');
                    if (string.IsNullOrEmpty(rel)) continue;

                    // Prevent path traversal
                    string fullDest = Path.GetFullPath(Path.Combine(targetDir, rel));
                    string rootFull = Path.GetFullPath(targetDir).TrimEnd('\\') + "\\";
                    if (!fullDest.StartsWith(rootFull, StringComparison.OrdinalIgnoreCase)) continue;

                    if (entry.FullName.EndsWith("/") || entry.FullName.EndsWith("\\"))
                    {
                        Directory.CreateDirectory(fullDest);
                        continue;
                    }

                    if (preserved.Contains(rel))
                    {
                        if (log != null) log("Preserving existing user file: " + rel);
                        continue;
                    }

                    string parent = Path.GetDirectoryName(fullDest);
                    if (!Directory.Exists(parent)) Directory.CreateDirectory(parent);
                    entry.ExtractToFile(fullDest, true);
                }
            }

            // Write .env only if user entered a key and .env wasn't already configured
            if (!string.IsNullOrEmpty(geminiKey))
            {
                string envPath = Path.Combine(targetDir, ".env");
                if (!File.Exists(envPath))
                {
                    File.WriteAllText(envPath, "GEMINI_API_KEY=" + geminiKey.Trim() + Environment.NewLine, new UTF8Encoding(false));
                    if (log != null) log("Saved GEMINI_API_KEY to .env");
                }
            }

            // Write clean Uninstall.cmd helper
            string uninstallPath = Path.Combine(targetDir, "Uninstall-Resonance.cmd");
            string uninstallScript =
                "@echo off\r\n" +
                "echo Removing Resonance shortcuts and installation...\r\n" +
                "taskkill /IM Resonance.exe /F >nul 2>&1\r\n" +
                "del /Q \"%USERPROFILE%\\Desktop\\Resonance.lnk\" >nul 2>&1\r\n" +
                "rmdir /S /Q \"%APPDATA%\\Microsoft\\Windows\\Start Menu\\Programs\\Resonance\" >nul 2>&1\r\n" +
                "echo Shortcuts removed. Delete \"%~dp0\" manually if you also want to remove playlists and history.\r\n" +
                "pause\r\n";
            File.WriteAllText(uninstallPath, uninstallScript, Encoding.ASCII);

            string launcherExe = Path.Combine(targetDir, "Resonance.exe");
            if (progress != null) progress(92);

            if (createDesktop)
            {
                string desktopLnk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "Resonance.lnk");
                CreateShortcut(desktopLnk, launcherExe, targetDir, "Resonance Music Player");
                if (log != null) log("Created Desktop shortcut.");
            }

            if (createStartMenu)
            {
                string smFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "Resonance");
                Directory.CreateDirectory(smFolder);
                CreateShortcut(Path.Combine(smFolder, "Resonance.lnk"), launcherExe, targetDir, "Resonance Music Player");
                CreateShortcut(Path.Combine(smFolder, "Uninstall Resonance.lnk"), uninstallPath, targetDir, "Uninstall Resonance");
                if (log != null) log("Created Start Menu shortcuts.");
            }

            if (progress != null) progress(100);
            if (log != null) log("Installation complete.");
            return File.Exists(launcherExe);
        }

        private static void CreateShortcut(string lnkPath, string targetPath, string workDir, string description)
        {
            try
            {
                // Use WScript.Shell COM via late binding — zero extra COM interop DLLs needed
                Type shellType = Type.GetTypeFromProgID("WScript.Shell");
                if (shellType == null) return;
                object shell = Activator.CreateInstance(shellType);
                object shortcut = shellType.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, shell, new object[] { lnkPath });
                Type scType = shortcut.GetType();
                scType.InvokeMember("TargetPath", BindingFlags.SetProperty, null, shortcut, new object[] { targetPath });
                scType.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, shortcut, new object[] { workDir });
                scType.InvokeMember("Description", BindingFlags.SetProperty, null, shortcut, new object[] { description });
                if (targetPath.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
                {
                    scType.InvokeMember("IconLocation", BindingFlags.SetProperty, null, shortcut, new object[] { targetPath + ",0" });
                }
                scType.InvokeMember("Save", BindingFlags.InvokeMethod, null, shortcut, null);
            }
            catch { }
        }
    }

    internal class InstallerForm : Form
    {
        private readonly TextBox _dirBox;
        private readonly TextBox _apiKeyBox;
        private readonly CheckBox _chkDesktop;
        private readonly CheckBox _chkStartMenu;
        private readonly CheckBox _chkLaunch;
        private readonly ProgressBar _progressBar;
        private readonly TextBox _logBox;
        private readonly Button _installBtn;
        private readonly Button _closeBtn;
        private bool _running;

        public InstallerForm()
        {
            this.Text = "Resonance v1.1.1 — Windows Installer";
            this.Size = new Size(580, 520);
            this.StartPosition = FormStartPosition.CenterScreen;
            this.FormBorderStyle = FormBorderStyle.FixedDialog;
            this.MaximizeBox = false;
            this.BackColor = Theme.BgCanvas;
            this.ForeColor = Theme.TextPrimary;
            this.Font = new Font("Segoe UI", 9.5f);

            try { this.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            var header = new Label
            {
                Text = "RESONANCE  //  INSTALLER  v1.1.1",
                Location = new Point(22, 18),
                Size = new Size(520, 24),
                Font = new Font("Consolas", 11.5f, FontStyle.Bold),
                ForeColor = Theme.TextPrimary
            };

            var sub = new Label
            {
                Text = "Installs Resonance for your user account (no admin rights required). On first launch, Resonance checks PATH first and only downloads missing media tools.",
                Location = new Point(22, 44),
                Size = new Size(520, 34),
                ForeColor = Theme.TextSecondary
            };

            // Pre-flight PATH check card
            var pathPanel = new Panel
            {
                Location = new Point(22, 84),
                Size = new Size(520, 108),
                BackColor = Theme.BgPanel,
                BorderStyle = BorderStyle.FixedSingle
            };

            string[][] tools = new string[][]
            {
                new string[] { "NODE", "node.exe" },
                new string[] { "YT-DLP", "yt-dlp.exe" },
                new string[] { "MPV", "mpv.exe" },
                new string[] { "FFMPEG", "ffmpeg.exe" }
            };
            int y = 8;
            foreach (string[] t in tools)
            {
                string found = PathProbe.FindOnPath(t[1]);
                bool ok = !string.IsNullOrEmpty(found);
                pathPanel.Controls.Add(new Label
                {
                    Text = t[0],
                    Location = new Point(12, y),
                    Size = new Size(76, 20),
                    Font = new Font("Consolas", 9f, FontStyle.Bold),
                    ForeColor = Theme.TextPrimary
                });
                pathPanel.Controls.Add(new Label
                {
                    Text = ok ? "FOUND ON PATH (NO DOWNLOAD)" : "NOT ON PATH (INSTALLS ON FIRST RUN)",
                    Location = new Point(92, y),
                    Size = new Size(416, 20),
                    Font = new Font("Consolas", 8.5f, FontStyle.Bold),
                    ForeColor = ok ? Theme.SignalGreen : Theme.Accent
                });
                y += 23;
            }

            var dirLbl = new Label
            {
                Text = "Install Directory:",
                Location = new Point(22, 202),
                Size = new Size(140, 18),
                ForeColor = Theme.TextSecondary
            };

            string defaultDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Resonance");
            _dirBox = new TextBox
            {
                Location = new Point(22, 222),
                Size = new Size(432, 24),
                BackColor = Theme.BgInset,
                ForeColor = Theme.TextPrimary,
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 9f),
                Text = defaultDir
            };

            var browseBtn = new Button
            {
                Text = "Browse...",
                Location = new Point(462, 221),
                Size = new Size(80, 26),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.BgElevated,
                ForeColor = Theme.TextPrimary,
                Cursor = Cursors.Hand
            };
            browseBtn.FlatAppearance.BorderColor = Theme.Border;
            browseBtn.Click += (s, e) =>
            {
                using (var fbd = new FolderBrowserDialog { SelectedPath = _dirBox.Text })
                {
                    if (fbd.ShowDialog() == DialogResult.OK) _dirBox.Text = fbd.SelectedPath;
                }
            };

            var keyLbl = new Label
            {
                Text = "Gemini API Key (optional — can also be set later from the tray icon):",
                Location = new Point(22, 254),
                Size = new Size(520, 18),
                ForeColor = Theme.TextSecondary
            };

            _apiKeyBox = new TextBox
            {
                Location = new Point(22, 274),
                Size = new Size(520, 24),
                BackColor = Theme.BgInset,
                ForeColor = Theme.TextPrimary,
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 9f)
            };

            _chkDesktop = new CheckBox
            {
                Text = "Create Desktop shortcut",
                Location = new Point(22, 306),
                Size = new Size(170, 22),
                Checked = true,
                ForeColor = Theme.TextPrimary
            };
            _chkStartMenu = new CheckBox
            {
                Text = "Create Start Menu shortcut",
                Location = new Point(200, 306),
                Size = new Size(180, 22),
                Checked = true,
                ForeColor = Theme.TextPrimary
            };
            _chkLaunch = new CheckBox
            {
                Text = "Launch Resonance",
                Location = new Point(390, 306),
                Size = new Size(155, 22),
                Checked = true,
                ForeColor = Theme.TextPrimary
            };

            _progressBar = new ProgressBar
            {
                Location = new Point(22, 336),
                Size = new Size(520, 12),
                Minimum = 0,
                Maximum = 100
            };

            _logBox = new TextBox
            {
                Location = new Point(22, 356),
                Size = new Size(520, 74),
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                BackColor = Theme.BgInset,
                ForeColor = Theme.TextSecondary,
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 8.5f),
                Text = "Ready to install Resonance v1.1.1." + Environment.NewLine
            };

            _installBtn = new Button
            {
                Text = "Install Resonance",
                Location = new Point(372, 440),
                Size = new Size(170, 34),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.Accent,
                ForeColor = Color.White,
                Font = new Font("Segoe UI", 9.5f, FontStyle.Bold),
                Cursor = Cursors.Hand
            };
            _installBtn.FlatAppearance.BorderSize = 0;
            _installBtn.Click += OnInstallClick;

            _closeBtn = new Button
            {
                Text = "Cancel",
                Location = new Point(276, 440),
                Size = new Size(88, 34),
                FlatStyle = FlatStyle.Flat,
                BackColor = Theme.BgElevated,
                ForeColor = Theme.TextPrimary,
                Cursor = Cursors.Hand
            };
            _closeBtn.FlatAppearance.BorderColor = Theme.Border;
            _closeBtn.Click += (s, e) => this.Close();

            this.Controls.Add(header);
            this.Controls.Add(sub);
            this.Controls.Add(pathPanel);
            this.Controls.Add(dirLbl);
            this.Controls.Add(_dirBox);
            this.Controls.Add(browseBtn);
            this.Controls.Add(keyLbl);
            this.Controls.Add(_apiKeyBox);
            this.Controls.Add(_chkDesktop);
            this.Controls.Add(_chkStartMenu);
            this.Controls.Add(_chkLaunch);
            this.Controls.Add(_progressBar);
            this.Controls.Add(_logBox);
            this.Controls.Add(_installBtn);
            this.Controls.Add(_closeBtn);
        }

        private void Log(string msg)
        {
            if (this.IsDisposed) return;
            if (this.InvokeRequired) { this.BeginInvoke(new Action<string>(Log), msg); return; }
            _logBox.AppendText(msg + Environment.NewLine);
        }

        private void SetProgress(int pct)
        {
            if (this.IsDisposed) return;
            if (this.InvokeRequired) { this.BeginInvoke(new Action<int>(SetProgress), pct); return; }
            if (pct >= 0 && pct <= 100) _progressBar.Value = pct;
        }

        private void OnInstallClick(object sender, EventArgs e)
        {
            if (_running) return;
            string target = _dirBox.Text.Trim();
            if (string.IsNullOrEmpty(target))
            {
                MessageBox.Show("Please choose an install directory.", "Resonance Installer", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                return;
            }

            _running = true;
            _installBtn.Enabled = false;
            _closeBtn.Enabled = false;
            string key = _apiKeyBox.Text.Trim();
            bool desktop = _chkDesktop.Checked;
            bool startMenu = _chkStartMenu.Checked;
            bool launch = _chkLaunch.Checked;

            ThreadPool.QueueUserWorkItem(state =>
            {
                bool ok = false;
                try
                {
                    ok = InstallerCore.InstallTo(target, key, desktop, startMenu, Log, SetProgress);
                }
                catch (Exception ex)
                {
                    Log("[ERROR] " + ex.Message);
                }

                this.BeginInvoke(new Action(() =>
                {
                    _running = false;
                    if (ok)
                    {
                        if (launch)
                        {
                            try
                            {
                                var psi = new ProcessStartInfo(Path.Combine(target, "Resonance.exe"));
                                psi.WorkingDirectory = target;
                                Process.Start(psi);
                            }
                            catch (Exception ex) { Log("[WARN] Could not auto-launch: " + ex.Message); }
                        }
                        this.Close();
                    }
                    else
                    {
                        _installBtn.Enabled = true;
                        _closeBtn.Enabled = true;
                    }
                }));
            });
        }
    }

    internal static class Program
    {
        [STAThread]
        static int Main(string[] args)
        {
            bool silent = false;
            bool noShortcuts = false;
            bool noLaunch = false;
            string customDir = null;

            for (int i = 0; i < args.Length; i++)
            {
                string a = args[i];
                if (a.Equals("--silent", StringComparison.OrdinalIgnoreCase)) silent = true;
                else if (a.Equals("--no-shortcuts", StringComparison.OrdinalIgnoreCase)) noShortcuts = true;
                else if (a.Equals("--no-launch", StringComparison.OrdinalIgnoreCase)) noLaunch = true;
                else if (a.StartsWith("--dir=", StringComparison.OrdinalIgnoreCase)) customDir = a.Substring(6).Trim('"');
                else if (a.Equals("--dir", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length) customDir = args[++i].Trim('"');
            }

            if (silent)
            {
                string target = !string.IsNullOrEmpty(customDir)
                    ? customDir
                    : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Resonance");
                bool ok = InstallerCore.InstallTo(target, "", !noShortcuts, !noShortcuts, null, null);
                if (ok && !noLaunch)
                {
                    try { Process.Start(Path.Combine(target, "Resonance.exe")); } catch { }
                }
                return ok ? 0 : 1;
            }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new InstallerForm());
            return 0;
        }
    }
}
