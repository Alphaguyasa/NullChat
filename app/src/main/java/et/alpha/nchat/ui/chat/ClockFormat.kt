package et.alpha.nchat.ui.chat

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Renders an instant by this phone's time zone and language, as they are now.
 *
 * A `SimpleDateFormat` keeps the zone it was made with. The mesh service keeps
 * this process alive for days, so one made at start went on showing the old
 * hour in every chat after the user corrected the phone's time zone.
 *
 * Kept between calls, because every bubble asks. Not thread-safe; only touched
 * from composition.
 */
internal class ClockFormat(private val pattern: String) {

    private var madeFor: Pair<TimeZone, Locale>? = null
    private var format = SimpleDateFormat(pattern, Locale.getDefault())

    fun render(millis: Long): String {
        val now = TimeZone.getDefault() to Locale.getDefault()
        if (madeFor != now) {
            format = SimpleDateFormat(pattern, now.second).apply { timeZone = now.first }
            madeFor = now
        }
        return format.format(Date(millis))
    }
}
