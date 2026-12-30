package mixcarver;

import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * Finds an artist photo or release cover for a track through Deezer's public API (no key needed).
 * Strategy: search "artist + title" so the matching track pins the correct artist (handles
 * duplicate names); fall back to an artist-name search; then to each collaborator.
 * Images are cached on disk as 600x600 JPEGs.
 */
public final class Deezer {
    private static final Path CACHE = Tools.HOME.resolve("pictures");
    private static final Map<String, Optional<byte[]>> MEMO = new ConcurrentHashMap<>();
    private static final Semaphore LIMIT = new Semaphore(3); // stay well under Deezer's rate limit
    private static final Pattern SPLIT = Pattern.compile("(?i)\\s+(?:feat\\.?|ft\\.?|featuring|vs\\.?|versus|x|&|and|with|meets|pres\\.?|presents)\\s+|\\s*[,/+]\\s*");
    private static final Pattern NO_PIC = Pattern.compile("/images/artist//");

    /**
     * Cover image for the track, or null if nothing trustworthy was found.
     * preferCover = use the release sleeve first (most accurate); otherwise the artist photo first.
     * Either way, the other is used as a fallback.
     */
    static byte[] find(String artist, String title, boolean preferCover) {
        if (artist == null || artist.isBlank()) return null;
        String key = (preferCover ? "c|" : "a|") + norm(artist) + "|" + norm(cleanTitle(title));
        Optional<byte[]> hit = MEMO.get(key);
        if (hit != null) return hit.orElse(null);
        byte[] img = null;
        try {
            LIMIT.acquire();
            try { img = lookup(artist, title, preferCover); } finally { LIMIT.release(); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) { }
        MEMO.put(key, Optional.ofNullable(img));
        return img;
    }

    static void forget(String artist, String title) {
        String k = norm(artist) + "|" + norm(cleanTitle(title));
        MEMO.remove("a|" + k); MEMO.remove("c|" + k);
    }

    private static byte[] lookup(String artist, String title, boolean preferCover) throws Exception {
        List<String> names = new ArrayList<>();
        names.add(artist.trim());
        for (String p : SPLIT.split(artist)) if (!p.isBlank() && !names.contains(p.trim())) names.add(p.trim());
        List<String> wanted = new ArrayList<>();
        for (String n : names) if (!norm(n).isEmpty()) wanted.add(norm(n));

        // 1) Track search: the matching track pins the right artist even when names are shared,
        //    and gives us the release cover too.
        List<String> artistPics = new ArrayList<>(), covers = new ArrayList<>();
        String t = cleanTitle(title);
        List<String> trackQueries = names.size() > 1 ? List.of(names.get(0), names.get(1)) : List.of(names.get(0));
        for (String qa : t.isBlank() ? List.<String>of() : trackQueries) {
            Object res = Json.parse(get("https://api.deezer.com/search/track?limit=15&q=" + enc(qa + " " + t)));
            for (Object o : list(res)) {
                Map<String, Object> a = Json.obj(o, "artist");
                if (!titleMatches(t, Json.str(o, "title")) || !artistMatches(wanted, Json.str(a, "name"))) continue;
                String pic = Json.str(a, "picture_xl"), cover = Json.str(Json.obj(o, "album"), "cover_xl");
                if (usable(pic) && !artistPics.contains(pic)) artistPics.add(pic);
                if (usable(cover) && !covers.contains(cover)) covers.add(cover);
            }
            if (!artistPics.isEmpty() || !covers.isEmpty()) break;
        }
        for (String url : preferCover ? concat(covers, artistPics) : concat(artistPics, covers)) {
            byte[] img = image(url);
            if (img != null) return img;
        }
        // 2) Artist search for the full credit, then each collaborator (main artist first).
        for (String n : names) {
            Object res = Json.parse(get("https://api.deezer.com/search/artist?limit=10&q=" + enc(n)));
            List<Map<String, Object>> exact = new ArrayList<>();
            for (Object o : list(res)) {
                if (!(o instanceof Map<?, ?>)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> a = (Map<String, Object>) o;
                if (norm(Json.str(a, "name")).equals(norm(n)) && usable(Json.str(a, "picture_xl"))) exact.add(a);
            }
            exact.sort(Comparator.comparingDouble((Map<String, Object> a) -> a.get("nb_fan") instanceof Double d ? d : 0).reversed());
            for (Map<String, Object> a : exact) {
                byte[] img = image(Json.str(a, "picture_xl"));
                if (img != null) return img;
            }
        }
        return null;
    }

    private static List<String> concat(List<String> a, List<String> b) { List<String> r = new ArrayList<>(a); r.addAll(b); return r; }

    /** Exact match, or a close variant such as "Bad Company UK" for "Bad Company" (only used alongside a title match). */
    private static boolean artistMatches(List<String> wanted, String got) {
        String g = norm(got);
        if (g.isEmpty()) return false;
        for (String w : wanted) {
            if (g.equals(w)) return true;
            if (w.length() >= 4 && g.length() >= 4 && (g.startsWith(w) || w.startsWith(g))) return true;
        }
        return false;
    }

    private static boolean usable(String pic) { return pic != null && pic.startsWith("http") && !NO_PIC.matcher(pic).find(); }

    private static boolean titleMatches(String wanted, String got) {
        String a = norm(wanted), b = norm(cleanTitle(got));
        return !a.isEmpty() && !b.isEmpty() && (a.equals(b) || a.startsWith(b) || b.startsWith(a));
    }

    /** Downloads (or reads from cache) and normalises to a 600x600 JPEG; null for Deezer's grey "no photo" placeholder. */
    private static byte[] image(String url) {
        try {
            String id = Integer.toHexString(url.hashCode()) + "-" + url.length();
            Path f = CACHE.resolve(id + ".jpg"), none = CACHE.resolve(id + ".none");
            if (Files.exists(none)) return null;
            if (Files.isRegularFile(f) && Files.size(f) > 0) return Files.readAllBytes(f);
            byte[] r = Net.get(url, 30);
            Files.createDirectories(CACHE);
            android.graphics.Bitmap src = Pics.read(r);
            if (src == null || isPlaceholder(src)) { Files.write(none, new byte[0]); return null; }
            byte[] jpg = toJpeg(r, 600);
            if (jpg == null) return null;
            Files.write(f, jpg);
            return jpg;
        } catch (Exception e) { return null; }
    }

    /** Deezer's default artist image is a pale grey silhouette: no colour and nothing dark. */
    static boolean isPlaceholder(android.graphics.Bitmap img) {
        int n = 24;
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                int p = img.getPixel(x * (img.getWidth() - 1) / (n - 1), y * (img.getHeight() - 1) / (n - 1));
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
                if (mx - mn > 20 || mx < 150) return false;
            }
        return true;
    }

    /** Any image file → square JPEG of the given size (centre-cropped). */
    static byte[] toJpeg(byte[] data, int size) {
        android.graphics.Bitmap b = Pics.read(data);
        if (b == null) return null;
        int side = Math.min(b.getWidth(), b.getHeight());
        try { return Pics.jpeg(b, (b.getWidth() - side) / 2, (b.getHeight() - side) / 2, side, side, size, 88); } finally { b.recycle(); }
    }

    static String cleanTitle(String t) {
        if (t == null) return "";
        return t.replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ")
                .replaceAll("(?i)\\s+-\\s+.*$", " ")        // "Title - X remix" / "- Original mix"
                .replaceAll("\\s+", " ").trim();
    }

    static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
        if (n.startsWith("the ")) n = n.substring(4);
        return n.replace("&", "and").replaceAll("[^a-z0-9]", "");
    }

    private static List<Object> list(Object res) {
        if (res instanceof Map<?, ?> m && m.get("data") instanceof List<?> l) {
            @SuppressWarnings("unchecked") List<Object> r = (List<Object>) l;
            return r;
        }
        return List.of();
    }

    private static String get(String url) throws IOException {
        return new String(Net.get(url, 20), StandardCharsets.UTF_8);
    }

    private static String enc(String s) { return android.net.Uri.encode(s); }
}
