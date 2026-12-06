package com.TopMob.bookmt.data.parser

import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.parser.BookParser
import com.TopMob.bookmt.util.TestDispatcherProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class BookParserFactoryTest {
    @Test fun `file extension takes precedence over misleading provider MIME`() {
        val txt = mockk<BookParser>()
        val epub = mockk<BookParser>()
        every { txt.format } returns BookFormat.TXT
        every { epub.format } returns BookFormat.EPUB
        val factory = BookParserFactory(linkedSetOf(txt, epub))
        assertSame(epub, factory.parserFor("BOOK.EPUB", "text/plain"))
    }

    @Test fun `fb2 zip resolves via filename and fb2 mime types while generic zip is rejected`() {
        val fb2 = Fb2BookParser(TestDispatcherProvider())
        val factory = BookParserFactory(linkedSetOf(fb2))
        assertSame(fb2, factory.parserFor("novel.fb2.zip", "application/zip"))
        assertSame(fb2, factory.parserFor("document", "application/fb2+zip"))
        assertSame(fb2, factory.parserFor("document", "application/x-fictionbook+zip"))
        assertNull(factory.parserFor("archive.zip", "application/zip"))
    }
}
