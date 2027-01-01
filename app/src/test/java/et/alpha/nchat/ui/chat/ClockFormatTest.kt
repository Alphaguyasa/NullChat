package et.alpha.nchat.ui.chat

import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ClockFormatTest {

    private val zoneBefore = TimeZone.getDefault()
    private val localeBefore = Locale.getDefault()

    @After
    fun restore() {
        TimeZone.setDefault(zoneBefore)
        Locale.setDefault(localeBefore)
    }

    @Test
    fun `a changed time zone shows at once, without a restart`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val format = ClockFormat("HH:mm")
        assertEquals("00:00", format.render(0L))

        TimeZone.setDefault(TimeZone.getTimeZone("Africa/Addis_Ababa"))

        assertEquals("03:00", format.render(0L))
    }

    @Test
    fun `a changed language shows too`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Locale.setDefault(Locale.ENGLISH)
        val format = ClockFormat("MMMM")
        assertEquals("January", format.render(0L))

        Locale.setDefault(Locale.FRENCH)

        assertEquals("janvier", format.render(0L))
    }
}
