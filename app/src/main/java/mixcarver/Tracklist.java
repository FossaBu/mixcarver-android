package mixcarver;

import mixcarver.Model.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** What is played in a mix, according to its page: Mixcloud's own list, or one without times in a description. */
final class Tracklist {
    private Tracklist() { }

    /** The name of Mixcloud's times under "using". They are often a few seconds off, so they are only offered, and nothing is cut until the user says so. */
    static final String MIXCLOUD = "Mixcloud";
    private static final int MANY = 500, LONGEST = 160;

    /** Adds what can be found out about a mix that has just been read. */
    static void read(Item it, String description) throws InterruptedException {
        it.tracklist = new ArrayList<>();
        if (it.duration < Model.LONG) return;
        if (it.page != null && it.site().name().equals("Mixcloud")) try { mixcloud(it, ask(it.page)); } catch (IOException | RuntimeException ignored) { /* a bonus: the mix itself can be used without it */ }
        if (it.tracklist.isEmpty() && it.lists.isEmpty()) it.tracklist = untimed(description);
    }

    // ------------------------------------------------------------------ Mixcloud

    /** The parts of a mix as the uploader named them, or as Mixcloud recognised them. */
    private static List<Object> ask(String page) throws IOException, InterruptedException {
        String[] p = URI.create(page).getPath().split("/");
        if (p.length < 3) return null;
        String q = "{ cloudcastLookup(lookup: {username: " + Json.write(p[1]) + ", slug: " + Json.write(p[2]) + "}) { sections { ... on TrackSection { artistName songName startSeconds } ... on ChapterSection { chapter startSeconds } } } }";
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", q);
        Object o = Json.parse(post("https://app.mixcloud.com/graphql", Json.write(m)));
        return YouTube.list(Json.obj(Json.obj(o, "data"), "cloudcastLookup"), "sections");
    }

    static void mixcloud(Item it, List<Object> parts) {
        if (parts == null) return;
        List<Mark> marks = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean all = true, known = false;
        for (Object o : parts) {
            if (!(o instanceof Map<?, ?> m) || names.size() >= MANY) continue;
            String artist = tidy(Json.str(o, "artistName")), song = tidy(Json.str(o, "songName"));
            if (song.isEmpty()) song = tidy(Json.str(o, "chapter"));
            boolean none = song.isEmpty() || song.equals("UNKNOWN");
            known |= !none;
            Mark k = new Mark(0, none || artist.isEmpty() ? it.channel : artist, none ? "Unknown" : song);
            names.add(none ? "Unknown" : artist.isEmpty() ? song : artist + " - " + song);
            if (!(m.get("startSeconds") instanceof Number s)) { all = false; continue; }
            k.start = s.doubleValue();
            if (k.start < 0 || it.duration > 0 && k.start >= it.duration - 1 || !marks.isEmpty() && k.start < marks.get(marks.size() - 1).start + 1) { all = false; continue; }
            marks.add(k);
        }
        if (!known) return; // a list of nothing but "Unknown" is no help
        if (marks.size() >= 2) { it.lists.put(MIXCLOUD, marks); if (it.use == null) it.use = MIXCLOUD; }
        if (names.size() >= 2 && (!all || marks.size() < 2)) it.tracklist = names;
    }

    private static String tidy(String s) { return s == null ? "" : cut(s.replaceAll("[\\p{Cntrl}\\s]+", " ").trim()); }
    private static String cut(String s) { return s.length() > LONGEST ? s.substring(0, LONGEST).trim() : s; }

    // ------------------------------------------------------------------ descriptions

    private static final Pattern HEAD = Pattern.compile("^\\W*(?:full\\s+)?(?:track\\s*-?\\s*list(?:ing)?|set\\s*-?\\s*list|track\\s*id'?s|tracks(?:\\s+played)?)\\b.{0,40}$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern NUMBER = Pattern.compile("^\\W{0,3}(\\d{1,3})\\s*[.):\\]\\-–—|]?\\s+\\S.*");
    private static final Pattern NOT = Pattern.compile("https?:|www\\.|\\w@\\w|\\.(?:com|net|org|co|fm|tv|ly)\\b", Pattern.CASE_INSENSITIVE);

    /** The songs listed in a text that has no times, or an empty list. Only lines that belong together count, and they have to look like songs: numbered, "Artist - Title", or under a heading. */
    static List<String> untimed(String text) {
        List<String> best = new ArrayList<>();
        if (text == null) return best;
        List<String> run = new ArrayList<>();
        boolean head = false;
        int blank = 0, number = 0;
        for (String line : (text + "\n\n\n").split("\\R", -1)) {
            String s = line.trim();
            if (s.isEmpty()) {
                blank++;
                if (blank > 1 || head && !run.isEmpty()) { best = longer(best, run, head); if (!run.isEmpty()) head = false; run = new ArrayList<>(); number = 0; }
                continue;
            }
            blank = 0;
            if (s.length() < 60 && HEAD.matcher(s).matches() && Timestamps.splitArtist(s) == null) { best = longer(best, run, head); run = new ArrayList<>(); number = 0; head = true; continue; }
            Matcher m = NUMBER.matcher(s);
            int n = m.matches() ? Integer.parseInt(m.group(1)) : 0;
            boolean next = n > 0 && (n == number + 1 || run.isEmpty() && n <= 1);
            String name = Timestamps.clean(s);
            boolean song = s.length() <= LONGEST && !name.isEmpty() && !NOT.matcher(s).find() && (next || head || Timestamps.splitArtist(name) != null);
            if (!song) { best = longer(best, run, head); run = new ArrayList<>(); number = 0; head = false; continue; }
            if (next) number = n;
            if (run.size() < MANY) run.add(name);
        }
        return best;
    }

    private static List<String> longer(List<String> best, List<String> run, boolean head) { return run.size() >= (head ? 3 : 5) && run.size() > best.size() ? run : best; }

    // ------------------------------------------------------------------ naming cuts

    /** Finds the names that are in use, for cuts made earlier. */
    static void match(List<Cutter.Row> rows, List<String> names) {
        int from = 0;
        for (Cutter.Row r : rows) for (int i = from; i < names.size(); i++) if (same(r, names.get(i))) { r.listed = i; from = i + 1; break; }
    }
    private static boolean same(Cutter.Row r, String name) { return name.equalsIgnoreCase(r.title) || name.equalsIgnoreCase(r.artist + " - " + r.title); }

    /** Gives a new cut the song that comes after the one before it, unless that is already further on. False if there is none left for it. */
    static boolean next(List<Cutter.Row> rows, Cutter.Row n, List<String> names, String by) {
        int before = -1;
        for (Cutter.Row r : rows) if (r != n && r.start < n.start) before = Math.max(before, r.listed);
        int i = before + 1;
        if (i >= names.size() || rows.stream().anyMatch(r -> r.listed == i)) return false;
        name(n, i, names, by);
        return true;
    }

    /** Names a cut after a song on the list. If another cut had it, that one goes without, unless its name was changed by hand. */
    static void give(List<Cutter.Row> rows, Cutter.Row r, int i, List<String> names, String by) {
        for (Cutter.Row x : rows) if (x != r && x.listed == i) {
            x.listed = -1;
            if (same(x, names.get(i))) { x.artist = by; x.title = "Track"; }
        }
        name(r, i, names, by);
    }

    private static void name(Cutter.Row r, int i, List<String> names, String by) {
        String[] at = Timestamps.splitArtist(names.get(i));
        r.listed = i; r.artist = at == null ? by : at[0]; r.title = at == null ? names.get(i) : at[1];
    }

    /** A few words that say what is known about the songs in it, or "" if that is nothing. */
    static String tag(Item it) {
        if (!it.tracklist.isEmpty() && it.marks().size() < 2) return "Tracklist: " + it.tracklist.size() + " songs";
        return it.marks().size() >= 2 ? "Track times: " + it.marks().size() : "";
    }

    /** The list as text, for showing and copying: with times if there are any. */
    static String text(Item it) {
        StringBuilder b = new StringBuilder();
        List<Mark> timed = it.marks().size() >= 2 ? it.marks() : null;
        if (timed == null) for (int i = 0; i < it.tracklist.size(); i++) b.append(i + 1).append(". ").append(it.tracklist.get(i)).append('\n');
        else {
            Set<String> shown = new HashSet<>(List.of("Unknown"));
            for (Mark m : timed) { shown.add(m.display()); shown.add(m.title); b.append(Timestamps.show(m.start)).append(' ').append(m.title.equals("Unknown") ? m.title : m.display()).append('\n'); }
            StringBuilder rest = new StringBuilder();
            for (String s : it.tracklist) if (!shown.contains(s)) rest.append(s).append('\n');
            if (rest.length() > 0) b.append("\nWithout a time:\n").append(rest);
        }
        return b.toString().trim();
    }

    private static String post(String url, String json) throws IOException, InterruptedException {
        HttpURLConnection c = Net.open(url, 10);
        try {
            c.setRequestMethod("POST"); c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            if (c.getResponseCode() != 200) throw new IOException("Mixcloud answered " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) { return new String(Net.all(in), StandardCharsets.UTF_8); }
        } finally { c.disconnect(); }
    }
}
