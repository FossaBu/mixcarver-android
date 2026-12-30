package mixcarver;

import static org.junit.Assert.*;
import android.app.Activity;
import android.content.Intent;
import android.os.Environment;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.file.*;
import org.junit.Test;

/** "Open folder" brings up the phone's file manager. */
public class FolderTest {
    @Test public void opens() throws Exception {
        var ins = InstrumentationRegistry.getInstrumentation();
        var c = ins.getTargetContext();
        Activity a = ins.startActivitySync(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Path p = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).toPath();
        if (Files.isDirectory(p.resolve("Mixcarver/Singles/Stems"))) p = p.resolve("Mixcarver/Singles/Stems");
        Path dir = p;
        ins.runOnMainSync(() -> ((MainActivity) a).openFolder(dir));
        for (int n = 0; n < 40 && a.hasWindowFocus(); n++) Thread.sleep(200);
        assertFalse("the file manager came up", a.hasWindowFocus());
        assertNull(State.INSTANCE.getToast());
        Thread.sleep(2500);
    }
}
