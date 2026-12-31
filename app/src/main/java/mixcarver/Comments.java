package mixcarver;

import mixcarver.Model.*;

import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

/**
 * What people wrote about a moment in a song, on SoundCloud and YouTube. It can help to find where something starts,
 * but it is mostly chat, so it never becomes a cut. Who wrote it isn't kept.
 */
final class Comments {
    record Note(double at, String text) { }

    static final int MOST = 400, LONG = 220;
    private static final Pattern TIME = Pattern.compile("(?<![\\d:.])(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)(?![\\d:])");

    private Comments() { }

    static boolean can(Item it) { return it.file == null && (it.site().youtube() || it.site().name().equals("SoundCloud")); }

    /** Asks the site once; after that the song remembers them. Ordered by time. */
    static List<Note> read(Item it, BooleanSupplier stop) throws IOException, InterruptedException {
        if (it.comments != null || !can(it)) return it.comments == null ? List.of() : it.comments;
        List<String> cmd = new ArrayList<>(List.of("-J", "--no-playlist", "--ignore-no-formats-error", "--write-comments"));
        if (it.site().youtube()) cmd.addAll(List.of("--extractor-args", "youtube:max_comments=300,300,0,0;comment_sort=top"));
        cmd.addAll(List.of("--", it.link()));
        Object o = YouTube.json(cmd, stop);
        Object l = o instanceof Map<?, ?> m ? m.get("comments") : null;
        return it.comments = from(l instanceof List<?> x ? x : List.of(), it.duration);
    }

    static List<Note> from(List<?> comments, double duration) {
        List<Note> all = new ArrayList<>();
        Set<String> had = new HashSet<>();
        for (Object c : comments) {
            String text = Json.str(c, "text");
            if (text == null || !(c instanceof Map<?, ?> m)) continue;
            double at = m.get("start_time") instanceof Number n ? n.doubleValue() : written(text);
            text = text.replaceAll("^\\s*@\\S+:?\\s*", "").replaceAll("\\s+", " ").trim();
            if (at < 0 || duration > 0 && at > duration || text.isEmpty()) continue;
            if (text.codePointCount(0, text.length()) > LONG) text = text.substring(0, text.offsetByCodePoints(0, LONG)).trim() + "…";
            if (had.add((int) at + text)) all.add(new Note(at, text));
            if (all.size() >= MOST) break;
        }
        all.sort(Comparator.comparingDouble(Note::at));
        return Collections.unmodifiableList(all);
    }

    /** The moment a comment is about. -1 if it names none, or so many that it is a tracklist. */
    private static double written(String text) {
        Matcher m = TIME.matcher(text);
        double first = -1;
        int n = 0;
        while (m.find()) {
            double s = (m.group(1) == null ? 0 : Integer.parseInt(m.group(1)) * 3600.0) + Integer.parseInt(m.group(2)) * 60.0 + Integer.parseInt(m.group(3));
            if (n++ == 0) first = s;
        }
        return n >= 1 && n <= 2 && first > 0 ? first : -1;
    }

    /** The ones close to a moment, closest first. */
    static List<Note> near(List<Note> all, double at, double reach) {
        List<Note> l = new ArrayList<>();
        for (Note n : all) if (Math.abs(n.at - at) <= reach) l.add(n);
        l.sort(Comparator.comparingDouble(n -> Math.abs(n.at - at)));
        return l;
    }
}
