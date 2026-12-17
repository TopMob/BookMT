package com.TopMob.bookmt.presentation.components

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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

@Composable
internal fun MarkDetails(mark: Bookmark, dismiss: () -> Unit, delete: (Long) -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.mark_remove)) },
        text = {
            Text(listOfNotNull(mark.chapterTitle, mark.textSnippet, mark.note)
                .filter { it.isNotBlank() }.joinToString("\n").take(360))
        },
        confirmButton = {
            TextButton(onClick = { dismiss(); delete(mark.id) }) {
                Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
