package com.TopMob.bookmt

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingBookIntentTest {
    @Test fun acceptsOnlyProviderDocuments() {
        val document = Uri.parse("content://documents/book.txt")
        val file = Uri.parse("file:///private.txt")
        assertTrue(incomingBookUris(Intent(Intent.ACTION_VIEW, file)).isEmpty())
        assertTrue(incomingBookUris(Intent(Intent.ACTION_VIEW, Uri.parse("content:/missing"))).isEmpty())
        assertEquals(listOf(document), incomingBookUris(Intent(Intent.ACTION_VIEW, document)))
        val shared = Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(document, file, document))
        assertEquals(listOf(document), incomingBookUris(shared))
    }

    @Test fun invalidShareExtrasDoNotCrashStartup() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(Intent()))
        assertTrue(incomingBookUris(intent).isEmpty())
    }
}
