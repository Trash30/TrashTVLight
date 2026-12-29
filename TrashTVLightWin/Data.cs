using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Xml;

namespace TrashTVLight
{
    public class Account
    {
        public string Type { get; set; } = "XTREAM";
        public string Server { get; set; } = "";
        public string User { get; set; } = "";
        public string Pass { get; set; } = "";
        public string M3u { get; set; } = "";
        public bool IsXtream => Type == "XTREAM";
    }

    public class Cat
    {
        public string Kind { get; set; }
        public string Id { get; set; }
        public string Name { get; set; }
    }

    public class Item
    {
        public string Id { get; set; }       // L:123, V:456, S:789
        public string Kind { get; set; }     // LIVE | VOD | SERIES
        public string Rid { get; set; }
        public string Name { get; set; }
        public string Cid { get; set; }
        public string Icon { get; set; }
        public int Num { get; set; }
        public string EpgId { get; set; }
        public string Url { get; set; }      // M3U uniquement
        public string Ext { get; set; }
        public string Rating { get; set; }
        public long Added { get; set; }
        public int Archive { get; set; }     // jours de replay, 0 = aucun
    }

    public class Catalog
    {
        public List<Cat> Cats { get; set; } = new();
        public List<Item> Items { get; set; } = new();
        public string EpgUrl { get; set; }
    }

    public class Prog
    {
        public string Id { get; set; }
        public string Kind { get; set; }     // LIVE | VOD | EP
        public string Title { get; set; }
        public string Sub { get; set; }
        public string Poster { get; set; }
        public string Url { get; set; }      // jamais enregistrée pour Xtream : elle contient le mot de passe
        public long Pos { get; set; }
        public long Dur { get; set; }
        public long Updated { get; set; }
        public bool Done { get; set; }
    }

    public class Settings
    {
        public string LiveFmt { get; set; } = "ts";
        public int BufferSec { get; set; } = 3;
        public int Resize { get; set; }
        public string AudioLang { get; set; } = "fr";
        public string SubLang { get; set; } = "";
        public int SortVod { get; set; }
        public int SortSeries { get; set; }
        public int Volume { get; set; } = 90;
        public long LastSync { get; set; }
    }

    public class State
    {
        public Settings Settings { get; set; } = new();
        public Dictionary<string, long> Favs { get; set; } = new();
        public Dictionary<string, Prog> Progress { get; set; } = new();
        public HashSet<string> Hidden { get; set; } = new();     // "KIND|cid"
        public HashSet<string> KidsCats { get; set; } = new();   // "KIND|cid"
        public HashSet<string> KidsItems { get; set; } = new();  // "KIND|id|cid"
    }

    public class Epg { public long Start, Stop; public string Title, Descr; }
    public class Ep { public string Id, Title, Ext; public int Num, Season, DurSec; }
    public class Meta { public string Plot, Genre, Year, Rating, Duration; }
    public class SeriesInfo { public Meta Meta; public SortedDictionary<int, List<Ep>> Seasons = new(); }
    public class ReplayProg { public string Title, Descr, ServerStart; public long Start, Stop; }

    public class PlayReq
    {
        public string Id, Kind, Title, Sub, Poster, Url, EpgId;
        public long StartMs;
        public List<Item> Zap;
    }

    public class Repo
    {
        public const string UA = "TrashTVLight/1.0";
        public static readonly HttpClient Http = CreateHttp();

        static HttpClient CreateHttp()
        {
            var c = new HttpClient { Timeout = TimeSpan.FromMinutes(5) };
            c.DefaultRequestHeaders.UserAgent.ParseAdd(UA);
            return c;
        }

        readonly string dir = Environment.GetEnvironmentVariable("TTL_DATA")
            ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "TrashTVLight");
        string AccountFile => Path.Combine(dir, "compte.dat");
        string CatalogFile => Path.Combine(dir, "catalogue.json");
        string StateFile => Path.Combine(dir, "etat.json");

        public Account Account;
        public Catalog Catalog = new();
        public State State = new();
        public Dictionary<string, List<Epg>> Guide = new();
        public bool Kids;
        public string SyncMsg, EpgMsg, Error;
        public event Action Changed;       // état de synchro ou contenu modifié
        readonly SemaphoreSlim gate = new(1, 1);
        int generation;                    // change à chaque connexion / déconnexion

        public Settings Settings => State.Settings;
        public static long Now => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

        public Repo()
        {
            Directory.CreateDirectory(dir);
            State = Load<State>(StateFile) ?? new State();
            Account = LoadAccount();
            if (Account != null) Catalog = Load<Catalog>(CatalogFile) ?? new Catalog();
        }

        static T Load<T>(string file) where T : class
        {
            try { return File.Exists(file) ? JsonSerializer.Deserialize<T>(File.ReadAllBytes(file)) : null; }
            catch { return null; }
        }

        static void Store<T>(string file, T value)
        {
            var tmp = file + ".tmp";
            File.WriteAllBytes(tmp, JsonSerializer.SerializeToUtf8Bytes(value));
            File.Move(tmp, file, true);
        }

        public void Save() { lock (State) Store(StateFile, State); }

        // ---------- Identifiants, chiffrés par Windows pour la session de l'utilisateur ----------
        Account LoadAccount()
        {
            try
            {
                if (!File.Exists(AccountFile)) return null;
                var raw = ProtectedData.Unprotect(File.ReadAllBytes(AccountFile), null, DataProtectionScope.CurrentUser);
                return JsonSerializer.Deserialize<Account>(raw);
            }
            catch { return null; }
        }

        void SaveAccount(Account a) =>
            File.WriteAllBytes(AccountFile, ProtectedData.Protect(JsonSerializer.SerializeToUtf8Bytes(a), null, DataProtectionScope.CurrentUser));

        static string NormServer(string s)
        {
            var x = s.Trim().TrimEnd('/');
            if (!x.StartsWith("http://") && !x.StartsWith("https://")) x = "http://" + x;
            return x;
        }

        static string Enc(string s) => Uri.EscapeDataString(s);

        string Api(Account a, string action = null, string extra = "") =>
            $"{a.Server}/player_api.php?username={Enc(a.User)}&password={Enc(a.Pass)}" + (action == null ? "" : "&action=" + action) + extra;

        public async Task<string> Login(Account a)
        {
            try
            {
                if (a.IsXtream)
                {
                    if (string.IsNullOrWhiteSpace(a.Server) || string.IsNullOrWhiteSpace(a.User) || string.IsNullOrWhiteSpace(a.Pass)) return "Remplissez tous les champs";
                    a = new Account { Type = "XTREAM", Server = NormServer(a.Server), User = a.User.Trim(), Pass = a.Pass.Trim() };
                    using var doc = JsonDocument.Parse(await Http.GetStringAsync(Api(a)));
                    if (!doc.RootElement.TryGetProperty("user_info", out var ui)) return "Réponse inattendue du serveur";
                    if (S(ui, "auth") != "1") return "Identifiants refusés";
                    var st = S(ui, "status");
                    if (st != null && !st.Equals("Active", StringComparison.OrdinalIgnoreCase)) return "Abonnement : " + st;
                }
                else
                {
                    if (string.IsNullOrWhiteSpace(a.M3u)) return "Saisissez l'URL de la playlist";
                    a = new Account { Type = "M3U", M3u = a.M3u.Trim() };
                    using var r = await Http.GetAsync(a.M3u, HttpCompletionOption.ResponseHeadersRead);
                    r.EnsureSuccessStatusCode();
                    using var s = await r.Content.ReadAsStreamAsync();
                    var buf = new byte[64];
                    int n = await s.ReadAtLeastAsync(buf, buf.Length, false);
                    if (!Encoding.UTF8.GetString(buf, 0, n).Contains("#EXTM3U")) return "Ce lien n'est pas une playlist M3U";
                }
                SaveAccount(a);
                generation++;
                Account = a;
                Catalog = new Catalog();
                Guide = new();
                _ = Refresh();
                return null;
            }
            catch (Exception e) { return Clean(e.Message); }
        }

        public void Logout()
        {
            generation++;
            Account = null;
            Catalog = new Catalog();
            Guide = new();
            State.Favs.Clear(); State.Progress.Clear(); State.Hidden.Clear(); State.KidsCats.Clear(); State.KidsItems.Clear();
            State.Settings.LastSync = 0;
            Kids = false; Error = null;
            File.Delete(AccountFile); File.Delete(CatalogFile);
            Save();
            Changed?.Invoke();
        }

        /// Les messages d'erreur réseau ne doivent jamais afficher le mot de passe.
        string Clean(string msg)
        {
            if (Account != null && Account.Pass.Length > 0) msg = msg.Replace(Account.Pass, "•••").Replace(Enc(Account.Pass), "•••");
            return msg;
        }

        // ---------- Synchronisation ----------
        public async Task Refresh()
        {
            var a = Account;
            if (a == null) return;
            var gen = generation;
            await gate.WaitAsync();
            try
            {
                if (gen != generation) return;
                Error = null;
                try
                {
                    SyncMsg = "Connexion…"; Changed?.Invoke();
                    var progress = new Progress<string>(m => { if (gen == generation && SyncMsg != null) { SyncMsg = m; Changed?.Invoke(); } });
                    var old = Catalog;
                    var cat = await Task.Run(() => a.IsXtream ? SyncXtream(a, old, progress) : SyncM3u(a, old, progress));
                    if (gen != generation) return;
                    Catalog = cat;
                    Store(CatalogFile, cat);
                    Settings.LastSync = Now; Save();
                }
                catch (Exception e) { if (gen == generation) Error = "Chargement impossible : " + Clean(e.Message); }
                SyncMsg = null; Changed?.Invoke();
                try
                {
                    EpgMsg = "Guide TV en cours de mise à jour…"; Changed?.Invoke();
                    var c = Catalog;
                    var g = await Task.Run(() => SyncEpg(a, c));
                    if (gen == generation && g != null) Guide = g;
                }
                catch { }
                EpgMsg = null; Changed?.Invoke();
            }
            finally { SyncMsg = null; EpgMsg = null; gate.Release(); }
        }

        static string S(JsonElement o, string key)
        {
            if (o.ValueKind != JsonValueKind.Object || !o.TryGetProperty(key, out var v)) return null;
            var s = v.ValueKind switch { JsonValueKind.String => v.GetString(), JsonValueKind.Number => v.GetRawText(), JsonValueKind.True => "1", JsonValueKind.False => "0", _ => null };
            return string.IsNullOrWhiteSpace(s) ? null : s;
        }

        static long L(string s) => long.TryParse(s, out var v) ? v : 0;

        static async Task<JsonDocument> GetJson(string url)
        {
            using var r = await Http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead);
            r.EnsureSuccessStatusCode();
            using var s = await r.Content.ReadAsStreamAsync();
            return await JsonDocument.ParseAsync(s);
        }

        /// Garde-fou : une réponse vide ou très réduite du serveur ne doit jamais vider le catalogue.
        static void Merge(Catalog result, Catalog old, string kind, List<Cat> cats, List<Item> items)
        {
            var oldItems = old.Items.Where(i => i.Kind == kind).ToList();
            if (oldItems.Count > 0 && (items.Count == 0 || (oldItems.Count >= 50 && items.Count < oldItems.Count / 2)))
            {
                cats = old.Cats.Where(c => c.Kind == kind).ToList();
                items = oldItems;
            }
            result.Cats.AddRange(cats);
            result.Items.AddRange(items);
        }

        async Task<Catalog> SyncXtream(Account a, Catalog old, IProgress<string> progress)
        {
            var result = new Catalog();
            var defs = new[] {
                ("LIVE", "get_live_categories", "get_live_streams", "chaînes"),
                ("VOD", "get_vod_categories", "get_vod_streams", "films"),
                ("SERIES", "get_series_categories", "get_series", "séries") };
            foreach (var (kind, catAct, listAct, label) in defs)
            {
                progress.Report($"Chargement des {label}…");
                var cats = new List<Cat>();
                using (var doc = await GetJson(Api(a, catAct)))
                    foreach (var o in doc.RootElement.EnumerateArray())
                    {
                        var id = S(o, "category_id");
                        if (id != null) cats.Add(new Cat { Kind = kind, Id = id, Name = S(o, "category_name") ?? id });
                    }
                var known = cats.Select(c => c.Id).ToHashSet();
                var items = new Dictionary<string, Item>();
                int n = 0;
                using (var doc = await GetJson(Api(a, listAct)))
                    foreach (var o in doc.RootElement.EnumerateArray())
                    {
                        var name = S(o, "name");
                        var rid = S(o, kind == "SERIES" ? "series_id" : "stream_id");
                        if (name == null || rid == null) continue;
                        var cid = S(o, "category_id") ?? "0";
                        if (known.Add(cid)) cats.Add(new Cat { Kind = kind, Id = cid, Name = "Autres" });
                        var it = new Item { Kind = kind, Rid = rid, Name = name, Cid = cid, Rating = S(o, "rating") };
                        if (kind == "LIVE")
                        {
                            it.Id = "L:" + rid; it.Icon = S(o, "stream_icon"); it.Rating = null;
                            it.Num = int.TryParse(S(o, "num"), out var num) ? num : ++n;
                            it.EpgId = S(o, "epg_channel_id")?.ToLowerInvariant();
                            it.Archive = S(o, "tv_archive") == "1" ? (int)Math.Max(1, L(S(o, "tv_archive_duration"))) : 0;
                        }
                        else if (kind == "VOD") { it.Id = "V:" + rid; it.Icon = S(o, "stream_icon"); it.Ext = S(o, "container_extension"); it.Added = L(S(o, "added")); }
                        else { it.Id = "S:" + rid; it.Icon = S(o, "cover"); it.Added = L(S(o, "last_modified")); }
                        items[it.Id] = it;
                    }
                Merge(result, old, kind, cats, items.Values.ToList());
            }
            return result;
        }

        static string Hash(string s) => Convert.ToHexString(SHA1.HashData(Encoding.UTF8.GetBytes(s)), 0, 8);

        async Task<Catalog> SyncM3u(Account a, Catalog old, IProgress<string> progress)
        {
            progress.Report("Chargement de la playlist…");
            var attr = new Regex("([\\w-]+)=\"([^\"]*)\"");
            var cats = new Dictionary<string, Cat>();
            var items = new Dictionary<string, Item>();
            string epgUrl = null, name = null;
            Dictionary<string, string> at = null;
            int n = 0;
            Dictionary<string, string> Attrs(string line)
            {
                var d = new Dictionary<string, string>();
                foreach (Match m in attr.Matches(line)) d[m.Groups[1].Value.ToLowerInvariant()] = m.Groups[2].Value;
                return d;
            }
            string Get(Dictionary<string, string> d, string k) => d.TryGetValue(k, out var v) && v.Length > 0 ? v : null;

            using var r = await Http.GetAsync(a.M3u, HttpCompletionOption.ResponseHeadersRead);
            r.EnsureSuccessStatusCode();
            using var reader = new StreamReader(await r.Content.ReadAsStreamAsync(), Encoding.UTF8);
            string line;
            while ((line = await reader.ReadLineAsync()) != null)
            {
                var t = line.Trim();
                if (t.StartsWith("#EXTM3U"))
                {
                    var d = Attrs(t);
                    epgUrl = (Get(d, "url-tvg") ?? Get(d, "x-tvg-url"))?.Split(',')[0].Trim();
                }
                else if (t.StartsWith("#EXTINF"))
                {
                    at = Attrs(t);
                    var comma = t.LastIndexOf(',');
                    name = comma >= 0 ? t[(comma + 1)..].Trim() : "";
                    if (name.Length == 0) name = Get(at, "tvg-name") ?? "?";
                }
                else if (t.Length > 0 && !t.StartsWith("#") && at != null)
                {
                    var lower = t.ToLowerInvariant();
                    var kind = lower.Contains("/movie/") || lower.Contains("/series/") || lower.EndsWith(".mp4") || lower.EndsWith(".mkv") || lower.EndsWith(".avi") ? "VOD" : "LIVE";
                    var group = Get(at, "group-title") ?? "Autres";
                    cats.TryAdd(kind + "|" + group, new Cat { Kind = kind, Id = group, Name = group });
                    var rid = Hash(t + "\n" + name);
                    var id = (kind == "LIVE" ? "L:" : "V:") + rid;
                    items[id] = new Item { Id = id, Kind = kind, Rid = rid, Name = name, Cid = group, Icon = Get(at, "tvg-logo"), Num = kind == "LIVE" ? ++n : 0, EpgId = Get(at, "tvg-id")?.ToLowerInvariant(), Url = t };
                    at = null;
                }
            }
            var result = new Catalog { EpgUrl = epgUrl };
            foreach (var kind in new[] { "LIVE", "VOD", "SERIES" })
                Merge(result, old, kind, cats.Values.Where(c => c.Kind == kind).ToList(), items.Values.Where(i => i.Kind == kind).ToList());
            return result;
        }

        // ---------- Guide TV (XMLTV) ----------
        static long ParseTime(string s)
        {
            s = s.Trim();
            var utc = DateTime.ParseExact(s[..14], "yyyyMMddHHmmss", CultureInfo.InvariantCulture);
            var rest = s[14..].Trim();
            var off = TimeSpan.Zero;
            if (rest.Length >= 5 && (rest[0] == '+' || rest[0] == '-'))
            {
                off = new TimeSpan(int.Parse(rest.Substring(1, 2)), int.Parse(rest.Substring(3, 2)), 0);
                if (rest[0] == '-') off = -off;
            }
            return new DateTimeOffset(utc, off).ToUnixTimeMilliseconds();
        }

        async Task<Dictionary<string, List<Epg>>> SyncEpg(Account a, Catalog c)
        {
            var url = a.IsXtream ? $"{a.Server}/xmltv.php?username={Enc(a.User)}&password={Enc(a.Pass)}" : c.EpgUrl;
            if (url == null) return null;
            var ids = c.Items.Where(i => i.Kind == "LIVE" && !string.IsNullOrEmpty(i.EpgId)).Select(i => i.EpgId).ToHashSet();
            if (ids.Count == 0) return null;
            using var r = await Http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead);
            r.EnsureSuccessStatusCode();
            var buffered = new BufferedStream(await r.Content.ReadAsStreamAsync(), 65536);
            var head = new byte[2];
            int got = await buffered.ReadAtLeastAsync(head, 2, false);
            Stream input = new Prefixed(head, got, buffered);
            if (got == 2 && head[0] == 0x1f && head[1] == 0x8b) input = new GZipStream(input, CompressionMode.Decompress);

            var now = Now;
            var map = new Dictionary<string, List<Epg>>();
            using var x = XmlReader.Create(input, new XmlReaderSettings { DtdProcessing = DtdProcessing.Ignore, IgnoreWhitespace = true });
            while (x.ReadToFollowing("programme"))
            {
                var ch = x.GetAttribute("channel")?.ToLowerInvariant();
                var st = x.GetAttribute("start"); var sp = x.GetAttribute("stop");
                if (ch == null || st == null || sp == null || !ids.Contains(ch)) continue;
                long s, e;
                try { s = ParseTime(st); e = ParseTime(sp); } catch { continue; }
                if (e <= now - 2 * 3600_000L || s >= now + 60 * 3600_000L) continue;
                string title = null, desc = null;
                using (var sub = x.ReadSubtree())
                {
                    sub.Read(); sub.Read();
                    while (!sub.EOF)
                    {
                        if (sub.NodeType == XmlNodeType.Element && sub.Name == "title" && title == null) title = sub.ReadElementContentAsString();
                        else if (sub.NodeType == XmlNodeType.Element && sub.Name == "desc" && desc == null) desc = sub.ReadElementContentAsString();
                        else sub.Read();
                    }
                }
                if (title == null) continue;
                if (!map.TryGetValue(ch, out var list)) map[ch] = list = new List<Epg>();
                list.Add(new Epg { Start = s, Stop = e, Title = title, Descr = desc });
            }
            foreach (var k in map.Keys.ToList()) map[k] = map[k].GroupBy(p => p.Start).Select(g => g.First()).OrderBy(p => p.Start).ToList();
            return map;
        }

        /// Remet devant le flux les octets lus pour détecter la compression.
        class Prefixed : Stream
        {
            readonly byte[] head; readonly int len; int pos; readonly Stream rest;
            public Prefixed(byte[] head, int len, Stream rest) { this.head = head; this.len = len; this.rest = rest; }
            public override int Read(byte[] buffer, int offset, int count)
            {
                if (pos >= len) return rest.Read(buffer, offset, count);
                int n = Math.Min(count, len - pos);
                Array.Copy(head, pos, buffer, offset, n); pos += n;
                return n;
            }
            public override bool CanRead => true;
            public override bool CanSeek => false;
            public override bool CanWrite => false;
            public override long Length => throw new NotSupportedException();
            public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
            public override void Flush() { }
            public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
            public override void SetLength(long value) => throw new NotSupportedException();
            public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        }

        public List<Epg> NowNext(string epgId) =>
            epgId != null && Guide.TryGetValue(epgId, out var l) ? l.Where(p => p.Stop > Now).Take(2).ToList() : new();

        // ---------- URLs de lecture ----------
        public string UrlOf(Item i)
        {
            if (i.Url != null) return i.Url;
            var a = Account;
            return i.Kind == "LIVE"
                ? $"{a.Server}/live/{Enc(a.User)}/{Enc(a.Pass)}/{i.Rid}.{Settings.LiveFmt}"
                : $"{a.Server}/movie/{Enc(a.User)}/{Enc(a.Pass)}/{i.Rid}.{i.Ext ?? "mp4"}";
        }

        public string EpisodeUrl(string epId, string ext) =>
            $"{Account.Server}/series/{Enc(Account.User)}/{Enc(Account.Pass)}/{epId}.{ext}";

        public PlayReq LiveReq(Item i, List<Item> zap) =>
            new() { Id = i.Id, Kind = "LIVE", Title = i.Name, Poster = i.Icon, Url = UrlOf(i), Zap = zap, EpgId = i.EpgId };

        /// Reconstruit la lecture depuis une entrée « Reprendre » (l'URL Xtream n'est pas enregistrée).
        public PlayReq ResumeReq(Prog p)
        {
            var id = p.Id.StartsWith("K~") ? p.Id[2..] : p.Id;
            var url = p.Url;
            if (url == null)
            {
                var parts = id.Split(':');
                if (parts[0] == "E" && parts.Length == 4) url = EpisodeUrl(parts[2], parts[3]);
                else if (parts[0] == "R" && parts.Length == 6) url = TimeshiftUrl(parts[1], parts[3], parts[4] + ":" + parts[5]);
                else
                {
                    var item = Catalog.Items.FirstOrDefault(i => i.Id == id);
                    if (item == null) return null;
                    url = UrlOf(item);
                }
            }
            var kind = id.StartsWith("E:") ? "EP" : p.Kind;
            return new PlayReq { Id = id, Kind = kind, Title = p.Title, Sub = p.Sub, Poster = p.Poster, Url = url, StartMs = Math.Max(0, p.Pos - 3000) };
        }

        // ---------- Replay (Xtream) ----------
        public async Task<List<ReplayProg>> ReplayList(Item ch)
        {
            var a = Account;
            if (a == null) return null;
            try
            {
                using var doc = await GetJson(Api(a, "get_simple_data_table", "&stream_id=" + ch.Rid));
                var res = new List<ReplayProg>();
                if (!doc.RootElement.TryGetProperty("epg_listings", out var arr) || arr.ValueKind != JsonValueKind.Array) return res;
                long now = Now, min = now - ch.Archive * 86_400_000L;
                static string Text(string s)
                {
                    if (s == null) return null;
                    try { s = Encoding.UTF8.GetString(Convert.FromBase64String(s)); } catch { }
                    return string.IsNullOrWhiteSpace(s) ? null : s;
                }
                foreach (var o in arr.EnumerateArray())
                {
                    long st = L(S(o, "start_timestamp")) * 1000, sp = L(S(o, "stop_timestamp")) * 1000;
                    var server = S(o, "start");
                    if (st == 0 || sp > now || st < min || sp <= st || server == null || server.Length < 16) continue;
                    res.Add(new ReplayProg { Title = Text(S(o, "title")) ?? "Programme", Descr = Text(S(o, "description")), Start = st, Stop = sp, ServerStart = server });
                }
                return res.GroupBy(p => p.Start).Select(g => g.First()).OrderByDescending(p => p.Start).ToList();
            }
            catch { return null; }
        }

        string TimeshiftUrl(string rid, string minutes, string start) =>
            $"{Account.Server}/timeshift/{Enc(Account.User)}/{Enc(Account.Pass)}/{minutes}/{start}/{rid}.{Settings.LiveFmt}";

        public PlayReq ReplayReq(Item ch, ReplayProg p)
        {
            // Format attendu par le serveur : AAAA-MM-JJ:HH-MM, dans son propre fuseau
            var start = p.ServerStart[..10] + ":" + p.ServerStart.Substring(11, 5).Replace(':', '-');
            var min = ((p.Stop - p.Start) / 60000).ToString();
            return new PlayReq { Id = $"R:{ch.Rid}:{p.Start}:{min}:{start}", Kind = "VOD", Title = p.Title, Sub = ch.Name, Poster = ch.Icon, Url = TimeshiftUrl(ch.Rid, min, start) };
        }

        // ---------- Fiches ----------
        public async Task<Meta> VodMeta(string rid)
        {
            if (Account?.IsXtream != true) return null;
            try
            {
                using var doc = await GetJson(Api(Account, "get_vod_info", "&vod_id=" + rid));
                var i = doc.RootElement.GetProperty("info");
                return new Meta { Plot = S(i, "plot") ?? S(i, "description"), Genre = S(i, "genre"), Year = Year(S(i, "releasedate") ?? S(i, "release_date")), Rating = S(i, "rating"), Duration = S(i, "duration") };
            }
            catch { return null; }
        }

        static string Year(string s) => s is { Length: >= 4 } ? s[..4] : s;

        public async Task<SeriesInfo> Series(string rid)
        {
            if (Account?.IsXtream != true) return null;
            try
            {
                using var doc = await GetJson(Api(Account, "get_series_info", "&series_id=" + rid));
                var root = doc.RootElement;
                var res = new SeriesInfo { Meta = new Meta() };
                if (root.TryGetProperty("info", out var i) && i.ValueKind == JsonValueKind.Object)
                    res.Meta = new Meta { Plot = S(i, "plot"), Genre = S(i, "genre"), Year = Year(S(i, "releaseDate") ?? S(i, "release_date")), Rating = S(i, "rating") };
                void Parse(JsonElement arr, int season)
                {
                    if (arr.ValueKind != JsonValueKind.Array) return;
                    var list = new List<Ep>();
                    foreach (var o in arr.EnumerateArray())
                    {
                        var id = S(o, "id");
                        if (id == null) continue;
                        var inf = o.TryGetProperty("info", out var x) ? x : default;
                        list.Add(new Ep { Id = id, Title = S(o, "title") ?? "Épisode", Num = (int)L(S(o, "episode_num")), Season = S(o, "season") != null ? (int)L(S(o, "season")) : season, Ext = S(o, "container_extension") ?? "mp4", DurSec = (int)L(S(inf, "duration_secs")) });
                    }
                    res.Seasons[season] = list;
                }
                if (root.TryGetProperty("episodes", out var eps))
                {
                    if (eps.ValueKind == JsonValueKind.Object) foreach (var p in eps.EnumerateObject()) Parse(p.Value, (int)L(p.Name));
                    else if (eps.ValueKind == JsonValueKind.Array) { int s = 1; foreach (var v in eps.EnumerateArray()) Parse(v, s++); }
                }
                return res;
            }
            catch { return null; }
        }

        // ---------- Listes, masquage et mode Kids ----------
        bool KidAllowed(Item i) => State.KidsCats.Contains($"{i.Kind}|{i.Cid}") || State.KidsItems.Contains($"{i.Kind}|{i.Id}|{i.Cid}");

        public bool Visible(Item i) => Kids ? KidAllowed(i) : !State.Hidden.Contains($"{i.Kind}|{i.Cid}");

        public List<Cat> Cats(string kind)
        {
            var all = Catalog.Cats.Where(c => c.Kind == kind);
            if (!Kids) return all.Where(c => !State.Hidden.Contains($"{kind}|{c.Id}")).ToList();
            var part = State.KidsItems.Select(e => e.Split('|', 3)).Where(e => e.Length == 3 && e[0] == kind).Select(e => e[2]).ToHashSet();
            return all.Where(c => State.KidsCats.Contains($"{kind}|{c.Id}") || part.Contains(c.Id)).ToList();
        }

        public IEnumerable<Item> Items(string kind) => Catalog.Items.Where(i => i.Kind == kind && Visible(i));
        public List<Item> InCat(string kind, string cid) => Items(kind).Where(i => i.Cid == cid).OrderBy(i => i.Num).ThenBy(i => i.Name).ToList();
        public List<Item> AllLive() => Items("LIVE").OrderBy(i => i.Num).ThenBy(i => i.Name).ToList();

        /// Les favoris et l'historique du mode Kids sont stockés avec l'id préfixé « K~ ».
        public string Pid(string id) => Kids ? "K~" + id : id;
        bool Mine(string key) => key.StartsWith("K~") == Kids;

        public bool IsFav(string id) => State.Favs.ContainsKey(Pid(id));

        public void ToggleFav(string id)
        {
            var k = Pid(id);
            if (!State.Favs.Remove(k)) State.Favs[k] = Now;
            Save();
        }

        public List<Item> Favs(string kind)
        {
            var byId = Items(kind).GroupBy(i => Pid(i.Id)).ToDictionary(g => g.Key, g => g.First());
            return State.Favs.OrderByDescending(f => f.Value).Where(f => byId.ContainsKey(f.Key)).Select(f => byId[f.Key]).ToList();
        }

        public List<Prog> ContinueList() => State.Progress.Values.Where(p => Mine(p.Id) && p.Kind != "LIVE" && !p.Done).OrderByDescending(p => p.Updated).Take(30).ToList();
        public List<Prog> RecentLive() => State.Progress.Values.Where(p => Mine(p.Id) && p.Kind == "LIVE").OrderByDescending(p => p.Updated).Take(20).ToList();
        public Prog ProgOf(string id) => State.Progress.GetValueOrDefault(Pid(id));
        public List<Prog> ProgsStarting(string prefix) => State.Progress.Values.Where(p => p.Id.StartsWith(Pid(prefix))).ToList();

        public void RemoveProg(string key) { State.Progress.Remove(key); Save(); }

        public void TouchRecent(PlayReq r)
        {
            var k = Pid(r.Id);
            State.Progress[k] = new Prog { Id = k, Kind = "LIVE", Title = r.Title, Poster = r.Poster, Updated = Now };
            Save();
        }

        public void SaveProgress(PlayReq r, long pos, long dur)
        {
            if (r.Kind == "LIVE" || dur <= 0 || pos < 5000 || Account == null) return;
            var k = Pid(r.Id);
            State.Progress[k] = new Prog
            {
                Id = k, Kind = r.Kind, Title = r.Title, Sub = r.Sub, Poster = r.Poster, Url = Account.IsXtream ? null : r.Url,
                Pos = pos, Dur = dur, Updated = Now, Done = pos > dur * 0.95 || dur - pos < 30_000,
            };
            Save();
        }

        /// Coche les catégories dont le nom évoque les enfants (modifiable ensuite dans les réglages).
        public void SuggestKids()
        {
            var good = new Regex("enfant|kid|jeunesse|junior|cartoon|dessin|gulli|boomerang|tiji|canal j|baby|b[eé]b[eé]|peppa|toon", RegexOptions.IgnoreCase);
            var bad = new Regex("adult|xxx|18\\+|\\+18|erot|porn", RegexOptions.IgnoreCase);
            State.KidsCats = Catalog.Cats.Where(c => good.IsMatch(c.Name) && !bad.IsMatch(c.Name)).Select(c => $"{c.Kind}|{c.Id}").ToHashSet();
            Save();
        }
    }
}
