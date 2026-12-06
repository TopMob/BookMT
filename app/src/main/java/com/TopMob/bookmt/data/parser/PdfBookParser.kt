package com.TopMob.bookmt.data.parser

import android.content.Context
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.data.pdf.PdfDocumentHelper
import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.parser.BookMetadata
import com.TopMob.bookmt.domain.parser.BookParseException
import com.TopMob.bookmt.domain.parser.BookParser
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/** PDF content is rendered by the dedicated platform PdfRenderer + offline PDFBox reader. */
class PdfBookParser(
    private val dispatchers: DispatcherProvider,
    private val context: Context? = null,
) : BookParser {

    override val format: BookFormat = BookFormat.PDF

    override fun canParse(fileName: String, mimeType: String?): Boolean =
        BookFormat.fromFileName(fileName) == BookFormat.PDF ||
            BookFormat.fromMimeType(mimeType) == BookFormat.PDF

    override suspend fun parseMetadata(input: InputStream, fileName: String): BookMetadata =
        withContext(dispatchers.io) {
            val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { "PDF" }
            val temp = File.createTempFile("pdf-meta-", ".pdf", context?.cacheDir)
            try {
                temp.outputStream().use { input.copyTo(it) }
                PdfDocumentHelper.extractMetadata(context, temp, fallbackTitle)
            } finally {
                temp.delete()
            }
        }

    override suspend fun parse(input: InputStream, fileName: String): BookContent =
        throw BookParseException("PDF parsing is not yet implemented")
}
