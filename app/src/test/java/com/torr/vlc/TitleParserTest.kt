import com.torr.vlc.data.TitleParser
import com.torr.vlc.util.Fmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleParserTest {

    @Test
    fun parsesSxxExx() {
        val p = TitleParser.parse("The.Last.of.Us.S02E05.1080p.WEB-DL.mkv")
        assertEquals(2, p.season)
        assertEquals(5, p.episode)
        assertEquals("The Last of Us", p.series)
    }

    @Test
    fun parsesNxNn() {
        val p = TitleParser.parse("Friends.3x14.The.One.With.720p.mkv")
        assertEquals(3, p.season)
        assertEquals(14, p.episode)
        assertEquals("Friends", p.series)
    }

    @Test
    fun parsesRussianWords() {
        val p = TitleParser.parse("Мастер и Маргарита.Серия 7.1080p.mkv")
        assertEquals(7, p.episode)
        assertTrue(p.series!!.startsWith("Мастер"))
    }

    @Test
    fun movieHasNoEpisode() {
        val p = TitleParser.parse("Dune.Part.Two.2024.2160p.HDR.mkv")
        assertNull(p.episode)
        assertEquals("Dune Part Two", p.series)
        assertEquals(2024, p.year)
    }

    @Test
    fun episodeTitleAfterMarker() {
        val p = TitleParser.parse("Show.S01E03.Pilot.1080p.mkv")
        assertEquals("Pilot", p.episodeTitle)
    }

    @Test
    fun seriesStopsAtEpisodeMarker() {
        val p = TitleParser.parse("Show.Name.S01E01.Pilot.720p.mp4")
        assertEquals("Show Name", p.series)
        assertEquals("Pilot", p.episodeTitle)
        assertEquals(1, p.episode)
    }

    @Test
    fun formatsTime() {
        assertEquals("00:00", Fmt.time(0))
        assertEquals("01:05", Fmt.time(65_000))
        assertEquals("1:01:05", Fmt.time(3_665_000))
    }
}
