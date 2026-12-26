package brdzai.sources

import kotlin.test.Test
import kotlin.test.assertEquals

class ImageSizesTest {
    @Test fun `amazon gets the exact size, replacing any size token`() {
        assertEquals("https://m.media-amazon.com/images/I/51zuwjF8-lL._SL320_.jpg",
            ImageSizes.sized("https://m.media-amazon.com/images/I/51zuwjF8-lL.jpg", 320))
        assertEquals("https://m.media-amazon.com/images/I/51zuwjF8-lL._SL120_.jpg",
            ImageSizes.sized("https://m.media-amazon.com/images/I/51zuwjF8-lL._SS135_.jpg", 120))
    }

    @Test fun `tmdb gets the smallest poster width tall enough`() {
        val u = "https://image.tmdb.org/t/p/w500/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg"
        assertEquals("https://image.tmdb.org/t/p/w92/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg", ImageSizes.sized(u, 100))
        assertEquals("https://image.tmdb.org/t/p/w342/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg", ImageSizes.sized(u, 320))
        assertEquals("https://image.tmdb.org/t/p/w780/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg", ImageSizes.sized(u, 1170))
        assertEquals("https://image.tmdb.org/t/p/original/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg", ImageSizes.sized(u, 1500))
    }

    @Test fun `open library picks S, M or L and keeps the query`() {
        val u = "https://covers.openlibrary.org/b/isbn/9780441172719-L.jpg?default=false"
        assertEquals("https://covers.openlibrary.org/b/isbn/9780441172719-S.jpg?default=false", ImageSizes.sized(u, 60))
        assertEquals("https://covers.openlibrary.org/b/isbn/9780441172719-M.jpg?default=false", ImageSizes.sized(u, 200))
        assertEquals("https://covers.openlibrary.org/b/id/11481354-L.jpg", ImageSizes.sized("https://covers.openlibrary.org/b/id/11481354-M.jpg", 640))
    }

    @Test fun `other hosts unchanged`() {
        assertEquals("https://img.example/beast.png", ImageSizes.sized("https://img.example/beast.png", 320))
    }

    @Test fun `size is clamped, default when absent`() {
        assertEquals(ImageSizes.DEFAULT_PX, ImageSizes.clamp(null))
        assertEquals(ImageSizes.MIN_PX, ImageSizes.clamp(0))
        assertEquals(ImageSizes.MAX_PX, ImageSizes.clamp(99999))
    }
}
