package com.jaynepal.fogexplorer

import android.graphics.Bitmap
import android.graphics.Color

/**
 * The fog is one bitmap covering Singapore, one pixel per 25 m grid cell.
 * Unexplored pixels are solid fog colour; explored ones are transparent.
 * The map draws it as an image layer at partial opacity with smooth scaling,
 * which gives the cleared areas soft edges.
 */
class FogRenderer {
    val bitmap: Bitmap = Bitmap.createBitmap(Grid.width, Grid.height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(FOG_COLOR)
    }

    fun reveal(cells: IntArray) {
        val w = Grid.width
        for (cell in cells) {
            if (cell < 0) continue
            bitmap.setPixel(cell % w, cell / w, Color.TRANSPARENT)
        }
    }

    companion object {
        val FOG_COLOR = Color.rgb(20, 24, 40)
    }
}
