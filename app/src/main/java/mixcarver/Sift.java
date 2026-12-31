package mixcarver;

import mixcarver.Model.*;

import java.text.Normalizer;
import java.util.*;

/** Finds songs in a list that is already open. Nothing is asked of any site. */
final class Sift {
    private Sift() { }

    /** The words to look for. Capitals and accents don't matter. */
    static List<String> words(String s) {
        List<String> l = new ArrayList<>();
        for (String w : plain(s).split("\\s+")) if (!w.isEmpty()) l.add(w);
        return l;
    }

    /** Whether every word is somewhere in what is known about the song, the tracks inside a mix included. */
    static boolean has(Item i, List<String> words) {
        if (words.isEmpty()) return true;
        StringBuilder b = new StringBuilder();
        for (String s : new String[]{i.title, i.artist, i.album, i.year, i.rawTitle, i.channel, i.name}) add(b, s);
        for (List<Mark> l : i.lists.values()) for (Mark m : l) { add(b, m.artist); add(b, m.title); }
        for (String s : i.tracklist) add(b, s);
        String all = plain(b.toString());
        for (String w : words) if (!all.contains(w)) return false;
        return true;
    }

    private static void add(StringBuilder b, String s) { if (s != null && !s.isEmpty()) b.append(s).append('\n'); }

    private static String plain(String s) {
        boolean simple = true;
        for (int i = 0; i < s.length() && simple; i++) simple = s.charAt(i) < 128;
        return (simple ? s : Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").replace('ø', 'o').replace('Ø', 'o').replace('ł', 'l').replace("ß", "ss").replace('’', '\'')).toLowerCase(Locale.ROOT);
    }
}
