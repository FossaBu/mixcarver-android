package mixcarver;

import mixcarver.Model.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Songs behind links that were downloaded for Listen and cut. They stay on disk until the user clears their work, so opening a song again doesn't download it again. */
public final class Heard {
    private Heard() { }

    static volatile Path dir; // null when nothing is kept, because another window keeps the work

    /** Named after the link, so it is found again however the song got back on the list. The ending tells whether an M4A can be made from it. */
    private static String key(Item it) {
        try { return Net.hex(java.security.MessageDigest.getInstance("SHA-1").digest(it.link().getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Points the song at its download, if there is one that will do. */
    static void find(Item it, boolean m4a) {
        Path d = dir;
        if (d == null || it.file != null || it.id == null && it.page == null) return;
        for (boolean kind : m4a ? new boolean[]{true} : new boolean[]{false, true})
            try (var st = Files.newDirectoryStream(d, key(it) + (kind ? "-m4a.*" : "-best.*"))) {
                for (Path p : st) if (Files.isRegularFile(p) && Files.size(p) > 0) { it.audio = p; it.audioM4a = kind; return; }
            } catch (IOException | DirectoryIteratorException ignored) { /* the same as not there */ }
    }

    /** Moves a finished download to where it stays. If that can't be done it is used from where it is. */
    static void keep(Item it, Path from, boolean m4a) {
        it.audio = from; it.audioM4a = m4a;
        Path d = dir;
        if (d == null) return;
        String f = from.getFileName().toString();
        int dot = f.lastIndexOf('.');
        try { it.audio = Files.move(from, d.resolve(key(it) + (m4a ? "-m4a" : "-best") + (dot < 0 ? ".audio" : f.substring(dot))), StandardCopyOption.REPLACE_EXISTING); }
        catch (IOException ignored) { }
    }

    private static List<Path> all() {
        List<Path> out = new ArrayList<>();
        Path d = dir;
        if (d != null) try (var st = Files.newDirectoryStream(d)) { for (Path p : st) if (Files.isRegularFile(p)) out.add(p); } catch (IOException | DirectoryIteratorException ignored) { }
        return out;
    }

    /** "3 songs (120 MB)", or null if there are none. */
    static String size() {
        List<Path> l = all();
        long b = 0;
        for (Path p : l) try { b += Files.size(p); } catch (IOException ignored) { }
        return l.isEmpty() ? null : l.size() + (l.size() == 1 ? " song (" : " songs (") + Math.max(1, Math.round(b / 1e6)) + " MB)";
    }
}
