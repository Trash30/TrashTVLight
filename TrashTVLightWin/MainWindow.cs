using System;
using System.Linq;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace TrashTVLight
{
    public partial class MainWindow : Window
    {
        readonly Repo repo = new();
        readonly ContentControl body = new() { Focusable = false };
        readonly ContentControl header = new() { Focusable = false };
        readonly TextBlock status = Ui.T("", 12.5, "TextLo");
        PlayerView player;
        readonly DockPanel mainContent;   // l'interface, mise de côté pendant la lecture

        static readonly string[] Tabs = { "Accueil", "Live", "Programme", "Films", "Séries", "Replay", "Réglages" };
        int tab;
        Item detail;
        string screen;   // login | loading | error | main

        [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);

        public MainWindow()
        {
            Title = "TrashTV Light";
            Width = 1280; Height = 800; MinWidth = 900; MinHeight = 600;
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            UseLayoutRounding = true;
            Icon = BitmapFrame.Create(new Uri("pack://application:,,,/app.ico"));
            SetResourceReference(BackgroundProperty, "Bg");
            SetResourceReference(ForegroundProperty, "TextHi");
            SourceInitialized += (_, _) => { int dark = 1; DwmSetWindowAttribute(new WindowInteropHelper(this).Handle, 20, ref dark, 4); };
            PreviewKeyDown += (_, e) => { if (player != null) player.Key(e); else if (e.Key == Key.Escape) Back(); };
            Closing += (_, _) => player?.Dispose();

            status.Margin = new Thickness(28, 0, 28, 8);
            DockPanel.SetDock(header, Dock.Top);
            DockPanel.SetDock(status, Dock.Bottom);
            var dock = mainContent = new DockPanel();
            dock.Children.Add(header); dock.Children.Add(status); dock.Children.Add(body);
            Content = dock;

            repo.Changed += () => Dispatcher.BeginInvoke(OnRepoChanged);
            Render();
            if (repo.Account != null) _ = repo.Refresh();

            // Heures du guide et barres de progression à jour
            var clock = new DispatcherTimer { Interval = TimeSpan.FromMinutes(1) };
            clock.Tick += (_, _) => { if (player == null && screen == "main" && (tab == 1 || tab == 2) && detail == null) Render(); };
            clock.Start();
        }

        string ScreenNow() =>
            repo.Account == null ? "login" : repo.Catalog.Items.Count > 0 ? "main" : repo.SyncMsg != null ? "loading" : "error";

        object lastCatalog, lastGuide;

        void OnRepoChanged()
        {
            status.Text = repo.SyncMsg ?? repo.EpgMsg ?? repo.Error ?? "";
            // Pas de reconstruction pendant la saisie des identifiants ni pendant la lecture
            var next = ScreenNow();
            bool content = !ReferenceEquals(lastCatalog, repo.Catalog) || !ReferenceEquals(lastGuide, repo.Guide);
            if (next != screen || (next == "loading") || (next == "main" && content && detail == null && tab != 6)) Render();
            else if (next == "main" && tab == 6 && settingsPage == 0) Render();
        }

        void Back()
        {
            if (detail != null) { detail = null; Render(); }
            else if (tab == 6 && settingsPage != 0) { picker = null; settingsPage = 0; Render(); }
            else if (tab != 0 && screen == "main") { tab = 0; Render(); }
        }

        void Go(int t) { tab = t; detail = null; settingsPage = 0; picker = null; Render(); }

        void Render()
        {
            if (player != null) return;
            lastCatalog = repo.Catalog; lastGuide = repo.Guide;
            screen = ScreenNow();
            header.Content = screen == "main" ? Header() : null;
            body.Content = screen switch
            {
                "login" => Login(),
                "loading" => Loading(),
                "error" => ErrorView(),
                _ => Main(),
            };
        }

        UIElement Main()
        {
            FrameworkElement v = detail != null ? Detail(detail) : tab switch
            {
                0 => Home(),
                1 => Live(),
                2 => Guide(),
                3 => Browse("VOD"),
                4 => Browse("SERIES"),
                5 => Replay(),
                _ => Settings(),
            };
            v.Margin = new Thickness(28, 6, 20, 8);
            return v;
        }

        UIElement Header()
        {
            var left = Ui.Row();
            var logo = Ui.Row(Ui.T(repo.Kids ? "TrashTV " : "TrashTV ", 18, "TextHi", FontWeights.Bold), Ui.T(repo.Kids ? "Kids" : "Light", 18, "Accent", FontWeights.Bold));
            logo.Margin = new Thickness(0, 0, 20, 6);
            logo.VerticalAlignment = VerticalAlignment.Center;
            left.Children.Add(logo);
            var tabs = repo.Kids ? Tabs.Take(5).ToArray() : Tabs;
            for (int i = 0; i < tabs.Length; i++)
            {
                int n = i;
                left.Children.Add(Ui.Chip(tabs[i], tab == i, () => Go(n)));
            }
            var kids = Ui.Chip(repo.Kids ? "Quitter Kids" : "Kids", false, () =>
            {
                if (!repo.Kids && repo.State.KidsCats.Count == 0) repo.SuggestKids();
                repo.Kids = !repo.Kids;
                Ui.Theme(repo.Kids);
                Go(0);
            });
            var d = new DockPanel { Margin = new Thickness(28, 14, 20, 4), LastChildFill = false };
            DockPanel.SetDock(left, Dock.Left); DockPanel.SetDock(kids, Dock.Right);
            d.Children.Add(left); d.Children.Add(kids);
            return d;
        }

        public void Play(PlayReq req)
        {
            if (req == null) { MessageBox.Show(this, "Ce titre n'est plus disponible."); return; }
            player?.Dispose();
            player = new PlayerView(this, repo, req, ClosePlayer);
            Content = player.Root;
        }

        void ClosePlayer()
        {
            if (player == null) return;
            player.Dispose();
            player = null;
            Content = mainContent;
            Render();
        }
    }
}
