// A color chosen from a wheel and its brightness from a slider
package com.yassernull.robiangameturbo.ui.components

import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private fun brightness(color: Int) = FloatArray(3).also { Color.colorToHSV(color, it) }[2]

/** [color] is an opaque ARGB color, no darker than [darkest] of 0 to 1. A fully black one loses its hue. */
@Composable
internal fun colorPicker(color: Int, darkest: Float = .1f, onColor: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AndroidView(
            factory = { context -> ColorWheelView(context, color, brightness(color), onColor) },
            update = {
                it.setColor(color)
                it.setBrightness(brightness(color))
            },
            modifier = Modifier.size(170.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(color)))
            Slider(
                value = brightness(color),
                onValueChange = { value ->
                    val hsv = FloatArray(3).also { Color.colorToHSV(color, it) }
                    onColor(Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], value)))
                },
                valueRange = darkest..1f,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            )
            Text(String.format(java.util.Locale.ROOT, "#%06X", color and 0xFFFFFF), style = MaterialTheme.typography.labelLarge)
        }
    }
}
