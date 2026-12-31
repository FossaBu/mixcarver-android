package mixcarver;

import java.nio.file.*;
import java.util.*;

/** Plain data shared by the window, the readers of links and files, and the exporter. */
public final class Model {
    private Model() { }

    /** One entry on the left: a link or search (a playlist, an album, a single video or search results), or the files on this phone. */
    public static final class Source {
        final String url;
        String title;
        boolean playlist, album, search;
        boolean local;            // the files the user added, not a link
        String wantedId;          // video to single out when the link was "this song, inside this playlist"
        String list;              // id of the playlist
        boolean single;           // the answer was one song, not a list
        boolean restored;         // from the last time the app was open, and not shown yet
        List<Item> items;         // null until loaded
        List<Found> found = List.of(); // what a search for playlists gave
        volatile boolean loading;
        Trouble error;            // why nothing could be loaded
        Trouble note;             // why only the linked song was loaded, not the list it was in
        Source(String url, String title) { this.url = url; this.title = title; }
        static Source files() { Source s = new Source("files:", "Files on this phone"); s.local = true; s.items = new ArrayList<>(); return s; }
        Site site() { return Site.of(url); }
        /** A search for playlists: it has no songs of its own, only lists to open. */
        boolean lists() { Search.Query q = Search.of(url); return q != null && q.lists(); }
        /** A search on several sites, so each result has to say where it is from. */
        boolean mixed() { Search.Query q = Search.of(url); return q != null && q.in().size() > 1; }
        String missed;            // the sites that didn't answer a search
        final Map<Search.In, Integer> asked = new EnumMap<>(Search.In.class); // how many batches of results each site has given, or Search.END
        boolean more;             // the next ones are on their way
        @Override public String toString() { return title; }
    }

    /** A playlist that was searched for. */
    public record Found(String title, String by, String url) {
        String about() { Site s = Site.of(url); return (s.youtube() ? "Playlist" : "Recording") + (by.isBlank() ? "" : " by " + by) + " · " + s.name(); }
    }

    /** One song or video behind a link, or one audio file on this phone. */
    public static final class Item {
        final Path file;          // null when it comes from a link
        final String name;        // file name without its extension
        String codec = "", track = "";
        volatile String error;    // why the file can't be read
        final Map<String, String> tags = new LinkedHashMap<>(); // everything the file had, keys in lower case

        String id, rawTitle = "", channel = "";
        String page;              // its link, when it isn't on YouTube
        String thumbUrl, artUrl;  // its pictures, when it isn't on YouTube
        boolean preview, previewOk; // only a short preview can be had, and whether the user wants it anyway
        boolean locked;           // copy-protected or for subscribers
        double duration;
        int index;
        boolean checked;

        volatile boolean detailed;
        volatile Path answer;     // what yt-dlp said about it, so a download doesn't have to ask YouTube again
        volatile long answered;
        String artist = "", title = "", album = "", year = "";
        boolean edited;           // user changed something, so never skip it as "already saved"
        Boolean cutChoice;        // null = decide automatically
        volatile byte[] thumb, art;  // the site's picture, small and large, once loaded
        volatile boolean thumbAsked, artAsked;
        final Cover cover = new Cover();
        final Stems.Pick stems = new Stems.Pick(); // for the whole song; a mix that is cut uses the ones of its tracks
        String savedLook;         // cover setting of the last save, so a changed one is saved again
        boolean onlyLook;         // true while saving again for a new cover alone
        final Map<String, List<Mark>> lists = new LinkedHashMap<>(); // where timestamps came from -> tracks
        String use;               // key into lists
        volatile List<Comments.Note> comments; // what people wrote about moments in it, once asked for
        List<String> tracklist = new ArrayList<>(); // what is played in it, if its page says so without times

        volatile Path start;       // of a link: its first seconds, to hear what it is
        volatile Path audio;       // of a link: already downloaded, to listen to while cutting it by hand
        volatile boolean audioM4a; // whether that is the kind an M4A is made from
        Map<String, Object> saved; // of a file: the changes kept from last time, until the file has been read
        Map<String, byte[]> savedPics;
        boolean heard(boolean m4a) { return here(m4a) || lookedUp(m4a); }
        private boolean lookedUp(boolean m4a) { Heard.find(this, m4a); return here(m4a); }
        private boolean here(boolean m4a) { return audio != null && Files.isRegularFile(audio) && (audioM4a || !m4a); }

        Item() { this(null); }
        Item(Path file) {
            this.file = file;
            String f = file == null ? "" : file.getFileName().toString();
            int dot = f.lastIndexOf('.');
            name = rawTitle = title = dot > 0 ? f.substring(0, dot) : f;
            checked = file != null;
        }

        /** Who made it: the channel behind a link, or the artist of a file. */
        String by() { return file == null ? channel : artist; }
        /** What a mix is called: the title of its page, or a file's album tag, or else its title. */
        String mix() { return file == null ? rawTitle : !album.isBlank() ? album : title.isBlank() ? name : title; }

        String link() { return page != null ? page : YouTube.watch(id); }
        Site site() { return page != null ? Site.of(page) : Site.YOUTUBE; }

        List<Mark> marks() { return use == null ? List.of() : lists.getOrDefault(use, List.of()); }

        /** Songs often have chapters like "Chorus", so only long ones are cut without being asked. */
        boolean cut() {
            if (marks().isEmpty()) return false;
            return cutChoice != null ? cutChoice : marks().size() >= 2 && duration >= LONG && !use.equals(Tracklist.MIXCLOUD);
        }

        /** Keeps the stems choice when this turns out to be a mix, or changes between being cut and being saved whole. */
        void moveStems(boolean cutting) {
            if (marks().isEmpty()) return;
            List<Stems.Pick> tracks = marks().stream().map(m -> m.stems).collect(java.util.stream.Collectors.toList());
            if (cutting) {
                if (stems.on && tracks.stream().noneMatch(p -> p.on)) { tracks.forEach(p -> { p.on = true; p.recipe = stems.recipe; }); if (file != null) checked = true; }
                stems.on = false;
            } else tracks.stream().filter(p -> p.on).findFirst().ifPresent(p -> { stems.on = true; stems.recipe = p.recipe; });
        }
    }

    static final double LONG = 600;

    /** A timestamp inside a mix: where a track starts. It ends where the next one starts. */
    public static final class Mark {
        double start;
        String artist, title;
        boolean on = true;
        double fadeIn, fadeOut;    // seconds, 0 for none
        final Cover cover = new Cover();
        final Stems.Pick stems = new Stems.Pick();
        Mark(double start, String artist, String title) { this.start = start; this.artist = artist; this.title = title; }
        String display() { return artist == null || artist.isBlank() ? title : artist + " - " + title; }
    }
}
