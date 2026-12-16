package pt.ipleiria.museuvirtual

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ipleiria.museuvirtual.ui.PREVIEW_MAX_PX
import pt.ipleiria.museuvirtual.ui.THUMB_MAX_PX
import pt.ipleiria.museuvirtual.ui.ThumbnailSizes
import pt.ipleiria.museuvirtual.ui.sampleSize

class SampleSizeTest {
    @Test
    fun keepsSmallImages() = assertEquals(1, sampleSize(800, 600, 1600))

    @Test
    fun halvesUntilUnderLimit() {
        assertEquals(2, sampleSize(4000, 3000, 1600))
        assertEquals(4, sampleSize(3000, 8000, 1600))
        assertEquals(2, sampleSize(3200, 100, 1600))
    }

    @Test
    fun guardsInvalidDimensionsAndMatchesThumbnailBudgets() {
        assertEquals(1, sampleSize(0, 0, THUMB_MAX_PX))
        assertEquals(1, sampleSize(4000, 3000, 0))
        assertEquals(8, sampleSize(4000, 3000, THUMB_MAX_PX))
        assertEquals(2, sampleSize(4000, 3000, PREVIEW_MAX_PX))

        // Confirma alinhamento de pixéis com o backend (400 px) e dimensões acessíveis (>= 48.dp)
        assertEquals(400, ThumbnailSizes.THUMB_MAX_PX)
        assertEquals(1200, ThumbnailSizes.PREVIEW_MAX_PX)
        assertTrue(ThumbnailSizes.LIST_THUMB_DP >= 48.dp)
        assertTrue(ThumbnailSizes.STRIP_THUMB_DP >= 48.dp)
        assertTrue(ThumbnailSizes.PICKER_GRID_MIN_DP >= 104.dp)
        assertTrue(ThumbnailSizes.COLLECTION_GRID_MIN_DP >= 150.dp)
        assertTrue(ThumbnailSizes.CARD_PREVIEW_HEIGHT_DP >= 180.dp)
    }
}
