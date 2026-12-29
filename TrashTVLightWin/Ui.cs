using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace TrashTVLight
{
    public class Cmd : ICommand
    {
        readonly Action act;
        public Cmd(Action act) => this.act = act;
        public bool CanExecute(object p) => true;
        public void Execute(object p) => act();
        public event EventHandler CanExecuteChanged { add { } remove { } }
    }

    /// Une ligne de liste (voir le modèle dans App.xaml).
    public class RowVm
    {
        public string Lead { get; set; }
        public string Icon { get; set; }
        public bool HasIcon { get; set; }
        public string Title { get; set; }
        public string Sub { get; set; }
        public string Right { get; set; }
        public double? Progress01 { get; set; }
        public double Progress => Progress01 ?? 0;
        public bool Dim { get; set; }
        public bool? Fav { get; set; }
        public ICommand Click { get; set; }
        public ICommand Star { get; set; }
        public ContextMenu Menu { get; set; }

        static Visibility V(bool b) => b ? Visibility.Visible : Visibility.Collapsed;
        public Visibility LeadVis => V(Lead != null);
        public Visibility IconVis => V(HasIcon);
        public Visibility SubVis => V(!string.IsNullOrEmpty(Sub));
        public Visibility ProgressVis => V(Progress01 != null);
        public Visibility StarVis => V(Fav != null);
        public string StarText => Fav == true ? "★" : "☆";
        public Brush TitleBrush => Ui.Res(Dim ? "TextLo" : "TextHi");
    }

    /// Chargement des images en arrière-plan, avec l'identité de l'appli et un petit cache.
    public static class Img
    {
        static readonly Dictionary<string, BitmapImage> cache = new();
        static readonly SemaphoreSlim slots = new(6);

        /// L'image arrivée remplace les initiales affichées en attendant (les logos sont transparents).
        static void Show(Image image, BitmapImage source)
        {
            image.Source = source;
            if (image.Tag is UIElement letters) letters.Visibility = Visibility.Collapsed;
        }

        public static readonly DependencyProperty UrlProperty =
            DependencyProperty.RegisterAttached("Url", typeof(string), typeof(Img), new PropertyMetadata(null, OnUrl));
        public static void SetUrl(DependencyObject o, string v) => o.SetValue(UrlProperty, v);
        public static string GetUrl(DependencyObject o) => (string)o.GetValue(UrlProperty);

        static async void OnUrl(DependencyObject o, DependencyPropertyChangedEventArgs e)
        {
            var image = (Image)o;
            var url = e.NewValue as string;
            image.Source = null;
            if (string.IsNullOrWhiteSpace(url) || !url.StartsWith("http")) return;
            if (cache.TryGetValue(url, out var hit)) { Show(image, hit); return; }
            await slots.WaitAsync();
            try
            {
                if (GetUrl(o) != url) return;   // la ligne a été réutilisée entre-temps
                using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(10));
                var bytes = await Repo.Http.GetByteArrayAsync(url, cts.Token);
                var bmp = await Task.Run(() =>
                {
                    var b = new BitmapImage();
                    b.BeginInit();
                    b.CacheOption = BitmapCacheOption.OnLoad;
                    b.DecodePixelWidth = 300;
                    b.StreamSource = new MemoryStream(bytes);
                    b.EndInit();
                    b.Freeze();
                    return b;
                });
                if (cache.Count > 600) cache.Clear();
                cache[url] = bmp;
                if (GetUrl(o) == url) Show(image, bmp);
            }
            catch { }   // affiche illisible : on garde le fond uni
            finally { slots.Release(); }
        }
    }

    /// Petites briques d'interface.
    public static class Ui
    {
        public static Brush Res(string key) => (Brush)Application.Current.Resources[key];

        static void Set(string key, string color) =>
            Application.Current.Resources[key] = new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));

        public static void Theme(bool kids)
        {
            Set("Bg", kids ? "#16112E" : "#0D1013");
            Set("Surf", kids ? "#231C47" : "#171B20");
            Set("SurfHi", kids ? "#362B66" : "#242A31");
            Set("Accent", kids ? "#FFC857" : "#7FD1C7");
        }

        public static TextBlock T(string s, double size = 15, string color = "TextHi", FontWeight? weight = null, bool wrap = false)
        {
            var t = new TextBlock { Text = s, FontSize = size, FontWeight = weight ?? FontWeights.Normal, TextWrapping = wrap ? TextWrapping.Wrap : TextWrapping.NoWrap };
            t.SetResourceReference(TextBlock.ForegroundProperty, color);
            return t;
        }

        public static Button Tile(object content, Action click)
        {
            var b = new Button { Content = content, Style = (Style)Application.Current.Resources["Tile"] };
            if (click != null) b.Click += (_, _) => click();
            return b;
        }

        public static Button Button(string text, Action click, bool primary = false)
        {
            var label = T(text, 15, primary ? "Bg" : "TextHi", FontWeights.SemiBold);
            var b = Tile(label, click);
            b.Padding = new Thickness(18, 8, 18, 8);
            b.Margin = new Thickness(0, 0, 10, 0);
            b.VerticalAlignment = VerticalAlignment.Center;
            if (primary) b.SetResourceReference(Control.BackgroundProperty, "Accent");
            return b;
        }

        public static Button Chip(string text, bool selected, Action click)
        {
            var label = T(text, 14, selected ? "Bg" : "TextHi", selected ? FontWeights.SemiBold : FontWeights.Normal);
            var b = Tile(label, click);
            b.Padding = new Thickness(13, 6, 13, 6);
            b.Margin = new Thickness(0, 0, 8, 6);
            b.SetResourceReference(Control.BackgroundProperty, selected ? "Accent" : "Surf");
            return b;
        }

        public static StackPanel Row(params UIElement[] children)
        {
            var p = new StackPanel { Orientation = Orientation.Horizontal };
            foreach (var c in children) p.Children.Add(c);
            return p;
        }

        public static WrapPanel Wrap(params UIElement[] children)
        {
            var p = new WrapPanel();
            foreach (var c in children) p.Children.Add(c);
            return p;
        }

        /// Grille : les éléments en haut gardent leur hauteur, le dernier prend le reste.
        public static DockPanel Stack(params UIElement[] children)
        {
            var d = new DockPanel();
            for (int i = 0; i < children.Length; i++)
            {
                if (i < children.Length - 1) DockPanel.SetDock(children[i], Dock.Top);
                d.Children.Add(children[i]);
            }
            return d;
        }

        public static Grid Split(UIElement left, double width, UIElement right)
        {
            var g = new Grid();
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(width) });
            g.ColumnDefinitions.Add(new ColumnDefinition());
            ((FrameworkElement)left).Margin = new Thickness(0, 0, 24, 0);
            Grid.SetColumn(right, 1);
            g.Children.Add(left); g.Children.Add(right);
            return g;
        }

        public static ListBox List<TItem>(IEnumerable<TItem> items) => new() { ItemsSource = items.ToList() };

        /// Liste des catégories à gauche.
        public static DockPanel CatList(IEnumerable<(string id, string name)> options, string selected, Action<string> pick, UIElement header = null)
        {
            var list = new ListBox();
            Button current = null;
            foreach (var (id, name) in options)
            {
                var label = T(name, 15, id == selected ? "TextHi" : "TextLo");
                var b = Tile(label, () => pick(id));
                b.Padding = new Thickness(14, 8, 14, 8);
                b.Margin = new Thickness(0, 0, 8, 4);
                b.ToolTip = name;
                b.SetResourceReference(Control.BackgroundProperty, id == selected ? "SurfHi" : "Surf");
                list.Items.Add(b);
                if (id == selected) current = b;
            }
            if (current != null) list.Loaded += (_, _) => list.ScrollIntoView(current);
            return header == null ? Stack(list) : Stack(header, list);
        }

        public static FrameworkElement Picture(string url, string title, double w, double h, Stretch stretch = Stretch.UniformToFill)
        {
            var letters = T((title ?? "").Length >= 2 ? title[..2].ToUpperInvariant() : title ?? "", 20, "TextLo", FontWeights.Bold);
            letters.HorizontalAlignment = HorizontalAlignment.Center;
            letters.VerticalAlignment = VerticalAlignment.Center;
            var g = new Grid { Width = w, Height = h, ClipToBounds = true };
            g.SetResourceReference(Panel.BackgroundProperty, "SurfHi");
            g.Children.Add(letters);
            var picture = new Image { Stretch = stretch, Tag = letters };
            Img.SetUrl(picture, url);
            g.Children.Add(picture);
            return g;
        }

        public static ProgressBar Bar(double frac, double height = 4) => new()
        {
            Maximum = 1, Value = Math.Clamp(frac, 0, 1), Height = height, BorderThickness = new Thickness(0),
            Background = new SolidColorBrush(Color.FromArgb(0x44, 255, 255, 255)), Foreground = Res("Accent"),
        };

        public const double PosterW = 150;

        public static FrameworkElement Poster(string title, string sub, string img, double? progress, Action click, ContextMenu menu = null)
        {
            var art = new Grid();
            art.Children.Add(Picture(img, title, PosterW - 4, PosterW * 1.5 - 4));
            if (progress != null) { var bar = Bar(progress.Value, 5); bar.VerticalAlignment = VerticalAlignment.Bottom; art.Children.Add(bar); }
            var tile = Tile(art, click);
            tile.Width = PosterW; tile.Height = PosterW * 1.5;
            tile.ContextMenu = menu;
            System.Windows.Automation.AutomationProperties.SetName(tile, title);
            var name = T(title, 13, "TextHi", FontWeights.Medium, true);
            name.MaxHeight = 36; name.Margin = new Thickness(0, 6, 0, 0); name.ToolTip = title;
            var p = new StackPanel { Width = PosterW, Margin = new Thickness(0, 0, 16, 16) };
            p.Children.Add(tile); p.Children.Add(name);
            if (sub != null) p.Children.Add(T(sub, 12, "TextLo"));
            return p;
        }

        public static FrameworkElement ChannelCard(string name, string icon, Action click, ContextMenu menu = null)
        {
            var p = new DockPanel { Margin = new Thickness(12) };
            var pic = Picture(icon, name, 42, 42, Stretch.Uniform);
            pic.HorizontalAlignment = HorizontalAlignment.Left;
            DockPanel.SetDock(pic, Dock.Top);
            p.Children.Add(pic);
            var label = T(name, 14, "TextHi", FontWeights.SemiBold);
            label.VerticalAlignment = VerticalAlignment.Bottom;
            p.Children.Add(label);
            var t = Tile(p, click);
            t.Width = 200; t.Height = 112; t.ContextMenu = menu; t.ToolTip = name;
            t.Margin = new Thickness(0, 0, 14, 14);
            return t;
        }

        /// Menu du clic droit.
        public static ContextMenu Menu(params (string label, Action act)[] entries)
        {
            var m = new ContextMenu();
            foreach (var (label, act) in entries)
            {
                var mi = new MenuItem { Header = label };
                mi.Click += (_, _) => act();
                m.Items.Add(mi);
            }
            return m;
        }

        public static bool Confirm(string text) =>
            MessageBox.Show(Application.Current.MainWindow, text, "TrashTV Light", MessageBoxButton.OKCancel, MessageBoxImage.Question) == MessageBoxResult.OK;

        public static string Time(long ms) => DateTimeOffset.FromUnixTimeMilliseconds(ms).ToLocalTime().ToString("HH:mm");

        public static string Dur(long ms)
        {
            var t = TimeSpan.FromMilliseconds(Math.Max(0, ms));
            return t.TotalHours >= 1 ? $"{(int)t.TotalHours}:{t.Minutes:00}:{t.Seconds:00}" : $"{t.Minutes}:{t.Seconds:00}";
        }
    }

    /// Grille d'affiches virtualisée : seules les rangées visibles sont construites.
    public class PosterGrid : ListBox
    {
        class RowHost : ContentControl
        {
            public RowHost() { Focusable = false; DataContextChanged += (_, e) => Content = e.NewValue is List<Func<UIElement>> row ? Ui.Row(row.Select(f => f()).ToArray()) : null; }
        }

        readonly List<Func<UIElement>> cells;
        int columns;

        public PosterGrid(List<Func<UIElement>> cells)
        {
            this.cells = cells;
            SetResourceReference(StyleProperty, typeof(ListBox));   // le style du thème ne s'applique pas aux sous-classes
            var f = new FrameworkElementFactory(typeof(RowHost));
            ItemTemplate = new DataTemplate { VisualTree = f };
            VirtualizingPanel.SetVirtualizationMode(this, VirtualizationMode.Standard);
            SizeChanged += (_, _) =>
            {
                int c = Math.Max(1, (int)((ActualWidth - 20) / (Ui.PosterW + 16)));
                if (c == columns) return;
                columns = c;
                ItemsSource = this.cells.Chunk(c).Select(x => x.ToList()).ToList();
            };
        }
    }
}
