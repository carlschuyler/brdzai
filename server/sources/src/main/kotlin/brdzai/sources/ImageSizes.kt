package brdzai.sources

/**
 * Rewrites an image URL on a known CDN to ask for a given size, so clients
 * load a small enough picture straight from the CDN. [px] is the wanted
 * longest side; each CDN offers its own sizes:
 * - Amazon (m.media-amazon.com): any size, via the `._SL<px>_` token (widely
 *   used, not documented by Amazon).
 * - TMDB (image.tmdb.org): fixed poster widths; the smallest whose height
 *   (posters are 2:3) is at least [px], else `original`.
 * - Open Library (covers.openlibrary.org): S, M or L.
 * Other URLs are returned unchanged.
 */
object ImageSizes {
    const val DEFAULT_PX = 320
    const val MIN_PX = 16
    const val MAX_PX = 2000

    private val TMDB_WIDTHS = listOf(92, 154, 185, 342, 500, 780)
    private val TMDB = Regex("""^(https://image\.tmdb\.org/t/p/)[^/]+(/.+)$""")
    private val AMAZON = Regex("""^(https://m\.media-amazon\.com/images/[^?#]+?)(\._[^/]*_)?(\.[A-Za-z]+)$""")
    private val OPEN_LIBRARY = Regex("""^(https://covers\.openlibrary\.org/[^?#]+-)[SML](\.jpg(?:\?.*)?)$""")

    /** [px] clamped to what clients may ask for; null means [DEFAULT_PX]. */
    fun clamp(px: Int?): Int = (px ?: DEFAULT_PX).coerceIn(MIN_PX, MAX_PX)

    fun sized(url: String, px: Int): String {
        TMDB.find(url)?.let { m ->
            val width = TMDB_WIDTHS.firstOrNull { it * 3 / 2 >= px }?.let { "w$it" } ?: "original"
            return m.groupValues[1] + width + m.groupValues[2]
        }
        AMAZON.find(url)?.let { m -> return m.groupValues[1] + "._SL${px}_" + m.groupValues[3] }
        OPEN_LIBRARY.find(url)?.let { m ->
            // Open Library doesn't publish exact pixel sizes; these cut-offs are approximate.
            val size = when { px <= 80 -> "S"; px <= 300 -> "M"; else -> "L" }
            return m.groupValues[1] + size + m.groupValues[2]
        }
        return url
    }
}
