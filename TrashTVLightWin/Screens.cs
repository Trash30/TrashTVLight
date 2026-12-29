using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using static TrashTVLight.Ui;

namespace TrashTVLight
{
    public partial class MainWindow
    {
        static readonly CultureInfo Fr = CultureInfo.GetCultureInfo("fr-FR");

        // Choix conservés d'un écran à l'autre
        string liveCat, guideCat, movieCat, seriesCat, replayCh, movieQ = "", seriesQ = "";
        int guideWin;

        static FrameworkElement Centered(params UIElement[] children)
        {
            var p = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, MaxWidth = 720, Margin = new Thickness(30) };
            foreach (var c in children) { ((FrameworkElement)c).Margin = new Thickness(0, 0, 0, 12); p.Children.Add(c); }
            return p;
        }

        // ---------------------------------------------------------------- Connexion
        string loginType = "XTREAM";

        UIElement Login()
        {
            var server = new TextBox();
            var user = new TextBox();
            var pass = new PasswordBox();
            var m3u = new TextBox();
            var error = T("", 15, "Warn", wrap: true);
            var panel = new StackPanel { Width = 520, VerticalAlignment = VerticalAlignment.Center };
            panel.Children.Add(Row(T("TrashTV ", 30, "TextHi", FontWeights.Bold), T("Light", 30, "Accent", FontWeights.Bold)));
            panel.Children.Add(T("Connectez votre abonnement. Les identifiants restent enregistrés sur ce PC.", 15, "TextLo", wrap: true));

            var types = new WrapPanel { Margin = new Thickness(0, 14, 0, 4) };
            var fields = new StackPanel();
            void Field(string label, Control box)
            {
                var l = T(label, 13, "TextLo"); l.Margin = new Thickness(0, 10, 0, 4);
                fields.Children.Add(l);
                fields.Children.Add(box);
            }
            void Fill()
            {
                types.Children.Clear();
                types.Children.Add(Chip("Xtream Codes", loginType == "XTREAM", () => { loginType = "XTREAM"; Fill(); }));
                types.Children.Add(Chip("Lien M3U", loginType == "M3U", () => { loginType = "M3U"; Fill(); }));
                foreach (var box in new Control[] { server, user, pass, m3u }) (box.Parent as Panel)?.Children.Remove(box);
                fields.Children.Clear();
                if (loginType == "XTREAM")
                {
                    Field("Serveur (ex. http://exemple.tv:8080)", server);
                    Field("Utilisateur", user);
                    Field("Mot de passe", pass);
                }
                else Field("URL de la playlist M3U", m3u);
            }
            Fill();
            panel.Children.Add(types);
            panel.Children.Add(fields);

            Button go = null;
            async void Submit()
            {
                if (!go.IsEnabled) return;
                go.IsEnabled = false; error.Text = "Connexion…";
                var err = await repo.Login(new Account { Type = loginType, Server = server.Text, User = user.Text, Pass = pass.Password, M3u = m3u.Text });
                go.IsEnabled = true;
                error.Text = err ?? "";
                if (err == null) Go(0);
            }
            go = Button("Se connecter", Submit, true);
            go.HorizontalAlignment = HorizontalAlignment.Left;
            go.Margin = new Thickness(0, 18, 0, 10);
            panel.KeyDown += (_, e) => { if (e.Key == Key.Enter) Submit(); };
            panel.Children.Add(go);
            panel.Children.Add(error);
            return panel;
        }

        UIElement Loading() => Centered(T(repo.SyncMsg ?? "", 22), T("Premier chargement, cela peut prendre une minute.", 15, "TextLo"));

        UIElement ErrorView() => Centered(
            T(repo.Error ?? "Aucun contenu trouvé pour ce compte.", 18, "Warn", wrap: true),
            Row(Button("Réessayer", () => _ = repo.Refresh(), true),
                Button("Changer de compte", () => repo.Logout())));

        // ---------------------------------------------------------------- Accueil
        FrameworkElement Home()
        {
            var page = new StackPanel();
            void Section(string title, IEnumerable<UIElement> cards)
            {
                var list = cards.ToList();
                if (list.Count == 0) return;
                page.Children.Add(T(title, 19, "TextHi", FontWeights.SemiBold));
                var row = Row(list.ToArray());
                row.Margin = new Thickness(0, 10, 0, 6);
                var sv = new ScrollViewer { Content = row, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled, Margin = new Thickness(0, 0, 0, 14) };
                // La molette fait défiler la page ; avec Maj, la rangée
                sv.PreviewMouseWheel += (_, e) =>
                {
                    e.Handled = true;
                    if (Keyboard.Modifiers.HasFlag(ModifierKeys.Shift)) sv.ScrollToHorizontalOffset(sv.HorizontalOffset - e.Delta);
                    else if (page.Parent is ScrollViewer outer) outer.ScrollToVerticalOffset(outer.VerticalOffset - e.Delta);
                };
                page.Children.Add(sv);
            }
            ContextMenu Remove(string what, Action act) => Menu(("Retirer " + what, () => { act(); Render(); }));
            ContextMenu Unfav(Item i) => Remove("des favoris", () => repo.ToggleFav(i.Id));

            Section("Reprendre", repo.ContinueList().Select(p => (UIElement)Poster(p.Title, p.Sub ?? Remaining(p), p.Poster, p.Dur > 0 ? (double)p.Pos / p.Dur : null,
                () => Play(repo.ResumeReq(p)), Remove("de « Reprendre »", () => repo.RemoveProg(p.Id)))));
            var favLive = repo.Favs("LIVE");
            Section("Chaînes favorites", favLive.Select(c => (UIElement)ChannelCard(c.Name, c.Icon, () => Play(repo.LiveReq(c, favLive)), Unfav(c))));
            Section("Films favoris", repo.Favs("VOD").Select(m => (UIElement)Poster(m.Name, null, m.Icon, null, () => Open(m), Unfav(m))));
            Section("Séries favorites", repo.Favs("SERIES").Select(m => (UIElement)Poster(m.Name, null, m.Icon, null, () => Open(m), Unfav(m))));
            Section("Derniers films ajoutés", repo.Items("VOD").OrderByDescending(i => i.Added).Take(20).Select(m => (UIElement)Poster(m.Name, Stars(m), m.Icon, null, () => Open(m))));
            Section("Dernières séries", repo.Items("SERIES").OrderByDescending(i => i.Added).Take(20).Select(m => (UIElement)Poster(m.Name, Stars(m), m.Icon, null, () => Open(m))));
            var byId = repo.Items("LIVE").GroupBy(i => repo.Pid(i.Id)).ToDictionary(g => g.Key, g => g.First());
            Section("Dernières chaînes regardées", repo.RecentLive().Where(p => byId.ContainsKey(p.Id)).Select(p => (UIElement)ChannelCard(p.Title, p.Poster,
                () => Play(repo.LiveReq(byId[p.Id], null)), Remove("de l'historique", () => repo.RemoveProg(p.Id)))));

            if (page.Children.Count == 0)
                return Centered(T(repo.Kids ? "Mode Kids" : "Bienvenue", 30),
                    T(repo.Kids ? "Aucun contenu Kids pour l'instant. Quittez ce mode, puis choisissez les catégories dans Réglages > Mode Kids."
                        : "Ici apparaîtront vos lectures en cours et vos favoris. Allez dans Live, Films ou Séries ; l'étoile ou le clic droit ajoute un favori.", 17, "TextLo", wrap: true));
            return new ScrollViewer { Content = page, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        }

        static string Stars(Item m) => string.IsNullOrWhiteSpace(m.Rating) || m.Rating == "0" ? null : "★ " + m.Rating;

        static string Remaining(Prog p)
        {
            if (p.Dur <= 0) return null;
            var min = (p.Dur - p.Pos) / 60000;
            return min >= 60 ? $"{min / 60} h {min % 60} min restantes" : $"{min} min restantes";
        }

        void Open(Item m) { detail = m; Render(); }

        // ---------------------------------------------------------------- Live
        (List<(string, string)> options, string sel) LiveCats(string saved)
        {
            var options = new List<(string, string)> { ("__fav", "★ Favoris") };
            options.AddRange(repo.Cats("LIVE").Select(c => (c.Id, c.Name)));
            var sel = options.Any(o => o.Item1 == saved) ? saved
                : repo.Favs("LIVE").Count > 0 || options.Count < 2 ? "__fav" : options[1].Item1;
            return (options, sel);
        }

        FrameworkElement Live()
        {
            var (options, sel) = LiveCats(liveCat);
            var items = sel == "__fav" ? repo.Favs("LIVE") : repo.InCat("LIVE", sel);
            var now = Repo.Now;
            var rows = items.Select(ch =>
            {
                var e = repo.NowNext(ch.EpgId).FirstOrDefault(p => p.Start <= now);
                var row = new RowVm
                {
                    Lead = ch.Num.ToString(), Icon = ch.Icon, HasIcon = true, Title = ch.Name,
                    Sub = e == null ? null : $"{e.Title} · {Time(e.Start)} – {Time(e.Stop)}",
                    Progress01 = e == null ? null : (double)(now - e.Start) / (e.Stop - e.Start),
                    Fav = repo.IsFav(ch.Id),
                    Click = new Cmd(() => Play(repo.LiveReq(ch, items))),
                };
                row.Star = new Cmd(() => KeepScroll(() => repo.ToggleFav(ch.Id)));
                return row;
            });
            UIElement right = items.Count == 0
                ? T(sel == "__fav" ? "Aucun favori. Cliquez sur l'étoile d'une chaîne pour en ajouter." : "Aucune chaîne.", 15, "TextLo")
                : Keep("live:" + sel, List(rows));
            return Split(CatList(options, sel, c => { liveCat = c; Render(); }), 260, right);
        }

        // Position de défilement conservée quand l'écran est reconstruit
        readonly Dictionary<string, double> scroll = new();

        ListBox Keep(string key, ListBox list)
        {
            list.Loaded += (_, _) =>
            {
                var sv = Find<ScrollViewer>(list);
                if (sv == null) return;
                if (scroll.TryGetValue(key, out var y)) sv.ScrollToVerticalOffset(y);
                sv.ScrollChanged += (_, e) => { if (e.VerticalChange != 0) scroll[key] = e.VerticalOffset; };
            };
            return list;
        }

        static TChild Find<TChild>(DependencyObject o) where TChild : DependencyObject
        {
            for (int i = 0; i < System.Windows.Media.VisualTreeHelper.GetChildrenCount(o); i++)
            {
                var c = System.Windows.Media.VisualTreeHelper.GetChild(o, i);
                if (c is TChild t) return t;
                var r = Find<TChild>(c);
                if (r != null) return r;
            }
            return null;
        }

        void KeepScroll(Action change) { change(); Render(); }

        // ---------------------------------------------------------------- Programme TV
        static (long, long) WindowRange(int w)
        {
            var now = DateTime.Now;
            static long Ms(DateTime t) => new DateTimeOffset(t).ToUnixTimeMilliseconds();
            var day = now.Date;
            return w switch
            {
                0 => (Ms(now), Ms(now.AddHours(4))),
                1 => (Ms(day.AddHours(9)), Ms(day.AddHours(18))),
                2 => (Ms(day.AddHours(20)), Ms(day.AddDays(1))),
                _ => (Ms(day.AddDays(1).AddHours(20)), Ms(day.AddDays(2))),
            };
        }

        class GuideRow { public Item Channel; public List<Epg> Progs; public List<Item> Zap; }

        class GuideHost : ContentControl
        {
            public static Func<GuideRow, UIElement> Build;
            public GuideHost() { Focusable = false; DataContextChanged += (_, e) => Content = e.NewValue is GuideRow r ? Build(r) : null; }
        }

        FrameworkElement Guide()
        {
            var (options, sel) = LiveCats(guideCat);
            var items = sel == "__fav" ? repo.Favs("LIVE") : repo.InCat("LIVE", sel);
            var (from, to) = WindowRange(guideWin);
            var times = new[] { "Maintenant", "En journée", "Ce soir", "Demain soir" }
                .Select((t, i) => (UIElement)Chip(t, guideWin == i, () => { guideWin = i; Render(); })).ToArray();

            GuideHost.Build = r =>
            {
                var now = Repo.Now;
                var name = Row(Picture(r.Channel.Icon, r.Channel.Name, 34, 34, System.Windows.Media.Stretch.Uniform), T(r.Channel.Name, 13.5, "TextHi", FontWeights.SemiBold));
                ((TextBlock)name.Children[1]).Margin = new Thickness(10, 0, 0, 0);
                ((TextBlock)name.Children[1]).VerticalAlignment = VerticalAlignment.Center;
                ((TextBlock)name.Children[1]).Width = 120;
                var ch = Tile(name, () => Play(repo.LiveReq(r.Channel, r.Zap)));
                ch.Padding = new Thickness(10); ch.Width = 190; ch.Height = 58; ch.Margin = new Thickness(0, 0, 10, 0); ch.ToolTip = r.Channel.Name;
                var line = Row();
                if (r.Progs.Count == 0) { var none = T("Pas d'infos de programme", 13, "TextLo"); none.VerticalAlignment = VerticalAlignment.Center; line.Children.Add(none); }
                foreach (var p in r.Progs)
                {
                    bool live = p.Start <= now && p.Stop > now;
                    var box = new StackPanel();
                    box.Children.Add(T($"{Time(p.Start)} – {Time(p.Stop)}", 12, live ? "Accent" : "TextLo"));
                    box.Children.Add(T(p.Title, 13.5, "TextHi", FontWeights.SemiBold));
                    var t = Tile(box, () => Play(repo.LiveReq(r.Channel, r.Zap)));
                    t.Padding = new Thickness(10, 6, 10, 6); t.Height = 58; t.Margin = new Thickness(0, 0, 8, 0);
                    t.Width = Math.Clamp((p.Stop - p.Start) / 60000.0 * 4, 150, 420);
                    t.ToolTip = p.Descr == null ? p.Title : new TextBlock { Text = p.Title + "\n\n" + p.Descr, TextWrapping = TextWrapping.Wrap, MaxWidth = 420 };
                    if (live) t.SetResourceReference(Control.BackgroundProperty, "SurfHi");
                    line.Children.Add(t);
                }
                var sv = new ScrollViewer { Content = line, HorizontalScrollBarVisibility = ScrollBarVisibility.Hidden, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled };
                sv.PreviewMouseWheel += (_, e) =>
                {
                    if (!Keyboard.Modifiers.HasFlag(ModifierKeys.Shift)) return;
                    e.Handled = true;
                    sv.ScrollToHorizontalOffset(sv.HorizontalOffset - e.Delta);
                };
                var row = new DockPanel { Margin = new Thickness(0, 0, 0, 8) };
                DockPanel.SetDock(ch, Dock.Left);
                row.Children.Add(ch); row.Children.Add(sv);
                return row;
            };

            var list = new ListBox
            {
                ItemTemplate = new DataTemplate { VisualTree = new FrameworkElementFactory(typeof(GuideHost)) },
                ItemsSource = items.Select(c => new GuideRow
                {
                    Channel = c, Zap = items,
                    Progs = c.EpgId != null && repo.Guide.TryGetValue(c.EpgId, out var l) ? l.Where(p => p.Stop > from && p.Start < to).ToList() : new(),
                }).ToList(),
            };
            VirtualizingPanel.SetVirtualizationMode(list, VirtualizationMode.Standard);
            var hint = T("Maj + molette : faire défiler les horaires d'une chaîne", 12, "TextLo");
            hint.Margin = new Thickness(0, 0, 0, 6);
            return Split(CatList(options, sel, c => { guideCat = c; Render(); }), 220, Stack(Wrap(times), hint, Keep("guide:" + sel, list)));
        }

        // ---------------------------------------------------------------- Films / Séries
        FrameworkElement Browse(string kind)
        {
            bool vod = kind == "VOD";
            var options = new List<(string, string)> { ("__fav", "★ Favoris") };
            options.AddRange(repo.Cats(kind).Select(c => (c.Id, c.Name)));
            var saved = vod ? movieCat : seriesCat;
            var sel = options.Any(o => o.Item1 == saved) ? saved : options.Count > 1 ? options[1].Item1 : "__fav";
            var right = new ContentControl { Focusable = false };
            int Sort() => vod ? repo.Settings.SortVod : repo.Settings.SortSeries;

            var search = new TextBox { Text = vod ? movieQ : seriesQ, Margin = new Thickness(0, 0, 8, 8), FontSize = 15 };
            void Fill()
            {
                var q = search.Text.Trim();
                var items = q.Length > 0 ? repo.Items(kind).Where(i => Fr.CompareInfo.IndexOf(i.Name, q, CompareOptions.IgnoreCase | CompareOptions.IgnoreNonSpace) >= 0).Take(300).ToList()
                    : sel == "__fav" ? repo.Favs(kind) : repo.InCat(kind, sel);
                items = Sort() == 0
                    ? items.OrderBy(i => i.Name.TrimStart('|', '-', ' ', '[', '(', '*', '#'), StringComparer.Create(Fr, true)).ToList()
                    : items.OrderByDescending(i => i.Added).ToList();
                void SetSort(int s) { if (vod) repo.Settings.SortVod = s; else repo.Settings.SortSeries = s; repo.Save(); Fill(); }
                var bar = Wrap(Chip("A → Z", Sort() == 0, () => SetSort(0)), Chip("Plus récents", Sort() == 1, () => SetSort(1)));
                if (q.Length > 0) bar.Children.Add(T($"  Résultats pour « {q} »", 15, "TextHi", FontWeights.SemiBold));
                UIElement grid = items.Count == 0
                    ? T(q.Length > 0 ? "Aucun résultat." : sel == "__fav" ? "Aucun favori pour l'instant." : "Vide.", 15, "TextLo")
                    : Keep($"{kind}:{sel}:{q}:{Sort()}", new PosterGrid(items.Select(m => (Func<UIElement>)(() =>
                        Poster(m.Name, Stars(m), m.Icon, null, () => Open(m), Menu((repo.IsFav(m.Id) ? "Retirer des favoris" : "Ajouter aux favoris", () => { repo.ToggleFav(m.Id); Fill(); }))))).ToList()));
                right.Content = Stack(bar, grid);
            }
            search.TextChanged += (_, _) => { if (vod) movieQ = search.Text; else seriesQ = search.Text; Fill(); };
            var label = T("Rechercher un titre", 12.5, "TextLo");
            var head = new StackPanel();
            head.Children.Add(label); head.Children.Add(search);
            Fill();
            return Split(CatList(options, sel, c => { if (vod) { movieCat = c; movieQ = ""; } else { seriesCat = c; seriesQ = ""; } Render(); }, head), 260, right);
        }

        // ---------------------------------------------------------------- Fiche
        FrameworkElement Detail(Item item)
        {
            bool series = item.Kind == "SERIES";
            var info = new StackPanel();
            var title = T(item.Name, 32, "TextHi", FontWeights.Light, true);
            var bits = T("", 14, "TextLo"); bits.Margin = new Thickness(0, 8, 0, 8);
            var plot = T("", 15, "TextHi", wrap: true); plot.Margin = new Thickness(0, 0, 0, 14); plot.MaxHeight = 110;
            var buttons = new WrapPanel { Margin = new Thickness(0, 0, 0, 14) };
            var seasons = new WrapPanel();
            var episodes = new StackPanel();
            info.Children.Add(Button("← Retour", Back));
            ((Button)info.Children[0]).HorizontalAlignment = HorizontalAlignment.Left;
            info.Children.Add(title); info.Children.Add(bits); info.Children.Add(plot); info.Children.Add(buttons);
            info.Children.Add(seasons); info.Children.Add(episodes);
            SeriesInfo data = null;
            int season = -1;

            PlayReq EpReq(Ep ep)
            {
                var id = $"E:{item.Rid}:{ep.Id}:{ep.Ext}";
                var p = repo.ProgOf(id);
                return new PlayReq { Id = id, Kind = "EP", Title = item.Name, Sub = $"S{ep.Season}E{ep.Num} · {ep.Title}", Poster = item.Icon, Url = repo.EpisodeUrl(ep.Id, ep.Ext), StartMs = p is { Done: false } ? Math.Max(0, p.Pos - 3000) : 0 };
            }

            void Meta(Meta m)
            {
                bits.Text = string.Join("   ", new[] { Stars(item), m?.Year, m?.Genre, m?.Duration }.Where(x => !string.IsNullOrEmpty(x)));
                plot.Text = m?.Plot ?? "";
                plot.ToolTip = m?.Plot == null ? null : new TextBlock { Text = m.Plot, TextWrapping = TextWrapping.Wrap, MaxWidth = 500 };
            }

            void Buttons()
            {
                buttons.Children.Clear();
                var progs = series ? repo.ProgsStarting($"E:{item.Rid}:") : new[] { repo.ProgOf(item.Id) }.Where(p => p != null).ToList();
                var resume = progs.Where(p => !p.Done && p.Pos > 5000).OrderByDescending(p => p.Updated).FirstOrDefault();
                buttons.Children.Add(Button(resume == null ? "▶ Lire" : "▶ Reprendre" + (resume.Sub == null ? "" : " · " + resume.Sub.Split(" ·")[0]), () =>
                {
                    if (resume != null) Play(repo.ResumeReq(resume));
                    else if (series) { var ep = data?.Seasons.Values.FirstOrDefault()?.FirstOrDefault(); if (ep != null) Play(EpReq(ep)); }
                    else Play(new PlayReq { Id = item.Id, Kind = "VOD", Title = item.Name, Poster = item.Icon, Url = repo.UrlOf(item) });
                }, true));
                buttons.Children.Add(Button(repo.IsFav(item.Id) ? "★ Retirer des favoris" : "☆ Ajouter aux favoris", () => { repo.ToggleFav(item.Id); Buttons(); }));
                if (progs.Count > 0) buttons.Children.Add(Button("Effacer la progression", () =>
                {
                    foreach (var p in progs) repo.RemoveProg(p.Id);
                    Buttons(); Episodes();
                }));
            }

            void Episodes()
            {
                seasons.Children.Clear(); episodes.Children.Clear();
                if (!series) return;
                if (data == null) { episodes.Children.Add(T("Chargement des épisodes…", 14, "TextLo")); return; }
                if (data.Seasons.Count == 0) { episodes.Children.Add(T("Aucun épisode disponible.", 14, "TextLo")); return; }
                if (season < 0) season = data.Seasons.Keys.First();
                foreach (var s in data.Seasons.Keys) seasons.Children.Add(Chip("Saison " + s, s == season, () => { season = s; Episodes(); }));
                foreach (var ep in data.Seasons[season])
                {
                    var p = repo.ProgOf($"E:{item.Rid}:{ep.Id}:{ep.Ext}");
                    episodes.Children.Add(new ContentPresenter
                    {
                        Content = new RowVm
                        {
                            Lead = "E" + ep.Num, Title = ep.Title,
                            Right = p?.Done == true ? "✓ Vu" : ep.DurSec > 0 ? ep.DurSec / 60 + " min" : null,
                            Progress01 = p is { Done: false, Dur: > 0 } ? (double)p.Pos / p.Dur : null,
                            Click = new Cmd(() => Play(EpReq(ep))),
                        },
                    });
                }
            }

            async void Fetch()
            {
                if (series)
                {
                    data = await repo.Series(item.Rid) ?? new SeriesInfo();
                    Meta(data.Meta); Episodes();
                }
                else Meta(await repo.VodMeta(item.Rid));
            }

            Meta(null); Buttons(); Episodes(); Fetch();
            var art = Picture(item.Icon, item.Name, 240, 360);
            art.VerticalAlignment = VerticalAlignment.Top;
            return Split(art, 270, new ScrollViewer { Content = info, VerticalScrollBarVisibility = ScrollBarVisibility.Auto });
        }

        // ---------------------------------------------------------------- Replay
        DateTime? replayDay;

        FrameworkElement Replay()
        {
            var channels = repo.Items("LIVE").Where(i => i.Archive > 0).OrderByDescending(i => repo.IsFav(i.Id)).ThenBy(i => i.Num).ThenBy(i => i.Name).ToList();
            if (channels.Count == 0)
                return Centered(T("Aucune chaîne en replay", 26),
                    T("Votre abonnement n'annonce pas de replay, ou les données ne sont pas encore à jour (Réglages > Actualiser les données).", 15, "TextLo", wrap: true));
            var ch = channels.FirstOrDefault(c => c.Rid == replayCh) ?? channels[0];
            var right = new ContentControl { Focusable = false, Content = T("Chargement des programmes…", 15, "TextLo") };

            async void Fetch()
            {
                var progs = await repo.ReplayList(ch);
                if (progs == null || progs.Count == 0)
                {
                    right.Content = T(progs == null ? "Impossible de charger les programmes de cette chaîne." : "Aucun programme en replay sur cette chaîne.", 15, "TextLo");
                    return;
                }
                static DateTime Day(long ms) => DateTimeOffset.FromUnixTimeMilliseconds(ms).ToLocalTime().Date;
                var days = progs.Select(p => Day(p.Start)).Distinct().ToList();
                void Show()
                {
                    var day = replayDay != null && days.Contains(replayDay.Value) ? replayDay.Value : days[0];
                    var chips = days.Select(d => (UIElement)Chip(d.ToString("ddd d MMM", Fr), d == day, () => { replayDay = d; Show(); })).ToArray();
                    var rows = progs.Where(p => Day(p.Start) == day).Select(p => new RowVm
                    {
                        Lead = Time(p.Start), Title = p.Title, Sub = p.Descr, Right = $"{(p.Stop - p.Start) / 60000} min",
                        Click = new Cmd(() => Play(repo.ReplayReq(ch, p))),
                    });
                    right.Content = Stack(Wrap(chips), Keep($"replay:{ch.Rid}:{day:d}", List(rows)));
                }
                Show();
            }

            Fetch();
            var options = channels.Select(c => (c.Rid, (repo.IsFav(c.Id) ? "★ " : "") + c.Name));
            return Split(CatList(options, ch.Rid, c => { replayCh = c; Render(); }), 260, right);
        }

        // ---------------------------------------------------------------- Réglages
        int settingsPage;     // 0 = menu, 1 = catégories masquées, 2 = mode Kids
        string settingsKind = "LIVE";
        Cat picker;

        static RowVm Line(string label, string value, Action click) => new() { Title = label, Right = value, Click = new Cmd(click) };

        FrameworkElement Settings()
        {
            if (settingsPage == 1) return HidePage();
            if (settingsPage == 2) return picker != null ? KidsPicker(picker) : KidsPage();

            var p = repo.Settings;
            static TV Cycle<TV>(TV[] list, TV cur) => list[(Array.IndexOf(list, cur) + 1) % list.Length];
            var langs = new[] { "fr", "en", "es", "de", "it", "pt", "ar", "" };
            static string Lang(string l) => l switch { "fr" => "Français", "en" => "Anglais", "es" => "Espagnol", "de" => "Allemand", "it" => "Italien", "pt" => "Portugais", "ar" => "Arabe", _ => "Automatique" };
            var last = p.LastSync == 0 ? "jamais" : $"il y a {(Repo.Now - p.LastSync) / 3600000} h";
            var a = repo.Account;
            void Set(Action change) { change(); repo.Save(); Render(); }

            var rows = new List<RowVm>
            {
                Line("Masquer des catégories", "Choisir ›", () => { settingsPage = 1; Render(); }),
                Line("Mode Kids : catégories autorisées", $"{repo.State.KidsCats.Count + (repo.State.KidsItems.Count == 0 ? 0 : 1)} réglage(s) ›", () => { settingsPage = 2; Render(); }),
                Line("Actualiser les données", repo.SyncMsg ?? (repo.EpgMsg != null ? "Guide en cours…" : repo.Error != null ? "Erreur" : "Dernière : " + last), () => _ = repo.Refresh()),
                Line("Format du flux en direct", p.LiveFmt == "ts" ? "TS (rapide)" : "HLS (m3u8)", () => Set(() => p.LiveFmt = p.LiveFmt == "ts" ? "m3u8" : "ts")),
                Line("Mémoire tampon", p.BufferSec + " s", () => Set(() => p.BufferSec = Cycle(new[] { 1, 3, 10, 25 }, p.BufferSec))),
                Line("Format d'image par défaut", PlayerView.Sizes[p.Resize], () => Set(() => p.Resize = (p.Resize + 1) % 3)),
                Line("Langue audio préférée", Lang(p.AudioLang), () => Set(() => p.AudioLang = Cycle(langs, p.AudioLang))),
                Line("Sous-titres", p.SubLang == "" ? "Désactivés" : Lang(p.SubLang), () => Set(() => p.SubLang = Cycle(new[] { "", "fr", "en" }, p.SubLang))),
                Line("Changer de compte", a.IsXtream ? "Xtream · " + a.Server.Replace("http://", "") + " ›" : "Lien M3U ›", () =>
                {
                    if (Confirm("Se déconnecter ? Identifiants, favoris et progression seront effacés de ce PC.")) repo.Logout();
                }),
            };
            var note = T("Les changements de lecture s'appliquent au prochain flux lancé.\nClavier en lecture : Espace pause · ← → 10 s · ↑ ↓ chaîne ou volume · F plein écran · M muet · Échap retour.", 13, "TextLo", wrap: true);
            note.Margin = new Thickness(0, 12, 0, 0);
            var page = new StackPanel { MaxWidth = 820 };
            foreach (var r in rows) page.Children.Add(new ContentPresenter { Content = r });
            page.Children.Add(note);
            return new ScrollViewer { Content = page, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        }

        UIElement[] KindChips() => new[] { ("LIVE", "Live"), ("VOD", "Films"), ("SERIES", "Séries") }
            .Select(k => (UIElement)Chip(k.Item2, settingsKind == k.Item1, () => { settingsKind = k.Item1; Render(); })).ToArray();

        FrameworkElement SettingsFrame(string title, string help, IEnumerable<UIElement> buttons, string key, IEnumerable<RowVm> rows)
        {
            var head = new StackPanel();
            var back = Button("← Retour", Back);
            back.HorizontalAlignment = HorizontalAlignment.Left;
            head.Children.Add(back);
            head.Children.Add(T(title, 21, "TextHi", FontWeights.SemiBold));
            head.Children.Add(T(help, 13.5, "TextLo", wrap: true));
            var bar = Wrap(buttons.ToArray()); bar.Margin = new Thickness(0, 10, 0, 6);
            return Stack(head, bar, Keep(key, List(rows)));
        }

        FrameworkElement HidePage()
        {
            var cats = repo.Catalog.Cats.Where(c => c.Kind == settingsKind).ToList();
            void All(bool hide)
            {
                foreach (var c in cats) { var k = $"{c.Kind}|{c.Id}"; if (hide) repo.State.Hidden.Add(k); else repo.State.Hidden.Remove(k); }
                repo.Save(); Render();
            }
            var rows = cats.Select(c =>
            {
                var k = $"{c.Kind}|{c.Id}";
                bool hidden = repo.State.Hidden.Contains(k);
                return new RowVm
                {
                    Title = c.Name, Dim = hidden, Right = hidden ? "Masquée" : "Visible",
                    Click = new Cmd(() => { if (!repo.State.Hidden.Remove(k)) repo.State.Hidden.Add(k); repo.Save(); Render(); }),
                };
            });
            return SettingsFrame("Masquer des catégories", "Une catégorie masquée disparaît de Live, Programme, Films et Séries.",
                KindChips().Append(Button("Tout masquer", () => All(true))).Append(Button("Tout afficher", () => All(false))), "hide:" + settingsKind, rows);
        }

        FrameworkElement KidsPage()
        {
            var picks = repo.State.KidsItems.Select(e => e.Split('|', 3)).Where(e => e.Length == 3 && e[0] == settingsKind).GroupBy(e => e[2]).ToDictionary(g => g.Key, g => g.Count());
            var rows = repo.Catalog.Cats.Where(c => c.Kind == settingsKind).Select(c =>
            {
                bool all = repo.State.KidsCats.Contains($"{c.Kind}|{c.Id}");
                int n = picks.GetValueOrDefault(c.Id);
                return new RowVm
                {
                    Title = c.Name, Dim = !all && n == 0, Right = all ? "✓ Toute la catégorie ›" : n > 0 ? $"{n} choisi(s) ›" : "›",
                    Click = new Cmd(() => { picker = c; Render(); }),
                };
            });
            return SettingsFrame("Mode Kids : contenus autorisés", "Ouvrez une catégorie pour cocher toute la catégorie, ou seulement certaines chaînes ou certains titres.",
                KindChips().Append(Button("Pré-cocher selon les noms", () => { repo.SuggestKids(); Render(); }))
                    .Append(Button("Tout décocher", () => { repo.State.KidsCats.Clear(); repo.State.KidsItems.Clear(); repo.Save(); Render(); })), "kids:" + settingsKind, rows);
        }

        FrameworkElement KidsPicker(Cat cat)
        {
            var list = repo.Catalog.Items.Where(i => i.Kind == cat.Kind && i.Cid == cat.Id).ToList();
            var key = $"{cat.Kind}|{cat.Id}";
            bool whole = repo.State.KidsCats.Contains(key);
            string Entry(Item i) => $"{cat.Kind}|{i.Id}|{cat.Id}";
            var mine = list.Select(Entry).Where(repo.State.KidsItems.Contains).ToHashSet();
            void Save(bool all, IEnumerable<string> picks)
            {
                if (all) repo.State.KidsCats.Add(key); else repo.State.KidsCats.Remove(key);
                repo.State.KidsItems.RemoveWhere(e => { var p = e.Split('|', 3); return p.Length == 3 && p[0] == cat.Kind && p[2] == cat.Id; });
                if (!all) repo.State.KidsItems.UnionWith(picks);
                repo.Save(); Render();
            }
            var rows = list.Select(i =>
            {
                bool on = whole || mine.Contains(Entry(i));
                return new RowVm
                {
                    Title = i.Name, Dim = !on, Right = on ? "✓" : "—",
                    Click = new Cmd(() =>
                    {
                        if (whole) Save(false, list.Where(x => x.Id != i.Id).Select(Entry));
                        else Save(false, on ? mine.Where(e => e != Entry(i)).ToList() : mine.Append(Entry(i)).ToList());
                    }),
                };
            });
            return SettingsFrame(cat.Name, $"{list.Count} éléments · cochez ceux qui sont autorisés en mode Kids.", new UIElement[]
            {
                Button(whole ? "✓ Toute la catégorie" : "Autoriser toute la catégorie", () => Save(!whole, Array.Empty<string>()), whole),
                Button("Tout décocher", () => Save(false, Array.Empty<string>())),
                Button("Tout cocher (un par un)", () => Save(false, list.Select(Entry).ToList())),
            }, "picker:" + key, rows);
        }
    }
}
