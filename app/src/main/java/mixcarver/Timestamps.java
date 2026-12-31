package mixcarver;

import mixcarver.Model.Mark;

import java.util.*;
import java.util.regex.*;

/** Finds tracklists in free text (descriptions, comments, pasted lists) and tidies up titles. */
public final class Timestamps {
    private Timestamps() { }

    private static final String T = "(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)";
    private static final Pattern TIME = Pattern.compile("(?<![\\d:.])" + T + "(?!:?\\d)"); // "2:59: Artist - Title" is one too
    /** "0:00 - 3:45": a start and an end. Only the start matters. */
    private static final Pattern RANGE = Pattern.compile("(?<![\\d:.])(" + T + ")\\s*(?:-|–|—|~|to)\\s*" + T + "(?![\\d:])");
    private static final Pattern NUMBER = Pattern.compile("^\\s*(?:#\\s*\\d{1,3}\\s*[.):\\]-]?|\\d{1,3}\\s*[.)\\]](?!\\d)|\\[\\d{1,3}\\]|\\d{1,3}\\s+[-–—|]\\s)\\s*");
    private static final Pattern DASH = Pattern.compile("\\s+[-–—]\\s+|\\s*[–—]\\s+");

    /**
     * Returns the tracks listed in the text, or an empty list if it isn't a tracklist.
     * Lists of track lengths ("Song 3:45") are understood too when they add up to the length of the recording.
     */
    static List<Mark> parse(String text, double duration, String defaultArtist) {
        if (text == null) return List.of();
        List<double[]> times = new ArrayList<>();
        List<String> names = new ArrayList<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = RANGE.matcher(lines[i]).replaceAll("$1 ");
            Matcher m = TIME.matcher(line);
            if (!m.find()) continue;
            double sec = seconds(m);
            String name = clean(line.substring(0, m.start()) + " " + line.substring(m.end()));
            if (name.isEmpty()) {
                // The time is on its own line, so the name is on the next one.
                int j = i + 1;
                while (j < lines.length && lines[j].isBlank()) j++;
                if (j < lines.length && !TIME.matcher(lines[j]).find()) { name = clean(lines[j]); i = j; }
            }
            times.add(new double[]{sec});
            names.add(name);
        }
        if (times.size() < 2) return List.of();

        double sum = 0;
        boolean rising = true;
        for (int i = 0; i < times.size(); i++) {
            sum += times.get(i)[0];
            if (i > 0 && times.get(i)[0] <= times.get(i - 1)[0]) rising = false;
        }
        if (!rising) {
            if (duration > 0 && Math.abs(sum - duration) <= Math.max(10, duration * 0.03)) {
                double at = 0; // these are lengths, so add them up
                for (double[] t : times) { double len = t[0]; t[0] = at; at += len; }
            } else {
                // Drop stray times ("love the bit at 3:20") by keeping the longest rising run of entries.
                List<Integer> keep = longestRising(times);
                if (keep.size() < 3 || keep.size() < times.size() * 0.6) return List.of();
                List<double[]> t2 = new ArrayList<>(); List<String> n2 = new ArrayList<>();
                for (int k : keep) { t2.add(times.get(k)); n2.add(names.get(k)); }
                times = t2; names = n2;
            }
        }
        List<Mark> out = new ArrayList<>();
        for (int i = 0; i < times.size(); i++) {
            double s = times.get(i)[0];
            if (duration > 0 && s >= duration - 1) break;
            out.add(mark(s, names.get(i), defaultArtist, i + 1));
        }
        return out.size() < 2 ? List.of() : out;
    }

    static Mark mark(double start, String name, String defaultArtist, int n) {
        name = clean(name);
        if (name.isEmpty()) return new Mark(start, defaultArtist, "Track " + n);
        String[] at = splitArtist(name);
        return at == null ? new Mark(start, defaultArtist, name) : new Mark(start, at[0], at[1]);
    }

    /** "Artist - Title" -> {artist, title}, or null when there is no dash. */
    static String[] splitArtist(String s) {
        Matcher m = DASH.matcher(s);
        if (!m.find() || m.start() == 0 || m.end() == s.length()) return null;
        return new String[]{s.substring(0, m.start()).trim(), s.substring(m.end()).trim()};
    }

    private static final Pattern NOISE = Pattern.compile(
            "\\s*[(\\[](?:official|lyrics?|visuali[sz]er|audio|hd|hq|4k|music video|video)(?:\\s+(?:music|lyrics?|video|audio|visuali[sz]er|hd|hq|4k|version))*[)\\]]",
            Pattern.CASE_INSENSITIVE);

    /** Removes "(Official Video)" style tags, but keeps "(Live)", "(Remix)" and so on. */
    static String tidyTitle(String s) {
        String r = NOISE.matcher(s).replaceAll("").trim();
        return r.isEmpty() ? s : r;
    }

    static String clean(String s) {
        s = s.replaceAll("[\\u200B-\\u200F\\u202A-\\u202E\\uFEFF]", "").replace('\u00A0', ' ');
        s = s.replaceAll("\\(\\s*\\)|\\[\\s*\\]|\\{\\s*\\}|<\\s*>", " ").trim();
        s = trimEdges(s);
        s = NUMBER.matcher(s).replaceFirst("");
        return trimEdges(s).replaceAll("\\s+", " ");
    }

    private static String trimEdges(String s) {
        return s.replaceAll("^[\\s\\-–—|:;,•·*►▶➤=~\\p{So}\\uFE0F]+", "").replaceAll("[\\s\\-–—|:;,•·►▶➤=~\\p{So}\\uFE0F]+$", "");
    }

    private static double seconds(Matcher m) {
        int h = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
        return h * 3600.0 + Integer.parseInt(m.group(2)) * 60 + Integer.parseInt(m.group(3));
    }

    private static List<Integer> longestRising(List<double[]> t) {
        int n = t.size(), best = 0;
        int[] len = new int[n], prev = new int[n];
        for (int i = 0; i < n; i++) {
            len[i] = 1; prev[i] = -1;
            for (int j = 0; j < i; j++) if (t.get(j)[0] < t.get(i)[0] && len[j] + 1 > len[i]) { len[i] = len[j] + 1; prev[i] = j; }
            if (len[i] > len[best]) best = i;
        }
        LinkedList<Integer> out = new LinkedList<>();
        for (int i = best; i >= 0; i = prev[i]) out.addFirst(i);
        return out;
    }

    /** Typed times: 1:03:20, 63:20, 63:20.5, or a bare number of minutes. Null if it isn't a time. */
    static Double parseTime(String s) {
        String[] p = s.trim().split(":");
        try {
            double v = 0;
            for (String x : p) v = v * 60 + Double.parseDouble(x.trim());
            if (p.length == 1) v *= 60;
            return v < 0 || Double.isNaN(v) || Double.isInfinite(v) ? null : v;
        } catch (NumberFormatException e) { return null; }
    }

    /** 3:20, or 3:20.50 when it is not a whole second. */
    /** 1.5 or 2, never 2.0. */
    static String plain(double x) { return x == Math.rint(x) ? String.valueOf((long) x) : String.valueOf(x); }

    static String show(double s) {
        long h = Math.round(s * 100);
        return Exporter.hms(h / 100) + (h % 100 == 0 ? "" : String.format(java.util.Locale.ROOT, ".%02d", h % 100));
    }
}
