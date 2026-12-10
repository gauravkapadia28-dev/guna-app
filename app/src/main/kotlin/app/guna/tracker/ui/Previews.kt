package app.guna.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.guna.tracker.entry.FoodLevel
import app.guna.tracker.entry.HomeState
import app.guna.tracker.entry.Tile

/** A narrow phone, at the normal and at an enlarged font. */
@Preview(name = "360 dp, font 1.0", widthDp = 360, fontScale = 1.0f, showBackground = true)
@Preview(name = "360 dp, font 1.3", widthDp = 360, fontScale = 1.3f, showBackground = true)
private annotation class NarrowPreviews

@NarrowPreviews
@Composable
private fun HomePreview() {
    val labels = listOf(
        "Sleep",
        "Food",
        "Laughed in conversation",
        "Measure done or skipped",
        "Away (land type)",
        "Body signs",
    )
    HomeContent(
        HomeState.Ready(tiles = labels.map { Tile(it, it) }, recent = emptyList()),
        open = {},
    )
}

@NarrowPreviews
@Composable
private fun PhaseRatingPreview() {
    FormPreview { ScaleButtons((-4..4).toList(), selected = -4) {} }
}

@NarrowPreviews
@Composable
private fun BowelPreview() {
    FormPreview { BristolList(selected = 3) {} }
}

@NarrowPreviews
@Composable
private fun BodySignsPreview() {
    FormPreview {
        listOf("Dryness", "Heaviness", "Stiffness").forEach { label ->
            CompactScaleRow(label, (0..3).toList(), selected = 1) {}
        }
    }
}

@NarrowPreviews
@Composable
private fun FoodPreview() {
    FormPreview {
        FoodLevelSwitch(FoodLevel.MINIMAL) {}
        ScaleButtons((1..7).toList(), selected = 4) {}
    }
}

/** The padding and spacing of the form screen. */
@Composable
private fun FormPreview(content: @Composable () -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        content()
    }
}
