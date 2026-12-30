package mixcarver;

import java.net.URI;
import java.util.*;

/** Which site a link belongs to, and what the app knows about it. */
public record Site(String name, Kind kind) {
    public enum Kind { YOUTUBE, TESTED, LOCKED, OTHER }

    static final Site YOUTUBE = new Site("YouTube", Kind.YOUTUBE);

    private static final Map<String, Site> KNOWN = new LinkedHashMap<>();
    private static void add(String name, Kind k, String... hosts) { for (String h : hosts) KNOWN.put(h, new Site(name, k)); }
    static {
        for (String h : List.of("youtube.com", "youtu.be", "youtube-nocookie.com")) KNOWN.put(h, YOUTUBE);
        add("SoundCloud", Kind.TESTED, "soundcloud.com", "snd.sc");
        add("Bandcamp", Kind.TESTED, "bandcamp.com");
        add("Mixcloud", Kind.TESTED, "mixcloud.com");
        add("Internet Archive", Kind.TESTED, "archive.org");
        add("Audius", Kind.TESTED, "audius.co");
        add("HearThis.at", Kind.TESTED, "hearthis.at");
        // These sell or stream music with copy protection, which this app leaves alone.
        add("Spotify", Kind.LOCKED, "open.spotify.com", "play.spotify.com", "spotify.link");
        add("Apple Music", Kind.LOCKED, "music.apple.com", "itunes.apple.com");
        add("Tidal", Kind.LOCKED, "tidal.com");
        add("Deezer", Kind.LOCKED, "deezer.com", "deezer.page.link");
        add("Qobuz", Kind.LOCKED, "qobuz.com");
        add("Pandora", Kind.LOCKED, "pandora.com");
        add("Napster", Kind.LOCKED, "napster.com");
        add("Audible", Kind.LOCKED, "audible.com", "audible.com.au", "audible.co.uk");
        add("Vimeo", Kind.OTHER, "vimeo.com");
        add("Audiomack", Kind.OTHER, "audiomack.com");
        add("Twitch", Kind.OTHER, "twitch.tv");
        add("TikTok", Kind.OTHER, "tiktok.com");
        add("Instagram", Kind.OTHER, "instagram.com");
        add("Facebook", Kind.OTHER, "facebook.com", "fb.watch");
        add("X", Kind.OTHER, "x.com", "twitter.com");
        add("BBC", Kind.OTHER, "bbc.co.uk", "bbc.com");
    }

    static Site of(String url) {
        if (url.startsWith("search:") || url.startsWith("ytsearch")) return YOUTUBE; // where most of it comes from; each result knows its own site
        String h;
        try { h = URI.create(url).getHost(); } catch (IllegalArgumentException e) { h = null; }
        if (h == null) return new Site("That site", Kind.OTHER);
        h = h.toLowerCase(Locale.ROOT);
        if (h.startsWith("music.amazon.")) return new Site("Amazon Music", Kind.LOCKED);
        for (String p = h; ; p = p.substring(p.indexOf('.') + 1)) {
            Site s = KNOWN.get(p);
            if (s != null) return s;
            if (p.indexOf('.') < 0) return new Site(h.replaceFirst("^(www|m)\\.", ""), Kind.OTHER);
        }
    }

    boolean youtube() { return kind == Kind.YOUTUBE; }
    boolean tested() { return kind == Kind.YOUTUBE || kind == Kind.TESTED; }

    /** The link without the parts that only track who shared it. */
    static String clean(String url) {
        int q = url.indexOf('?');
        if (q < 0) return url;
        int f = url.indexOf('#', q);
        List<String> keep = Arrays.stream(url.substring(q + 1, f < 0 ? url.length() : f).split("&")).filter(p -> !p.isEmpty() && !p.matches("(?i)(utm_[a-z]+|si|fbclid|gclid|igsh)=.*")).collect(java.util.stream.Collectors.toList());
        return url.substring(0, q) + (keep.isEmpty() ? "" : "?" + String.join("&", keep));
    }

    /** A readable stand-in for a title, from the last part of a link: ".../dj-set-one/" gives "Dj set one". */
    static String slug(String url) {
        String p = url.replaceFirst("[?#].*$", "").replaceFirst("/+$", "");
        p = p.substring(p.lastIndexOf('/') + 1).replaceAll("[-_+]+", " ").trim();
        return p.isEmpty() || p.matches("\\d+") ? "" : Character.toUpperCase(p.charAt(0)) + p.substring(1);
    }
}
