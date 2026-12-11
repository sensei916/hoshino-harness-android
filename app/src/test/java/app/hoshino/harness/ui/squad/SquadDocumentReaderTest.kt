package app.hoshino.harness.ui.squad

import app.hoshino.harness.squad.readSquadDocument
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=android.app.Application::class,sdk=[36])
class SquadDocumentReaderTest {
    @get:Rule val tmp=TemporaryFolder()
    private fun zipped(name:String,vararg entries:Pair<String,String>):File {
        val f=File(tmp.root,name)
        ZipOutputStream(f.outputStream()).use{z->entries.forEach{(path,body)->
            z.putNextEntry(ZipEntry(path));z.write(body.toByteArray());z.closeEntry()
        }}
        return f
    }
    @Test fun textPreviewIsBoundedInBytesWithExplicitPartialAndUnicodeBoundary(){
        val f=tmp.newFile("说明.md")
        f.writeText("a"+"海".repeat(6000))
        val excerpt=readSquadDocument(f,f.name)!!
        assertTrue(excerpt.partial);assertTrue(excerpt.text.toByteArray().size <= 12288)
        assertTrue(excerpt.text.endsWith("海"));assertFalse(excerpt.text.contains('�'))
        f.writeBytes(byteArrayOf(0xff.toByte(),0xfe.toByte())+"北风".toByteArray(Charsets.UTF_16LE))
        assertEquals("北风",readSquadDocument(f,f.name)?.text)
    }
    @Test fun wordAndSlideExposeBodyInNaturalOrder(){
        val f=zipped("file.docx","word/document.xml" to "<w:document xmlns:w='urn:word'><w:body><w:p><w:r><w:t>价格</w:t></w:r><w:r><w:t>为 23</w:t></w:r></w:p></w:body></w:document>")
        assertEquals("价格为 23",readSquadDocument(f,f.name)!!.text)
        fun slide(text:String)="<s><p><r><t>$text</t></r></p></s>"
        val p=zipped("slides.pptx","ppt/slides/slide10.xml" to slide("尾页内容"),"ppt/slides/slide2.xml" to slide("导言"))
        val content=readSquadDocument(p,p.name)!!.text
        assertTrue(content.indexOf("导言")<content.indexOf("尾页内容"))
    }
    @Test fun worksheetResolvesSharedStringsAndCachedValuesAndOdfReadsParagraphs(){
        val x=zipped("probe.xlsx","xl/sharedStrings.xml" to "<sst><si><r><t>北</t></r><r><t>京</t></r></si></sst>",
            "xl/worksheets/sheet1.xml" to "<worksheet><row><c r='B2' t='s'><v>0</v></c><c r='C2'><f>1+1</f><v>2</v></c></row></worksheet>")
        val s=readSquadDocument(x,x.name)!!.text
        assertTrue("B2: 北京" in s);assertTrue("C2: 2" in s);assertFalse("1+1" in s)
        val o=zipped("note.odt","content.xml" to "<doc><body><p>一行 <span>正文</span></p></body></doc>")
        assertEquals("一行 正文",readSquadDocument(o,o.name)?.text)
    }
    @Test fun rejectUnparsedBinaryGenericArchivesDocumentDeclarationsAndOversizeParts(){
        val other=zipped("keep.zip","notes.txt" to "plain file")
        assertNull(readSquadDocument(other,other.name))
        val bad=zipped("bad.docx","word/document.xml" to "<!DOCTYPE harmless><doc><p><t>should not publish</t></p></doc>")
        assertNull(readSquadDocument(bad,bad.name))
        val giant=zipped("big.docx","word/document.xml" to "<doc><t>"+ "x".repeat(1024*1024)+"</t></doc>")
        assertNull(readSquadDocument(giant,giant.name))
        val f=tmp.newFile("opaque.any");f.writeBytes(byteArrayOf(0,0xff.toByte(),0x10))
        assertNull(readSquadDocument(f,f.name))
    }
}
