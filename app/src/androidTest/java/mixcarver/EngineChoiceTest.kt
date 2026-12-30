package mixcarver
import androidx.test.platform.app.InstrumentationRegistry
import mixcarver.Model.*
import mixcarver.Stems.*
import org.junit.*
import org.junit.Assert.*

/** Choosing an engine has to reach the songs that are on the list already, and mustn't change what else was chosen for them. Uses the app's own list, so not for a phone with work in it. */
class EngineChoiceTest {
    private fun ui(f: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(f)
    private fun item(r: Recipe?, on: Boolean) = Item().apply { stems.recipe = r; stems.on = on }

    @Test fun reachesEverySong() = ui {
        assertTrue("only for an empty list", State.files.items.isEmpty())
        val high = item(Recipe(Engine.DEMUCS, Kind.SIX, listOf("Piano"), Quality.HIGH, Format.MP3), true); val off = item(Recipe.all(Engine.SPLEETER, Kind.VOCALS, Quality.NORMAL, Format.WAV), false); val never = item(null, false)
        val mix = item(null, false); val m = Mark(0.0, "a", "b"); m.stems.recipe = Recipe.all(Engine.DEMUCS, Kind.BEST, Quality.MAX, Format.FLAC); m.stems.on = true; mix.lists["Chapters"] = mutableListOf(m); mix.lists["Mine"] = mutableListOf(); mix.use = "Mine" // not the list in use
        State.files.items.addAll(listOf(high, off, never, mix))
        try {
            State.engine(Engine.PC)
            assertEquals(Recipe(Engine.PC, Kind.SIX, listOf("Piano"), Quality.HIGH, Format.MP3), high.stems.recipe)
            assertEquals(Recipe.all(Engine.PC, Kind.VOCALS, Quality.NORMAL, Format.WAV), off.stems.recipe); assertFalse(off.stems.on)
            assertNull(never.stems.recipe); assertEquals(Engine.PC, usual().engine())
            assertEquals(Recipe.all(Engine.PC, Kind.BEST, Quality.MAX, Format.FLAC), m.stems.recipe)
            off.stems.recipe = off.stems.recipe.with(Engine.SPLEETER)
            State.disconnect()
            assertEquals(Engine.DEMUCS, high.stems.recipe.engine()); assertEquals(Quality.HIGH, high.stems.recipe.quality()); assertEquals(Engine.SPLEETER, off.stems.recipe.engine())
            assertFalse(Prefs.engineChosen); assertEquals(Engine.DEMUCS, usual().engine())
            State.engine(Engine.SPLEETER)
            assertEquals(Recipe.all(Engine.SPLEETER, Kind.FOUR, Quality.NORMAL, Format.MP3), high.stems.recipe)
        } finally { State.files.items.clear() }
    }
}
