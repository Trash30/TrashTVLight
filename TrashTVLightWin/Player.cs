using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using LibVLCSharp.Shared;
using LibVLCSharp.WPF;
using static TrashTVLight.Ui;

namespace TrashTVLight
{
    public class PlayerView : IDisposable
    {
        public static readonly string[] Sizes = { "Ajusté", "Zoom", "Étiré" };
        static LibVLC vlc;

        readonly Window window;
        readonly Repo repo;
        readonly Action exit;
        readonly LibVLCSharp.Shared.MediaPlayer mp;
        readonly VideoView view = new();
        readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromMilliseconds(500) };
        public readonly DockPanel Root = new() { Background = Brushes.Black };

        // Surimpression posée sur la vidéo (clics, messages)
        readonly Grid overlay = new() { Background = new SolidColorBrush(Color.FromArgb(1, 0, 0, 0)) };
        readonly TextBlock message = T("", 17, "Warn", wrap: true);

        readonly Border bar = new() { Padding = new Thickness(20, 8, 12, 10) };
        readonly TextBlock title = T("", 18, "TextHi", FontWeights.SemiBold);
        readonly TextBlock sub = T("", 13.5, "TextLo");
        readonly TextBlock time = T("", 13, "TextLo");
        readonly Slider seek = new() { Maximum = 1, VerticalAlignment = VerticalAlignment.Center, Focusable = false, IsMoveToPointEnabled = true };
        readonly Slider volume = new() { Maximum = 100, Width = 100, VerticalAlignment = VerticalAlignment.Center, Focusable = false, IsMoveToPointEnabled = true };
        readonly DockPanel seekRow = new() { Margin = new Thickness(0, 6, 0, 0) };
        readonly TextBlock playIcon = T("❚❚", 15);

        PlayReq cur;
        List<Item> zap;
        int errors;
        long startAt, lastSave;
        bool dragging, fullscreen, disposed, updating;
        WindowState oldState;
        DateTime lastMove = DateTime.Now;
        Point lastPoint;
        string digits = "";
        DateTime digitsAt;
        float speed = 1;
        int resize;
        bool tracksApplied;
        int openSeq;

        [DllImport("kernel32.dll")] static extern uint SetThreadExecutionState(uint flags);
        bool IsLive => cur.Kind == "LIVE";

        public PlayerView(Window window, Repo repo, PlayReq req, Action exit)
        {
            this.window = window; this.repo = repo; this.exit = exit;
            if (vlc == null) { Core.Initialize(); vlc = new LibVLC("--no-video-title-show", "--quiet"); }
            mp = new LibVLCSharp.Shared.MediaPlayer(vlc) { EnableKeyInput = false, EnableMouseInput = false };
            resize = repo.Settings.Resize;
            zap = req.Zap;

            BuildBar();
            message.HorizontalAlignment = HorizontalAlignment.Center;
            message.VerticalAlignment = VerticalAlignment.Center;
            message.TextAlignment = TextAlignment.Center;
            message.Background = new SolidColorBrush(Color.FromArgb(0xCC, 0x0D, 0x10, 0x13));
            message.Padding = new Thickness(22, 14, 22, 14);
            message.MaxWidth = 560;
            message.Visibility = Visibility.Collapsed;
            overlay.Children.Add(message);
            overlay.MouseLeftButtonDown += (_, e) => { if (e.ClickCount == 2) ToggleFullscreen(); };
            overlay.MouseRightButtonUp += (_, _) => OptionsMenu();
            overlay.MouseMove += (_, e) => Moved(e.GetPosition(overlay));
            overlay.MouseWheel += (_, e) => volume.Value += e.Delta > 0 ? 5 : -5;
            overlay.Loaded += (_, _) =>
            {
                // La surimpression vit dans sa propre fenêtre : elle doit aussi transmettre le clavier
                var w = Window.GetWindow(overlay);
                if (w != null && w != window) w.PreviewKeyDown += (_, e) => Key(e);
            };
            view.Background = Brushes.Black;
            view.Content = overlay;
            view.Loaded += (_, _) =>
            {
                if (disposed || view.MediaPlayer != null) return;
                view.MediaPlayer = mp;
                Open(req);
            };

            DockPanel.SetDock(bar, Dock.Bottom);
            Root.Children.Add(bar);
            Root.Children.Add(view);
            Root.SizeChanged += (_, _) => Dispatcher.CurrentDispatcher.BeginInvoke(ApplySize, DispatcherPriority.Background);
            Root.MouseMove += (_, e) => Moved(e.GetPosition(Root));

            // Les événements VLC arrivent d'un autre fil : on repasse toujours par l'interface
            void Ui_(Action a) => window.Dispatcher.BeginInvoke(() => { if (!disposed) a(); });
            mp.EncounteredError += (_, _) => Ui_(Failed);
            mp.EndReached += (_, _) => Ui_(() => { if (IsLive) Failed(); else { Save(mp.Length, mp.Length); exit(); } });
            mp.Playing += (_, _) => Ui_(() => { errors = 0; message.Visibility = Visibility.Collapsed; playIcon.Text = "❚❚"; });
            mp.Paused += (_, _) => Ui_(() => playIcon.Text = "▶");
            mp.LengthChanged += (_, _) => Ui_(() => { });

            timer.Tick += (_, _) => Tick();
            timer.Start();
            SetThreadExecutionState(0x80000003);   // pas de mise en veille pendant la lecture
        }

        void BuildBar()
        {
            bar.SetResourceReference(Border.BackgroundProperty, "Bg");
            Button Btn(object content, Action act, string tip)
            {
                var b = Tile(content, act);
                b.MinWidth = 40; b.Height = 36; b.Padding = new Thickness(10, 0, 10, 0); b.Margin = new Thickness(6, 0, 0, 0);
                b.HorizontalContentAlignment = HorizontalAlignment.Center; b.VerticalContentAlignment = VerticalAlignment.Center;
                b.Focusable = false; b.ToolTip = tip;
                return b;
            }
            var back = Btn(T("← Retour", 14), () => exit(), "Échap");
            back.Margin = new Thickness(0, 0, 18, 0);
            var buttons = Row(
                Btn(playIcon, TogglePlay, "Pause (Espace)"),
                Btn(T("♪ Langues et options", 14), OptionsMenu, "Audio, sous-titres, format"),
                Btn(T("⛶", 17), ToggleFullscreen, "Plein écran (F)"),
                volume);
            volume.Margin = new Thickness(12, 0, 0, 0);
            volume.ToolTip = "Volume";
            volume.Value = repo.Settings.Volume;
            volume.ValueChanged += (_, _) => { mp.Volume = (int)volume.Value; repo.Settings.Volume = (int)volume.Value; mp.Mute = false; };

            var names = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            names.Children.Add(title); names.Children.Add(sub);
            var top = new DockPanel();
            DockPanel.SetDock(back, Dock.Left); DockPanel.SetDock(buttons, Dock.Right);
            top.Children.Add(back); top.Children.Add(buttons); top.Children.Add(names);

            time.Margin = new Thickness(12, 0, 0, 0);
            DockPanel.SetDock(time, Dock.Right);
            seekRow.Children.Add(time); seekRow.Children.Add(seek);
            seek.AddHandler(Thumb.DragStartedEvent, new DragStartedEventHandler((_, _) => dragging = true));
            seek.AddHandler(Thumb.DragCompletedEvent, new DragCompletedEventHandler((_, _) => { dragging = false; SeekTo((long)(seek.Value * mp.Length)); }));
            seek.ValueChanged += (_, _) => { if (!updating && !dragging) SeekTo((long)(seek.Value * mp.Length)); };

            var p = new StackPanel();
            p.Children.Add(top); p.Children.Add(seekRow);
            bar.Child = p;
        }

        void Open(PlayReq r)
        {
            cur = r;
            errors = 0; startAt = r.StartMs; lastSave = 0;
            message.Visibility = Visibility.Collapsed;
            title.Text = r.Title;
            sub.Text = r.Sub ?? "";
            seekRow.Visibility = IsLive ? Visibility.Collapsed : Visibility.Visible;
            if (IsLive)
            {
                zap ??= repo.AllLive();
                repo.TouchRecent(r);
            }
            window.Title = r.Title + " · TrashTV Light";
            Start();
        }

        async void Start()
        {
            var seq = ++openSeq;
            tracksApplied = false;
            var r = cur;
            // Arrêt hors du fil de l'interface : VLC peut bloquer tant que le flux précédent n'est pas fermé
            await Task.Run(() => mp.Stop());
            if (disposed || seq != openSeq) return;    // zapping rapide : seule la dernière chaîne s'ouvre
            using var media = new Media(vlc, new Uri(r.Url));
            media.AddOption(":http-user-agent=" + Repo.UA);
            media.AddOption(":network-caching=" + repo.Settings.BufferSec * 1000);
            media.AddOption(":http-reconnect");
            if (repo.Settings.AudioLang != "") media.AddOption(":audio-language=" + repo.Settings.AudioLang);
            media.AddOption(repo.Settings.SubLang == "" ? ":sub-track=-1" : ":sub-language=" + repo.Settings.SubLang);
            if (startAt > 0) media.AddOption(":start-time=" + (startAt / 1000.0).ToString(System.Globalization.CultureInfo.InvariantCulture));
            mp.Play(media);
            mp.Volume = (int)volume.Value;
            mp.SetRate(IsLive ? 1 : speed);
        }

        void Failed()
        {
            if (!IsLive && mp.Time > 0) startAt = mp.Time;
            errors++;
            message.Visibility = Visibility.Visible;
            message.Text = "Flux indisponible\n" + (errors <= 6 ? $"Nouvelle tentative… ({errors}/6)" : "Appuyez sur Entrée pour réessayer.");
            if (errors > 6) return;
            var seq = openSeq;
            var later = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
            later.Tick += (_, _) => { later.Stop(); if (!disposed && seq == openSeq) Start(); };
            later.Start();
        }

        void Tick()
        {
            if (disposed || cur == null) return;
            var now = Repo.Now;
            if (IsLive)
            {
                var nn = repo.NowNext(cur.EpgId);
                sub.Text = string.Join("      ", nn.Select(p => $"{Time(p.Start)} {p.Title}"));
            }
            else
            {
                long len = mp.Length, pos = Math.Max(0, mp.Time);
                if (len > 0 && !dragging)
                {
                    updating = true; seek.Value = (double)pos / len; updating = false;
                    time.Text = $"{Dur(pos)} / {Dur(len)}";
                }
                else if (len <= 0) time.Text = Dur(pos);
                if (mp.IsPlaying && now - lastSave > 10_000) { lastSave = now; Save(pos, len); }
            }
            if (mp.IsPlaying && !tracksApplied) { tracksApplied = true; ApplySize(); }
            if (digits != "" && (DateTime.Now - digitsAt).TotalSeconds > 1.5)
            {
                var n = digits; digits = ""; message.Visibility = Visibility.Collapsed;
                var all = repo.AllLive();
                var item = all.FirstOrDefault(i => i.Num.ToString() == n);
                if (item != null) { zap = all; Open(repo.LiveReq(item, all)); }
            }
            // En plein écran, la barre et la souris s'effacent après quelques secondes
            bool hide = fullscreen && mp.IsPlaying && (DateTime.Now - lastMove).TotalSeconds > 3 && !bar.IsMouseOver;
            bar.Visibility = hide ? Visibility.Collapsed : Visibility.Visible;
            overlay.Cursor = hide ? Cursors.None : Cursors.Arrow;
        }

        void Save(long pos, long len) { if (cur != null) repo.SaveProgress(cur, pos, len); }

        void Moved(Point p)
        {
            if ((p - lastPoint).Length < 3) return;
            lastPoint = p;
            lastMove = DateTime.Now;
        }

        void TogglePlay()
        {
            if (IsLive && !mp.IsPlaying) { Start(); return; }   // en direct, on repart à l'instant présent
            mp.SetPause(mp.IsPlaying);
            lastMove = DateTime.Now;
        }

        void SeekTo(long ms)
        {
            if (IsLive || mp.Length <= 0) return;
            mp.Time = Math.Clamp(ms, 0, Math.Max(0, mp.Length - 1000));
            lastMove = DateTime.Now;
        }

        void ZapBy(int d)
        {
            if (zap == null || zap.Count == 0) return;
            var i = zap.FindIndex(x => x.Id == cur.Id);
            var next = zap[i < 0 ? 0 : ((i + d) % zap.Count + zap.Count) % zap.Count];
            Open(repo.LiveReq(next, zap));
        }

        void ToggleFullscreen()
        {
            fullscreen = !fullscreen;
            if (fullscreen)
            {
                oldState = window.WindowState;
                window.WindowState = WindowState.Normal;
                window.WindowStyle = WindowStyle.None;
                window.ResizeMode = ResizeMode.NoResize;
                window.WindowState = WindowState.Maximized;
            }
            else
            {
                window.WindowStyle = WindowStyle.SingleBorderWindow;
                window.ResizeMode = ResizeMode.CanResize;
                window.WindowState = oldState;
            }
            lastMove = DateTime.Now;
        }

        void ApplySize()
        {
            if (disposed) return;
            var dpi = VisualTreeHelper.GetDpi(Root);
            var geometry = $"{(int)(view.ActualWidth * dpi.DpiScaleX)}:{(int)(view.ActualHeight * dpi.DpiScaleY)}";
            mp.AspectRatio = resize == 2 ? geometry : null;
            mp.CropGeometry = resize == 1 ? geometry : null;
            mp.Scale = 0;
        }

        void OptionsMenu()
        {
            var menu = new ContextMenu();
            MenuItem Group(string label)
            {
                var g = new MenuItem { Header = label };
                menu.Items.Add(g);
                return g;
            }
            void Option(MenuItem g, string label, bool on, Action act)
            {
                var mi = new MenuItem { Header = label, IsChecked = on };
                mi.Click += (_, _) => act();
                g.Items.Add(mi);
            }
            var audio = Group("Audio");
            foreach (var t in mp.AudioTrackDescription.Where(t => t.Id >= 0)) Option(audio, t.Name, mp.AudioTrack == t.Id, () => mp.SetAudioTrack(t.Id));
            var subs = Group("Sous-titres");
            Option(subs, "Désactivés", mp.Spu == -1, () => mp.SetSpu(-1));
            foreach (var t in mp.SpuDescription.Where(t => t.Id >= 0)) Option(subs, t.Name, mp.Spu == t.Id, () => mp.SetSpu(t.Id));
            var size = Group("Format d'image");
            for (int i = 0; i < Sizes.Length; i++) { int n = i; Option(size, Sizes[i], resize == i, () => { resize = n; ApplySize(); }); }
            if (!IsLive)
            {
                var sp = Group("Vitesse");
                foreach (var s in new[] { 1f, 1.25f, 1.5f, 2f }) Option(sp, s + "×", speed == s, () => { speed = s; mp.SetRate(s); });
            }
            menu.PlacementTarget = overlay;
            menu.Placement = PlacementMode.MousePoint;
            menu.IsOpen = true;
        }

        public void Key(KeyEventArgs e)
        {
            if (disposed || cur == null) return;
            var k = e.Key == System.Windows.Input.Key.System ? e.SystemKey : e.Key;
            int digit = k >= System.Windows.Input.Key.D0 && k <= System.Windows.Input.Key.D9 ? k - System.Windows.Input.Key.D0
                : k >= System.Windows.Input.Key.NumPad0 && k <= System.Windows.Input.Key.NumPad9 ? k - System.Windows.Input.Key.NumPad0 : -1;
            e.Handled = true;
            lastMove = DateTime.Now;
            if (digit >= 0 && IsLive)
            {
                digits = (digits + digit); if (digits.Length > 4) digits = digits[^4..];
                digitsAt = DateTime.Now;
                message.Text = digits; message.Visibility = Visibility.Visible;
                return;
            }
            switch (k)
            {
                case System.Windows.Input.Key.Escape: if (fullscreen) ToggleFullscreen(); else exit(); break;
                case System.Windows.Input.Key.Back: exit(); break;
                case System.Windows.Input.Key.Space:
                case System.Windows.Input.Key.MediaPlayPause: TogglePlay(); break;
                case System.Windows.Input.Key.F:
                case System.Windows.Input.Key.F11: ToggleFullscreen(); break;
                case System.Windows.Input.Key.M: mp.ToggleMute(); break;
                case System.Windows.Input.Key.Enter: if (errors > 0) { errors = 0; Start(); } else ToggleFullscreen(); break;
                case System.Windows.Input.Key.Left: SeekTo(mp.Time - 10_000); break;
                case System.Windows.Input.Key.Right: SeekTo(mp.Time + 10_000); break;
                case System.Windows.Input.Key.Up: if (IsLive) ZapBy(1); else volume.Value += 5; break;
                case System.Windows.Input.Key.Down: if (IsLive) ZapBy(-1); else volume.Value -= 5; break;
                case System.Windows.Input.Key.PageUp: ZapBy(1); break;
                case System.Windows.Input.Key.PageDown: ZapBy(-1); break;
                default: e.Handled = false; break;
            }
        }

        public void Dispose()
        {
            if (disposed) return;
            if (cur != null && !IsLive && mp.Length > 0) Save(mp.Time, mp.Length);
            repo.Save();
            disposed = true;
            timer.Stop();
            if (fullscreen) ToggleFullscreen();
            window.Title = "TrashTV Light";
            SetThreadExecutionState(0x80000000);
            view.MediaPlayer = null;
            var player = mp;
            var v = view;
            // Fermeture du flux en arrière-plan pour ne pas figer la fenêtre
            Task.Run(() => { player.Stop(); player.Dispose(); });
            v.Dispose();
        }
    }
}
