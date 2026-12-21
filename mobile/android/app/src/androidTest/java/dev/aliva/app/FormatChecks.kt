package dev.aliva.app

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Local synthetic fixtures. An optional HEIC from the host exercises the OS decoder. */
internal suspend fun formatChecks(c:Context,withHeic:Boolean=false){
    val store=c.app().store
    val client=Recognition(c)
    val root=File(c.cacheDir,"camera").apply{mkdirs()}
    fun uri(file:File)=FileProvider.getUriForFile(c,"${c.packageName}.files",file)
    fun office(name:String,vararg entries:Pair<String,String>)=File(root,name).apply{
        ZipOutputStream(outputStream()).use{zip->for((path,xml) in entries){
            zip.putNextEntry(ZipEntry(path));zip.write(xml.toByteArray());zip.closeEntry()
        }}
    }
    val doc=office("protocol.docx","word/document.xml" to """
        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>
        <w:p><w:r><w:t>Приём &amp; </w:t></w:r><w:r><w:t>осмотр</w:t></w:r></w:p>
        <w:p><w:del><w:r><w:t>НЕ ВКЛЮЧАТЬ</w:t></w:r></w:del><w:r><w:rPr><w:vanish/></w:rPr><w:t>СКРЫТО</w:t></w:r></w:p>
        <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Показатель</w:t></w:r></w:p></w:tc>
        <w:tc><w:p><w:r><w:t>4,30 ммоль/л</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
        <w:p><w:r><w:br w:type="page"/><w:t>Контроль 01.02.2027</w:t></w:r></w:p></w:body></w:document>""".trimIndent(),
        "word/comments.xml" to "<comments>НЕ ВКЛЮЧАТЬ</comments>")
    val book=office("results.xlsx",
        "xl/workbook.xml" to """<workbook xmlns:r="urn:rel"><sheets>
        <sheet name="Анализы" r:id="rId2"/><sheet name="Секрет" state="veryHidden" r:id="rId1"/>
        <sheet name="Второй" r:id="rId3"/></sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/>
        <Relationship Id="rId2" Target="/xl/worksheets/sheet2.xml"/><Relationship Id="rId3" Target="worksheets/sheet3.xml"/></Relationships>""",
        "xl/sharedStrings.xml" to """<sst><si><r><t>Желе</t></r><r><t>зо</t></r></si></sst>""",
        "xl/styles.xml" to """<styleSheet><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="10"/></cellXfs></styleSheet>""",
        "xl/worksheets/sheet1.xml" to """<worksheet><row><c><v>СКРЫТО</v></c></row></worksheet>""",
        "xl/worksheets/sheet2.xml" to """<worksheet><cols><col min="4" max="4" hidden="1"/></cols>
        <sheetData><row r="7"><c r="A7" t="s"><v>0</v></c><c r="C7"><v>3.70</v></c><c r="D7"><v>СКРЫТО</v></c>
        <c r="E7" s="1"><v>45292</v></c><c r="G7" s="2"><f>0.1+0.15</f><v>0.25</v></c></row>
        <row hidden="true"><c><v>СКРЫТО</v></c></row></sheetData></worksheet>""",
        "xl/worksheets/sheet3.xml" to """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Повтор</t></is></c>
        <c r="B1"><f>NO_EXECUTE()</f></c></row></sheetData></worksheet>""")
    val pdf=File(root,"layers.pdf")
    val file=PdfDocument()
    try{
        val paint=Paint().apply{textSize=13f;color=Color.BLACK}
        repeat(4){n->
            val page=file.startPage(PdfDocument.PageInfo.Builder(595,842,n+1).create())
            if(n!=1)repeat(8){row->page.canvas.drawText("Показатель $row   7,04 ммоль/л   21.12.2026",52f,60f+row*24,paint)}
            if(n==1 || n==2)page.canvas.drawLine(18f,475f,410f,361f,Paint().apply{color=Color.BLUE;strokeWidth=6f})
            if(n==3)page.canvas.drawLine(18f,475f,410f,361f,Paint().apply{color=Color.BLACK;strokeWidth=2f})
            file.finishPage(page)
        }
        pdf.outputStream().use{file.writeTo(it)}
    }finally{file.close()}
    val draft=store.createDraft("Synthetic formats")
    fun current()=store.state.value.documents.single{it.id==draft.id}
    try{
        store.addPages(draft.id,uri(doc))
        store.addPages(draft.id,uri(book))
        store.addPages(draft.id,uri(pdf))
        val pages=current().pages
        check(pages.size==8)
        val texts=pages.map(client::pageText)
        check(texts[0]=="Приём & осмотр\nПоказатель\t4,30 ммоль/л"){texts[0].orEmpty()}
        check(texts[1]=="Контроль 01.02.2027")
        check(texts[2]=="Лист «Анализы»\nA7 = Железо | C7 = 3.70 | E7 = 2024-01-01 | G7 = 25%"){texts[2].orEmpty()}
        check(texts[3]!!.contains("Повтор") && !texts[3]!!.contains("NO_EXECUTE"))
        if(Build.VERSION.SDK_INT>=35)check(texts[4]?.contains("7,04 ммоль/л")==true){"PDF text layer missing"}
        check(texts[5]==null && texts[6]==null && texts[7]==null && client.pageImage(current(),pages[5]).startsWith("data:image/jpeg"))
        check(usablePdfText("abc")==null && usablePdfText("Текст с повреждением \uFFFD".repeat(12))==null)
        check(serverStage("""{"stage":"text"}""")==OcrStage.STRUCTURING)
        val broken=office("broken.docx","word/document.xml" to "<!DOCTYPE a><a/>")
        check(runCatching{store.addPages(draft.id,uri(broken))}.isFailure && current().pages==pages)
        store.movePage(draft.id,pages[2].id,-1)
        store.removePage(draft.id,pages[3].id)
        check(current().pages[1].officeText==texts[2])
        check(store.vault.read(store.vault.original(pages[2].filename)).use{it.readBytes()}.contentEquals(book.readBytes()))
        if(withHeic){
            val image=File(root,"sample.heic")
            File(c.filesDir,"fixture.heic").copyTo(image,overwrite=true)
            store.addPages(draft.id,uri(image))
            val p=current().pages.last()
            check(p.mime in listOf("image/heic","image/heif") && client.pageText(p)==null)
            val bitmap=store.renderOriginal(p)
            check(bitmap.width==640 && bitmap.height==896);bitmap.recycle()
            check(client.pageImage(current(),p).startsWith("data:image/jpeg"))
        }
        val copy=File(root,"formats.aliva")
        val password="synthetic-format-check"
        Backups.export(c,uri(copy),password)
        val prepared=Backups.prepare(c,uri(copy),password)
        try{check(prepared.library.documents.single{it.id==draft.id}.pages==current().pages)}finally{prepared.close()}
    }finally{store.deleteDocument(current())}
}
