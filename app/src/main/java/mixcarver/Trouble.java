package mixcarver;

import java.io.IOException;
import java.util.regex.Pattern;

/** A link that can't be loaded: what it is, why it didn't work, and what the user can do about it. */
public final class Trouble extends IOException {
    final String title, why, fix;
    boolean stop; // the site wants us to slow down, so don't go on with the rest of the list

    private Trouble(String title, String why, String fix) { super(why); this.title = title; this.why = why; this.fix = fix; }

    private static final String OWN = "Save its songs to a playlist of your own, set that playlist's privacy to Unlisted, and paste its link here. A song picked from the list can also be added by its own link.";
    private static final String OTHER = "Look for another upload of the same song.";
    private static final String SEARCH = "To look for it on YouTube, type the artist and title into the box at the top.";

    static final String SLOW = "The engine didn't answer in time.";

    /** Lists that only their owner can see, whatever YouTube answers. Null for any other. */
    static Trouble personal(String list) {
        if (list == null) return null;
        return switch (list) {
            case "LM" -> new Trouble("Liked Music", "Liked Music is private to your YouTube account. This app doesn't sign in, so YouTube won't show it the list.", OWN);
            case "LL" -> new Trouble("Liked videos", "Liked videos are private to your YouTube account. This app doesn't sign in, so YouTube won't show it the list.", OWN);
            case "WL" -> new Trouble("Watch later", "Watch later is private to your YouTube account. This app doesn't sign in, so YouTube won't show it the list.", OWN);
            default -> null;
        };
    }

    /** For a search. */
    static Trouble silent(String who) { return new Trouble("No answer", who + " didn't answer the search.", "Check the internet connection and press Try again, or search on another site."); }

    static Trouble locked(Site s) {
        return new Trouble("Locked by " + s.name(), s.name() + " locks its music with copy protection (DRM). This app doesn't unlock it.", SEARCH + " If you want to keep a copy, many artists sell theirs on Bandcamp.");
    }
    static Trouble lockedSong(Site s) {
        return new Trouble("Locked song", s.name() + " offers no version of this song that can be saved. It is probably copy-protected or for subscribers only.", SEARCH);
    }
    static Trouble preview(Site s) {
        return new Trouble("Preview only", s.name() + " only gives out a short preview of this song. The whole song needs a subscription or a purchase.", "To save the preview anyway, tick the song and download again. " + SEARCH);
    }
    static Trouble live(Site s) {
        return new Trouble("Live stream", "This is a live stream, so it has no end and can't be saved as a song.", "If it's a show, try again after it has finished. For a radio station, look for a page with its past shows.");
    }
    static Trouble upcoming(Site s) { return new Trouble("Not out yet", "This hasn't started yet.", "Try again after it has been shown."); }
    static Trouble artistPage(Site s) {
        return new Trouble("Artist page", "This page lists albums or playlists, not songs.", "Open the album or playlist you want on " + s.name() + ", and paste its link here.");
    }

    /** For YouTube. list is null for a single song. */
    static Trouble of(String list, String message) { return of(Site.YOUTUBE, list, message); }

    /** Turns the site's or yt-dlp's message into something the user can act on. */
    static Trouble of(Site site, String list, String message) {
        String m = message == null ? "" : message, name = site.name();
        boolean yt = site.youtube();
        if (has(m, "Cannot run program|CreateProcess error")) return new Trouble("Engine blocked", "The phone wouldn't start the engine. " + m, "Restart the phone, then try again. If that doesn't help, install Mixcarver again.");
        if (m.equals(SLOW)) return new Trouble("No answer", "The engine (yt-dlp) didn't finish reading this link.", "Press Try again. If it keeps happening, choose Update engine in Settings.");
        if (has(m, "Failed to resolve|getaddrinfo|timed out|Connection (refused|reset|aborted)|Network is unreachable|Unable to connect"))
            return new Trouble("No connection", cap(name) + " couldn't be reached.", yt ? "Check your internet connection, then press Try again." : "Check your internet connection and the spelling of the link, then press Try again.");
        if (has(m, "impersonat|Client Challenge")) return new Trouble(cap(name) + " checks for a browser", cap(name) + " only answers a web browser at the moment, and the app on a phone isn't one.", "Download it from " + cap(name) + " in your browser and add the file here, or use Mixcarver on a Windows PC.");
        if (has(m, "not a bot|HTTP Error 429|Too Many Requests") || !yt && has(m, "HTTP Error 403")) {
            Trouble t = new Trouble(cap(name) + " is refusing", cap(name) + " is refusing requests from this connection for now.", "Wait a while, then press Try again. If it keeps happening, choose Update engine in Settings.");
            t.stop = !has(m, "HTTP Error 403");
            return t;
        }
        if (list != null) {
            if (list.startsWith("RD") && has(m, "does not exist|unviewable|not available|no songs"))
                return new Trouble("Auto-made playlist", "YouTube Music made this list, and shows it only to people who are signed in. This app doesn't sign in.", OWN);
            if (has(m, "does not exist|private|unviewable|not available|no songs"))
                return new Trouble("Playlist not found", "YouTube won't show this playlist. It is private or deleted, or the link is incomplete.",
                        "If it's yours, open it on YouTube, edit it and set its privacy to Unlisted or Public. Then press Try again. If it isn't private, copy its link again.");
        }
        if (has(m, "DRM")) return site.kind() == Site.Kind.LOCKED ? locked(site) : lockedSong(site);
        if (has(m, "confirm your age|age.restricted")) return new Trouble("Age-restricted", name + " only shows this to signed-in adults. This app doesn't sign in.", OTHER);
        if (has(m, "members.only|Join this channel")) return new Trouble("Members only", "Only paying members of the channel can play this.", OTHER);
        if (has(m, "password")  && has(m, "protected by a password|video-password|wrong password")) return new Trouble("Password needed", "The owner has protected this with a password.", "This app can't enter passwords. Ask the owner for a link without one.");
        if (has(m, "Private video|video is private")) return new Trouble("Private video", "The uploader has made this video private.", "If it's yours, set it to Unlisted. Otherwise look for another upload.");
        if (has(m, "in your country|geo.?restrict|your location|your region|not available from your")) return new Trouble("Not available here", "The uploader or the site has blocked this in your country.", OTHER);
        if (has(m, "logged.in|login required|log in|sign in|registered users|--cookies|HTTP Error 401|subscribers? only")) return new Trouble("Sign-in needed", cap(name) + " only shows this to people who are signed in. This app doesn't sign in.",
                "If it's yours, make it public, or download it from the site itself. Otherwise look for the same song elsewhere.");
        if (has(m, "is live|live event|livestream")) return live(site);
        if (has(m, "Video unavailable|has been removed|no longer available|account.*terminated")) return new Trouble("Video unavailable", "This video was removed, or the link is incomplete.", "Copy the link again, or look for another upload.");
        if (has(m, "Nothing was found|No results")) return new Trouble("Nothing found", "The search gave no results.", "Try fewer or different words.");
        if (has(m, "HTTP Error (404|410)|not found")) return new Trouble("Not found", cap(name) + " has nothing at this link. It was removed or is private, or the link is incomplete.",
                "Copy the link again." + (name.equals("SoundCloud") ? " For a private track, use the whole link from its Share button." : ""));
        if (has(m, "Unsupported URL|There are no songs")) return site.tested()
                ? new Trouble("Not a song page", "There is no song, album or playlist at this link.", "Open the song, album or playlist itself on " + name + ", and copy that page's link.")
                : new Trouble("Nothing to save", "The app found no audio on this page. " + cap(name) + " may not be supported.", "If the page has a player, open the song itself and copy that page's link. Otherwise look for it on another site.");
        if (has(m, "report this issue|Unable to extract|Failed to parse|Unexpected API")) return new Trouble("Can't read " + name, cap(name) + " has changed, and the engine (yt-dlp) can't read it at the moment.",
                "Choose Update engine in Settings, then press Try again. If that doesn't help, a later update may. Until then, look for the song on another site.");
        return new Trouble("Couldn't load", m.isBlank() ? name + " gave no reason." : m, "Choose Update engine in Settings, then press Try again. " + (yt ? "YouTube changes often" : "Sites change often") + ", and an old engine is the usual cause.");
    }

    private static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static boolean has(String m, String re) { return Pattern.compile(re, Pattern.CASE_INSENSITIVE).matcher(m).find(); }
}
