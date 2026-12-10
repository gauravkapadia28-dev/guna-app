package app.guna.tracker.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The narrowest a segment of a scale may be, in dp, before the scale takes two rows. */
private const val MIN_SEGMENT_DP = 40f

/**
 * Columns of the home grid: three, or two where a third of the screen is too narrow for the
 * longer words of a tile label (a screen under 360 dp, or an enlarged font).
 */
internal fun homeColumns(screenWidthDp: Int, fontScale: Float): Int =
    if (screenWidthDp < 360 || fontScale > 1.1f) 2 else 3

/** [options] as one row of segments if each gets [MIN_SEGMENT_DP] of [widthDp], else as two. */
internal fun scaleRows(options: List<Int>, widthDp: Float): List<List<Int>> = when {
    options.isEmpty() -> emptyList()
    widthDp / options.size >= MIN_SEGMENT_DP -> listOf(options)
    else -> options.chunked((options.size + 1) / 2)
}

/** A segment for each of [options]; tapping the chosen one again picks null. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScaleButtons(
    options: List<Int>,
    selected: Int?,
    modifier: Modifier = Modifier,
    pick: (Int?) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val rows = scaleRows(options, maxWidth.value)
        val perRow = rows.firstOrNull()?.size ?: 1
        Column {
            rows.forEach { row ->
                // A shorter last row keeps the segment width of the row above.
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth(row.size.toFloat() / perRow)) {
                    row.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = selected == option,
                            onClick = { pick(if (selected == option) null else option) },
                            shape = SegmentedButtonDefaults.itemShape(index, row.size),
                            icon = {},
                        ) {
                            // "-4" must not break after the sign.
                            Text(
                                option.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
