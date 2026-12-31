package mixcarver;

import mixcarver.Model.*;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.regex.*;

/** Everything that talks to YouTube, through yt-dlp. Only audio streams are requested, so adverts never come into it. */
public final class YouTube {
    private YouTube() { }

    static final int MIX_LIMIT = 50, NAMES = 200, RETRIES = 5;
    private static final double ENDLESS = 20e6;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    /** Turns pasted text into a Source: a link is opened, anything else is searched for. Null if it can't be used. */
    static Source source(String text) { return source(text, false, List.of(Search.In.YOUTUBE)); }

    /** lists: words look for playlists instead of songs. in: the sites to look on. */
    static Source source(String text, boolean lists, List<Search.In> in) {
        String s = text.trim().replace("\"", "");
        if (s.isEmpty()) return null;
        if (s.matches("(?i)([a-z0-9-]+\\.)+[a-z]{2,}/\\S*")) s = "https://" + s; // a link without its beginning
        if (!s.matches("(?i)https?://.*")) {
            Search.Query q = new Search.Query(lists, in, s);
            Source r = new Source(q.url(), q.title());
            r.search = true;
            return r;
        }
        URI u;
        try { u = URI.create(s); } catch (IllegalArgumentException e) { return null; }
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) return null;
        if (!Site.of(s).youtube()) return new Source(Site.clean(s), "Loading…");
        String v = param(u, "v"), list = param(u, "list");
        if (v == null && host.equals("youtu.be") && u.getPath() != null && u.getPath().length() > 1) v = u.getPath().substring(1);
        if (v != null && !ID.matcher(v).matches()) v = null;
        if (list != null && !list.matches("[A-Za-z0-9_-]+")) list = null;
        if (list != null && list.startsWith("VL")) list = list.substring(2);
        if (v == null && list != null) { // the endless mix of one song carries its id
            Matcher m = Pattern.compile("RD(?:AMVM)?([A-Za-z0-9_-]{11})").matcher(list);
            if (m.matches()) v = m.group(1);
        }
        Source r;
        if (list != null) {
            // Endless mixes (RD...) only exist relative to a video.
            boolean mix = list.startsWith("RD") && v != null;
            r = new Source(mix ? watch(v) + "&list=" + list : "https://www.youtube.com/playlist?list=" + list, "Loading playlist…");
            r.playlist = true;
            r.list = list;
            r.wantedId = v;
        } else r = new Source(v != null ? watch(v) : s, "Loading…");
        return r;
    }

    static String watch(String id) { return "https://www.youtube.com/watch?v=" + id; }

    private static String param(URI u, String k) {
        if (u.getRawQuery() == null) return null;
        for (String p : u.getRawQuery().split("&")) if (p.startsWith(k + "=")) return p.substring(k.length() + 1);
        return null;
    }

    static List<String> base() throws IOException {
        return new ArrayList<>(List.of(Tools.need("yt-dlp").toString(), "--ignore-config", "--no-warnings", "--encoding", "utf-8",
                "--js-runtimes", "quickjs:" + Tools.need("qjs"), "--socket-timeout", "20"));
    }

    /** No list takes this long. Without a limit, a stuck helper program would show "Loading" for ever. */
    private static final int PATIENCE = Integer.getInteger("mixcarver.patience", 300);

    static Object json(List<String> args, BooleanSupplier cancel) throws IOException, InterruptedException { return parse(raw(args, cancel)); }

    private static Object parse(String s) throws IOException {
        try { return Json.parse(s); } catch (RuntimeException e) { throw new IOException("Couldn't understand the site's answer."); }
    }

    static String raw(List<String> args, BooleanSupplier cancel) throws IOException, InterruptedException {
        List<String> cmd = base();
        cmd.addAll(args);
        StringBuilder b = new StringBuilder();
        long end = System.nanoTime() + PATIENCE * 1_000_000_000L;
        try { Tools.run(cmd, l -> { if (l.startsWith("{")) { b.setLength(0); b.append(l); } }, () -> cancel.getAsBoolean() || System.nanoTime() > end); }
        catch (InterruptedException e) { if (System.nanoTime() > end && !cancel.getAsBoolean()) throw new IOException(Trouble.SLOW); throw e; }
        if (b.length() == 0) throw new IOException("The site returned nothing for that link.");
        return b.toString();
    }

    // ------------------------------------------------------------------ keeping what was read

    private static final long FRESH = 4 * 3600_000L; // download links stop working after about six hours
    private static Path answers;

    private static synchronized Path answers() throws IOException {
        if (answers == null || !Files.isDirectory(answers)) { answers = Files.createTempDirectory("mixcarver-read-"); answers.toFile().deleteOnExit(); }
        return answers;
    }

    private static void keep(Item it, String json) {
        if (it.page != null) return;
        try {
            Path p = answers().resolve(it.id + "-" + System.identityHashCode(it) + ".json");
            p.toFile().deleteOnExit();
            Tools.write(p, json);
            it.answered = System.currentTimeMillis();
            it.answer = p;
        } catch (IOException ignored) { /* then the download asks again */ }
    }

    /** What was read about a song, while its links still work, or null. */
    static Path known(Item it) { Path p = it.answer; return p != null && System.currentTimeMillis() - it.answered < FRESH && Files.exists(p) ? p : null; }

    static void forget(Item it) {
        Path p = it.answer;
        it.answer = null;
        if (p != null) try { Files.deleteIfExists(p); } catch (IOException ignored) { }
    }

    /** Reads several songs in one run, and calls each when it is done. Songs that can't be read are left out. */
    static void readAll(List<Item> all, Consumer<Item> each, BooleanSupplier cancel) throws IOException, InterruptedException {
        List<String> cmd = base();
        cmd.addAll(List.of("-j", "--no-playlist", "--ignore-errors", "--ignore-no-formats-error", "--"));
        all.forEach(i -> cmd.add(watch(i.id)));
        ExecutorService reader = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "read-answers"); t.setDaemon(true); return t; });
        java.util.concurrent.atomic.AtomicLong heard = new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        BooleanSupplier stop = () -> cancel.getAsBoolean() || System.nanoTime() - heard.get() > Math.min(PATIENCE, 120) * 1_000_000_000L; // per song
        try {
            Tools.run(cmd, l -> { heard.set(System.nanoTime()); if (l.startsWith("{")) reader.submit(() -> {
                Object o = parse(l);
                String id = Json.str(o, "id");
                for (Item it : all) if (it.id.equals(id)) synchronized (it) {
                    if (!it.detailed) { details(it, o); keep(it, l); }
                    each.accept(it);
                }
                return null;
            }); }, stop);
        } catch (InterruptedException e) {
            if (cancel.getAsBoolean()) throw e;
            throw new IOException(Trouble.SLOW);
        } finally {
            reader.shutdown();
            while (!cancel.getAsBoolean() && !reader.awaitTermination(200, TimeUnit.MILLISECONDS)) { }
        }
    }

    /** Lists what is behind a link. Fast: details of each video are only fetched when needed. */
    static void load(Source s) throws IOException, InterruptedException {
        if (s.search) { Search.run(s); return; }
        if (!s.site().youtube()) { other(s); return; }
        if (s.list == null && s.playlist) s.list = param(URI.create(s.url), "list"); // one from the recent links
        s.playlist = s.list != null;
        s.note = null;
        Trouble t = Trouble.personal(s.list);
        if (t == null) try {
            fetch(s, s.url);
            boolean personal = s.list != null && s.list.startsWith("RDTMAK") && s.items.size() == 1; // such as My Supermix
            if (s.list == null || !s.single && !personal) return;
            t = Trouble.of(s.list, "does not exist"); // yt-dlp gives just the song if it can't use the list
        } catch (Trouble e) { t = e; } catch (IOException e) { t = Trouble.of(s.list, e.getMessage()); }
        if (s.list == null || s.wantedId == null) throw t;
        // The list is out of reach, but the song that was picked from it usually isn't.
        if (s.items == null) try { fetch(s, watch(s.wantedId)); } catch (IOException e) { throw e instanceof Trouble x ? x : Trouble.of(null, e.getMessage()); }
        s.playlist = false;
        s.title = s.items.get(0).rawTitle;
        s.note = t;
    }

    /** Any site but YouTube. */
    private static void other(Source s) throws IOException, InterruptedException {
        Site site = s.site();
        if (site.kind() == Site.Kind.LOCKED) throw Trouble.locked(site);
        try { fetch(s, s.url); } catch (Trouble e) { throw e; } catch (IOException e) { throw Trouble.of(site, null, e.getMessage()); }
        Item one = s.items.get(0);
        if (s.items.size() == 1 && one.locked) { // ask again for the reason: copy protection, or only refused for now
            s.items = null;
            try { json(List.of("-J", "--no-playlist", "--", one.link()), () -> false); } catch (IOException e) { throw Trouble.of(site, null, e.getMessage()); }
            throw Trouble.lockedSong(site);
        }
    }

    /** Lists from other sites often come without names. This fills them in, one song after another, and calls each when it changed. */
    static void names(Source s, Consumer<Item> each, BooleanSupplier cancel) throws InterruptedException {
        List<Item> all = s.items;
        if (all == null || s.site().youtube() || all.stream().allMatch(i -> i.detailed)) return;
        List<String> cmd;
        try { cmd = base(); } catch (IOException e) { return; }
        cmd.addAll(polite());
        cmd.addAll(List.of("-j", "--ignore-errors", "--ignore-no-formats-error", "-I", "1:" + NAMES, "--", s.url));
        try {
            Tools.run(cmd, l -> {
                if (!l.startsWith("{")) return;
                try {
                    Object o = Json.parse(l);
                    String id = Json.str(o, "id");
                    for (Item it : all) if (it.id.equals(id)) synchronized (it) { if (!it.detailed) { details(it, o); each.accept(it); } }
                } catch (RuntimeException | InterruptedException | Trouble ignored) { /* read again when it is needed */ }
            }, cancel);
        } catch (IOException ignored) { /* some songs in the list can't be read; they say so when chosen */ }
    }

    private static List<String> polite() { return List.of("--sleep-requests", "0.5"); }

    /** What yt-dlp needs to be asked for one song. */
    private static List<String> about(Item it) { return it.page == null ? List.of() : polite(); }

    private static void fetch(Source s, String url) throws IOException, InterruptedException {
        List<String> args = new ArrayList<>(List.of("-J", "--flat-playlist", "--ignore-no-formats-error"));
        if (url.contains("&list=RD")) args.addAll(List.of("-I", "1:" + MIX_LIMIT));
        args.addAll(List.of("--", url));
        Object o = json(args, () -> false);
        List<Item> items = new ArrayList<>();
        s.single = list(o, "entries") == null;
        boolean yt = s.site().youtube();
        if (list(o, "entries") != null) {
            int[] lists = {0};
            collect(o, items, yt, lists);
            if (items.isEmpty() && lists[0] > 0) throw Trouble.artistPage(s.site());
            if (!s.search) {
                s.playlist = true;
                String t = nz(Json.str(o, "title"), "Playlist");
                s.album = nz(Json.str(o, "id"), "").startsWith("OLAK5uy_") || t.startsWith("Album - ");
                s.title = t.replaceFirst("^Album - ", "");
                if (!yt) {
                    String x = nz(Json.str(o, "extractor"), "");
                    s.album = x.equals("Bandcamp:album") || x.equals("archive.org") || Json.str(o, "album_type") != null;
                    if (s.title.equals("Playlist") || s.title.isBlank()) s.title = nz(Site.slug(url), "Playlist");
                    if (items.size() == 1) { s.playlist = false; s.title = items.get(0).rawTitle; }
                }
            }
        } else {
            if (!yt && !s.site().tested() && radio(o)) throw Trouble.live(s.site());
            Item it = item(o, yt);
            if (!yt) { it.page = nz(Json.str(o, "webpage_url"), url); s.playlist = false; }
            details(it, o);
            items.add(it);
            s.title = it.rawTitle;
        }
        if (items.isEmpty()) throw Trouble.of(s.site(), s.list, s.search ? "No results" : "There are no songs behind that link.");
        boolean single = s.wantedId != null && items.stream().anyMatch(i -> i.id.equals(s.wantedId));
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            it.index = i + 1;
            it.checked = s.search || it.locked || it.preview ? false : !single || it.id.equals(s.wantedId);
        }
        s.items = items;
    }

    static void collect(Object o, List<Item> out, boolean yt, int[] lists) {
        for (Object e : list(o, "entries")) {
            if (e == null) continue;
            if (list(e, "entries") != null) { collect(e, out, yt, lists); continue; } // channel pages nest their tabs
            String id = Json.str(e, "id"), title = Json.str(e, "title");
            if (!yt) {
                String u = nz(Json.str(e, "webpage_url"), Json.str(e, "url"));
                if (u == null) continue;
                if (title == null && u.matches("https?://[^?]+/(album|sets|playlists)/[^/]+/?.*")) { lists[0]++; continue; }
                Item it = item(e, false);
                it.page = "archive.org".equals(Json.str(e, "extractor")) ? "https://archive.org/details/" + it.id.replace(" ", "%20").replace("#", "%23").replace("?", "%3F") : u;
                if (title == null) it.title = it.rawTitle = nz(Site.slug(u), "Song " + (out.size() + 1));
                out.add(it);
                continue;
            }
            if (id == null || !ID.matcher(id).matches()) continue;
            // Private and removed videos are listed without a title.
            if (title == null || "[Private video]".equals(title) || "[Deleted video]".equals(title)) continue;
            out.add(item(e, true));
        }
    }

    private static Item item(Object o, boolean yt) {
        Item it = new Item();
        it.id = nz(Json.str(o, "id"), yt ? null : nz(Json.str(o, "url"), "song"));
        it.rawTitle = nz(Json.str(o, "title"), it.id);
        it.channel = who(o, "");
        it.duration = num(o, "duration");
        guessNames(it);
        return it;
    }

    /** Who put it up. The Internet Archive gives an e-mail address, which has no place in a music file. */
    static String who(Object o, String old) {
        String w = nz(Json.str(o, "channel"), nz(Json.str(o, "uploader"), old));
        List<Object> by = list(o, "creators");
        if (w.contains("@") && w.matches("\\S+@\\S+")) w = by == null || by.isEmpty() ? "" : String.valueOf(by.get(0));
        return w.replaceFirst(" - Topic$", "");
    }

    static void guessNames(Item it) {
        String t = Timestamps.tidyTitle(it.rawTitle);
        String[] at = Timestamps.splitArtist(t);
        it.artist = at == null ? it.channel : at[0];
        it.title = at == null ? t : at[1];
    }

    /** Loads tags and timestamps for one video, once. */
    static void ensureDetails(Item it, BooleanSupplier cancel) throws IOException, InterruptedException {
        if (it.detailed) return;
        synchronized (it) {
            if (it.detailed) return;
            List<String> args = new ArrayList<>(about(it));
            args.addAll(List.of("-J", "--no-playlist", "--ignore-no-formats-error", "--", it.link()));
            String said = raw(args, cancel);
            Object o = parse(said);
            if (it.page != null && list(o, "entries") != null) { // a page around one song
                if (list(o, "entries").isEmpty()) throw Trouble.of(it.site(), null, "There are no songs");
                o = list(o, "entries").get(0);
            }
            details(it, o);
            keep(it, said);
        }
    }

    private static void details(Item it, Object o) throws InterruptedException, Trouble {
        Site site = it.site();
        String state = nz(Json.str(o, "live_status"), "");
        if (state.equals("is_live") || o instanceof Map<?, ?> live && Boolean.TRUE.equals(live.get("is_live"))) throw Trouble.live(site);
        if (state.equals("is_upcoming")) throw Trouble.upcoming(site);
        it.rawTitle = nz(Json.str(o, "title"), it.rawTitle);
        it.channel = who(o, it.channel);
        if (it.page != null) otherSite(it, o);
        if (num(o, "duration") > 0) it.duration = num(o, "duration");
        if (!it.edited) {
            guessNames(it);
            String track = Json.str(o, "track"), artist = null;
            List<Object> artists = list(o, "artists");
            if (artists != null && !artists.isEmpty()) artist = String.join(", ", artists.stream().map(String::valueOf).collect(java.util.stream.Collectors.toList()));
            if (artist == null) artist = Json.str(o, "artist");
            if (site.name().equals("Mixcloud")) artist = null; // it lists everyone who is played in the mix
            if (artist == null && list(o, "creators") != null && !list(o, "creators").isEmpty()) artist = String.valueOf(list(o, "creators").get(0));
            if (artist == null && it.page != null && track != null && Timestamps.splitArtist(Timestamps.tidyTitle(track)) == null && !it.channel.isBlank()) artist = it.channel;
            if (track != null && artist != null) { it.title = track; it.artist = artist; }
            it.album = nz(Json.str(o, "album"), "");
            it.year = nz(Json.str(o, "release_year"), "");
            String up = nz(Json.str(o, "upload_date"), "");
            if (it.year.isEmpty() && up.length() >= 4) it.year = up.substring(0, 4);
        }

        String who = it.channel;
        List<Mark> chapters = new ArrayList<>();
        List<Object> ch = list(o, "chapters");
        if (ch != null) for (Object c : ch) chapters.add(Timestamps.mark(num(c, "start_time"), nz(Json.str(c, "title"), ""), who, chapters.size() + 1));
        List<Mark> desc = Timestamps.parse(Json.str(o, "description"), it.duration, who);
        it.lists.clear();
        if (chapters.size() >= 2) it.lists.put("Chapters", chapters);
        if (desc.size() >= 2) it.lists.put("Description", desc);
        it.use = desc.size() > chapters.size() ? "Description" : chapters.size() >= 2 ? "Chapters" : null;

        Tracklist.read(it, Json.str(o, "description"));

        if (it.use == null && it.duration >= Model.LONG && it.page == null) {
            // Fans often post the tracklist as a comment.
            try { searchComments(it); } catch (IOException ignored) { /* comments are a bonus */ }
        }
        it.detailed = true;
    }

    /** Radio streams look like an ordinary sound file, but never end. */
    private static boolean radio(Object o) throws InterruptedException {
        String u = Json.str(o, "url");
        if (u == null || num(o, "duration") > 0 || num(o, "filesize") > 0 || !nz(Json.str(o, "protocol"), "").startsWith("http")) return false;
        try {
            java.net.HttpURLConnection c = Net.open(u, 15);
            try {
                int code = c.getResponseCode();
                return c.getHeaderFields().keySet().stream().anyMatch(k -> k != null && k.toLowerCase(Locale.ROOT).startsWith("icy-"))
                        || code == 200 && c.getHeaderField("Content-Length") == null && String.valueOf(c.getContentType()).startsWith("audio/");
            } finally { c.disconnect(); }
        } catch (IOException | IllegalArgumentException e) { return false; }
    }

    /** Pictures, and whether the whole song can be had. */
    private static void otherSite(Item it, Object o) {
        String big = Json.str(o, "thumbnail"), small = null;
        double best = 1e9;
        List<Object> pics = list(o, "thumbnails");
        if (pics != null) for (Object p : pics) {
            double w = num(p, "width") > 0 ? num(p, "width") : num(p, "preference");
            if (w >= 100 && w < best && Json.str(p, "url") != null) { best = w; small = Json.str(p, "url"); }
        }
        if ("archive.org".equals(Json.str(o, "extractor"))) small = big = "https://archive.org/services/img/" + it.page.replaceFirst("^https?://[^/]*archive\\.org/[a-z]+/", "").replaceFirst("[/?].*$", "");
        else it.page = nz(Json.str(o, "webpage_url"), it.page); // some lists give an internal address
        it.artUrl = big != null ? big : small;
        it.thumbUrl = small != null ? small : big;
        it.thumbAsked = it.artAsked = false;
        List<Object> f = list(o, "formats");
        boolean direct = Json.str(o, "url") != null;
        it.locked = !direct && (f == null || f.isEmpty());
        it.preview = f != null && !f.isEmpty() && f.stream().allMatch(x -> nz(Json.str(x, "format_id"), "").contains("preview"));
        if (it.locked || it.preview) it.checked = false;
    }

    private static void searchComments(Item it) throws IOException, InterruptedException {
        Object o = json(List.of("-J", "--no-playlist", "--ignore-no-formats-error", "--write-comments",
                "--extractor-args", "youtube:max_comments=60,60,0,0;comment_sort=top", "--", watch(it.id)), () -> false);
        List<Object> cs = list(o, "comments");
        if (cs == null) return;
        List<Mark> best = List.of();
        for (Object c : cs) {
            List<Mark> m = Timestamps.parse(Json.str(c, "text"), it.duration, it.channel);
            if (m.size() >= 3 && m.size() > best.size()) best = m;
        }
        if (!best.isEmpty()) { it.lists.put("Comment", best); it.use = "Comment"; }
    }

    /** Downloads the best audio stream into dir and returns the file. */
    static Path download(Item it, Path dir, boolean m4a, BiConsumer<String, Double> status, BooleanSupplier stop) throws IOException, InterruptedException {
        Site site = it.site();
        if (it.preview && !it.previewOk) throw Trouble.preview(site);
        List<String> cmd = base();
        cmd.addAll(about(it));
        if (it.page != null) cmd.addAll(List.of("--ffmpeg-location", Tools.need("ffmpeg").toString(), "--match-filters", "!is_live"));
        String any = it.page == null ? "best" : "best[height<=720]/best"; // no need for a huge picture that is thrown away
        boolean[] endless = {false};
        BooleanSupplier cancel = () -> endless[0] || stop.getAsBoolean();
        cmd.addAll(List.of("-f", (m4a ? "bestaudio[acodec^=mp4a]/bestaudio/" : "bestaudio/") + any, "--no-playlist", "--no-mtime",
                "--fixup", "never", "-N", "4", "--retries", "5", "--newline", "--progress",
                "--progress-template", "download:P %(progress.downloaded_bytes)s %(progress.total_bytes)s %(progress.total_bytes_estimate)s %(progress.speed)s",
                "-P", dir.toString(), "-o", "audio.%(ext)s"));
        status.accept("Starting the download…", -1.0);
        Consumer<String> onLine = l -> {
            if (!l.startsWith("P ")) return;
            String[] p = l.split(" ");
            if (p.length < 5) return;
            double got = d(p[1]), total = d(p[2]) > 0 ? d(p[2]) : d(p[3]), speed = d(p[4]);
            if (it.page != null && it.duration == 0 && total <= 0 && got > ENDLESS) endless[0] = true; // no length and no size: a radio stream
            status.accept(String.format("%.1f%s MB%s", got / 1e6, total > 0 ? String.format(" / %.1f", total / 1e6) : "",
                    speed > 0 ? String.format(" · %.1f MB/s", speed / 1e6) : ""), total > 0 ? Math.min(1, got / total) : -1);
        };
        // YouTube sometimes refuses a perfectly good link; asking again gets a fresh one.
        for (int attempt = 1; ; attempt++) {
            Path known = known(it);
            List<String> run = new ArrayList<>(cmd);
            run.addAll(known != null ? List.of("--load-info-json", known.toString()) : List.of("--", it.link()));
            try { Tools.run(run, onLine, cancel); forget(it); break; }
            catch (InterruptedException e) { if (endless[0]) throw Trouble.live(site); throw e; }
            catch (IOException e) {
                if (known != null) { forget(it); attempt--; continue; } // what was read earlier no longer works, so ask again
                if (attempt == RETRIES || e.getMessage() == null || !e.getMessage().contains("403")) throw e;
                status.accept(site.name() + " refused the link, trying again (" + attempt + ")…", -1.0);
                for (int i = 0; i < 10 * attempt; i++) { if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled"); Thread.sleep(200); }
            }
        }
        try (var st = Files.list(dir)) {
            return st.filter(p -> p.getFileName().toString().startsWith("audio.") && !p.toString().endsWith(".part"))
                    .findFirst().orElseThrow(() -> new IOException("yt-dlp finished but left no audio file."));
        }
    }

    /** Loads the large picture, without YouTube's black bars, once. */
    static byte[] art(Item it) throws InterruptedException {
        synchronized (it.cover) {
            if (it.art == null) { byte[] raw = it.page == null ? thumbnail(it.id) : picture(it.artUrl); it.art = raw == null ? null : Exporter.jpeg(raw, false, true); }
            return it.art;
        }
    }

    /** A small picture for the lists, or null. */
    static byte[] small(Item it) throws InterruptedException { return it.page == null ? picture(it.id, "mqdefault") : picture(it.thumbUrl); }

    /** The largest JPEG thumbnail, or null. */
    static byte[] thumbnail(String id) throws InterruptedException {
        for (String n : List.of("maxresdefault", "sddefault", "hqdefault")) { byte[] b = picture(id, n); if (b != null) return b; }
        return null;
    }

    private static byte[] picture(String id, String n) throws InterruptedException { return picture("https://i.ytimg.com/vi/" + id + "/" + n + ".jpg"); }

    private static byte[] picture(String url) throws InterruptedException {
        if (url == null || !url.startsWith("http")) return null;
        try { return Net.get(url, 20); } catch (IOException | IllegalArgumentException e) { return null; }
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o, String k) {
        return o instanceof Map<?, ?> m && m.get(k) instanceof List<?> l ? (List<Object>) l : null;
    }
    static double num(Object o, String k) { return o instanceof Map<?, ?> m && m.get(k) instanceof Double d ? d : 0; }
    private static double d(String s) { try { return Double.parseDouble(s); } catch (NumberFormatException e) { return -1; } }
    static String nz(String s, String d) { return s == null || s.isBlank() ? d : s; }
}
