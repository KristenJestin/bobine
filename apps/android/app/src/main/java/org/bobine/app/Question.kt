package org.bobine.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** An answer to a [Question]: its words, what it does, red when it [removes] something. */
internal data class Answer(val label: String, val tag: String? = null, val removes: Boolean = false, val run: () -> Unit)

/**
 * A question of the app (#309), one look for each: its [title] 18 sp, its [text] 14 sp under it,
 * then its [answers] at the end, side by side when two, stacked when more (three do not fit side
 * by side on a narrow phone); one that removes is red. [textTag] names the text to the tests.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Question(
    title: String,
    text: String,
    answers: List<Answer>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    textTag: String? = null,
) {
    val buttons: @Composable () -> Unit = {
        answers.forEach { answer ->
            TextButton(onClick = answer.run, modifier = answer.tag?.let { Modifier.testTag(it) } ?: Modifier) {
                Text(answer.label, color = if (answer.removes) Danger else Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold) },
        text = { Text(text, fontSize = 14.sp, lineHeight = 20.sp, modifier = textTag?.let { Modifier.testTag(it) } ?: Modifier) },
        confirmButton = {
            if (answers.size > 2) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) { buttons() }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { buttons() }
            }
        },
        containerColor = Raised,
        titleContentColor = Cream,
        textContentColor = Muted,
    )
}
