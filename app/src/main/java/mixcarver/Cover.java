package mixcarver;

import mixcarver.Model.*;

/** The picture of one song or track: which one the user wants, and what Deezer found for it. */
public final class Cover {
    /** Where pictures come from unless the user picks one for a song. */
    public enum Mode {
        OWN("Original cover"), ARTIST("Artist photo (Deezer)"), RELEASE("Release cover (Deezer)"), NONE("No cover art");
        final String label;
        Mode(String l) { label = l; }
        boolean online() { return this == ARTIST || this == RELEASE; }
        @Override public String toString() { return label; }
    }

    public enum Pick { AUTO, CUSTOM, DEEZER, FILE }

    Pick pick = Pick.AUTO;
    byte[] custom;
    private volatile byte[] found;
    private volatile String asked = ""; // what the finished search was for
    volatile boolean searching;

    private static String key(String artist, String title, Mode m) { return (m == Mode.ARTIST ? "a|" : "r|") + artist + "|" + title; }

    /** A long mix isn't a release Deezer would know, so only its tracks are looked up. Files keep the cover they came with. */
    boolean online(Item it, Mark m, Mode mode) {
        return mode != Mode.NONE && (pick == Pick.DEEZER || pick == Pick.AUTO && mode.online() && (m != null || (it.file != null ? it.art == null : it.duration < Model.LONG || it.detailed && it.marks().isEmpty())));
    }

    boolean missing(Item it, Mark m, Mode mode) { return online(it, m, mode) && !asked.equals(key(artist(it, m), title(it, m), mode)); }

    /** Searches Deezer if that is needed and not done yet. Takes a moment, so never call it from the window's own thread. */
    void find(Item it, Mark m, Mode mode) {
        if (!missing(it, m, mode)) return;
        String k = key(artist(it, m), title(it, m), mode);
        byte[] b = Deezer.find(artist(it, m), title(it, m), mode != Mode.ARTIST);
        found = b;
        asked = k;
    }

    boolean found() { return found != null; }

    void again(Item it, Mark m) { Deezer.forget(artist(it, m), title(it, m)); asked = ""; found = null; pick = Pick.DEEZER; }

    /** The picture to show and save, or null. large = the full picture if it is there, not the small one used in the lists. */
    byte[] image(Item it, Mark m, Mode mode, boolean large) {
        if (mode == Mode.NONE) return null;
        if (pick == Pick.CUSTOM) return custom;
        if (online(it, m, mode) && found != null && !missing(it, m, mode)) return found;
        if (m != null && it.cover.pick == Pick.CUSTOM) return it.cover.custom;
        return large && it.art != null || it.thumb == null ? it.art : it.thumb;
    }

    /** One line about where the picture comes from. */
    String source(Item it, Mark m, Mode mode) {
        if (mode == Mode.NONE) return "Cover is set to \"No cover art\", so nothing will be saved.";
        if (pick == Pick.CUSTOM) return "The picture you chose.";
        String own = m != null ? "The picture of the mix." : it.file == null ? "The picture from " + it.site().name() + "." : it.art == null ? "This file has no cover." : "The file's own cover.";
        if (!online(it, m, mode)) return own;
        if (missing(it, m, mode)) return "Searching Deezer…";
        if (found != null) return "Found on Deezer. If it's the wrong one, choose your own or search again after fixing the artist or title.";
        return "Deezer has nothing for this. " + own;
    }

    static String artist(Item it, Mark m) { return m == null ? it.artist : m.artist; }
    static String title(Item it, Mark m) { return m == null ? it.title : m.title; }
}
