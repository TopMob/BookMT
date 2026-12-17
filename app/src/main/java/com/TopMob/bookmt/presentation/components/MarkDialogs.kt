package com.TopMob.bookmt.presentation.components

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.model.Bookmark

@Composable
internal fun ConfirmMarkOutput(count: Int, share: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(if (share) R.string.marks_send else R.string.marks_export)) },
        text = { Text(stringResource(R.string.marks_count, count)) },
        confirmButton = {
            TextButton(onClick = confirm) { Text(stringResource(if (share) R.string.reader_share else R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

internal data class MarkDialogRequest(val mark: Bookmark, val deleting: Boolean = false)

@Composable
internal fun MarkDetails(request: MarkDialogRequest, dismiss: () -> Unit, delete: (Long) -> Unit) {
    val mark = request.mark
    var deleting by remember(request) { mutableStateOf(request.deleting) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(if (deleting) R.string.mark_remove else R.string.mark_details)) },
        text = {
            Text(listOfNotNull(mark.chapterTitle, mark.textSnippet, mark.note)
                .filter { it.isNotBlank() }.joinToString("\n").take(360),
                modifier = Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            TextButton(onClick = {
                if (deleting) {
                    dismiss()
                    delete(mark.id)
                } else deleting = true
            }) {
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(if (deleting) R.string.action_cancel else R.string.action_close)) }
        },
    )
}
