package dev.aliva.app

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.util.zip.ZipInputStream

internal const val DOCX="application/vnd.openxmlformats-officedocument.wordprocessingml.document"
internal const val XLSX="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
internal fun String.isOffice()=this==DOCX || this==XLSX
internal fun String.sourceKind()=when(this){DOCX->"DOCX";XLSX->"XLSX";"application/pdf"->"PDF";else->"Фото"}
internal val importTypes=linkedMapOf("application/pdf" to "pdf","image/jpeg" to "jpg","image/png" to "png",
    "image/webp" to "webp","image/heic" to "heic","image/heif" to "heif",DOCX to "docx",XLSX to "xlsx")

// Logical sections stay beside the page in the encrypted library. Never unzip to disk,
// dereference external relationships, or run macros, fields, links or formulas.
internal object OfficeReader {
    private const val TOO_LARGE="Слишком сложный файл Word или Excel. Сохраните нужные страницы в PDF."
    private const val BAD="Не удалось прочитать файл Word или Excel. Проверьте формат и защиту паролем."
    private const val NO_TEXT="В файле нет доступного текста. Для сканов и рисунков сохраните файл в PDF."
    private const val SECTION_SIZE=12000
    private val sheetName=Regex("xl/worksheets/[a-zA-Z0-9_ .-]+\\.xml")
    fun read(input:InputStream,mime:String):List<String>{
        val files=mutableMapOf<String,ByteArray>()
        var unpacked=0L;var retained=0L;var entries=0
        ZipInputStream(input.buffered()).use{zip->
            val buf=ByteArray(16384)
            while(true){
                val name=zip.nextEntry?.name ?: break
                require(++entries<=4096){TOO_LARGE}
                val keep=if(mime==DOCX)name=="word/document.xml" else
                    name in setOf("xl/workbook.xml","xl/_rels/workbook.xml.rels","xl/sharedStrings.xml","xl/styles.xml") || name.matches(sheetName)
                val part=if(keep)ByteArrayOutputStream()else null
                while(true){
                    val n=zip.read(buf);if(n<0)break
                    unpacked+=n;require(unpacked<=128L*1024*1024){TOO_LARGE}
                    if(part!=null){
                        retained+=n;require(retained<=12L*1024*1024){TOO_LARGE}
                        part.write(buf,0,n)
                    }
                }
                if(part!=null)require(files.put(name,part.toByteArray())==null){BAD}
            }
        }
        val sections=Sections()
        if(mime==DOCX)word(requireNotNull(files["word/document.xml"]){BAD},sections)
        else book(files,sections)
        sections.finish()
        return sections.pages.also{require(it.isNotEmpty()){NO_TEXT}}
    }
    private class Sections{
        val pages=mutableListOf<String>()
        private val page=StringBuilder()
        private var size=0
        var header=""
        fun finish(){
            if(page.isNotBlank()){
                val body=page.toString().trimEnd()
                pages+=if(header.isBlank())body else "Лист «$header»\n$body"
                require(pages.size<=2000){TOO_LARGE}
            }
            page.clear()
        }
        fun line(value:String){
            if(value.isBlank())return
            size+=value.length+1;require(size<=500000 && value.length<=24000){TOO_LARGE}
            if(page.length+value.length>SECTION_SIZE)finish()
            page.append(value).append('\n')
        }
    }

    private fun XmlPullParser.attr(key:String):String?{
        for(i in 0 until attributeCount)if(getAttributeName(i)==key)return getAttributeValue(i)
        return null
    }
    private fun String?.yes()=this=="1" || this=="true" || this=="on"
    private fun parse(xml:ByteArray,visit:XmlPullParser.(Int)->Unit){
        val parser=Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        parser.setInput(ByteArrayInputStream(xml),null)
        var events=0
        while(true){
            val e=parser.nextToken()
            if(e==XmlPullParser.END_DOCUMENT)return
            require(e!=XmlPullParser.DOCDECL && (e!=XmlPullParser.ENTITY_REF || parser.text!=null)){BAD}
            require(parser.depth<=96 && ++events<=1_000_000){TOO_LARGE}
            parser.visit(e)
        }
    }
    private fun Int.characters()=this==XmlPullParser.TEXT || this==XmlPullParser.CDSECT || this==XmlPullParser.ENTITY_REF
    private fun word(xml:ByteArray,out:Sections){
        val line=StringBuilder()
        var skip=0;var inText=false;var hidden=false;var table=0;var body=false
        fun flush(){out.line(line.toString().trimEnd());line.clear()}
        parse(xml){e->
            if(skip!=0){if(e==XmlPullParser.END_TAG && depth==skip)skip=0;return@parse}
            if(e.characters() && inText){line.append(text);return@parse}
            if(e!=XmlPullParser.START_TAG && e!=XmlPullParser.END_TAG)return@parse
            if(!namespace.endsWith("/wordprocessingml/2006/main") && !namespace.endsWith("/wordprocessingml/main"))return@parse
            if(e==XmlPullParser.START_TAG)when(name){
                "body"->body=true
                "del","moveFrom","drawing","pict","object","txbxContent"->skip=depth
                "r"->hidden=false
                "vanish","webHidden"->hidden=attr("val") !in setOf("0","false","off")
                "t"->inText=body && !hidden
                "tab"->if(!hidden)line.append('\t')
                "br","cr"->{if(table==0)flush() else line.append(' ');if(attr("type")=="page")out.finish()}
                "tbl"->table++
            }
            if(e==XmlPullParser.END_TAG)when(name){
                "t"->inText=false
                "p"->if(table==0)flush() else line.append(' ')
                "tc"->{if(line.lastOrNull()==' ')line.setLength(line.length-1);line.append('\t')}
                "tr"->flush()
                "tbl"->table--
                "body"->body=false
            }
        }
        flush()
    }
    private fun book(files:Map<String,ByteArray>,out:Sections){
        val refs=mutableMapOf<String,String>()
        parse(requireNotNull(files["xl/_rels/workbook.xml.rels"]){BAD}){e->
            if(e==XmlPullParser.START_TAG && name=="Relationship" && attr("TargetMode")!="External"){
                val target=attr("Target").orEmpty()
                val part=if(target.startsWith("/"))target.drop(1) else "xl/$target"
                if(part.matches(sheetName))refs[attr("Id").orEmpty()]=part
            }
        }
        val sheets=mutableListOf<Pair<String,String>>()
        var epoch1904=false
        parse(requireNotNull(files["xl/workbook.xml"]){BAD}){e->
            if(e==XmlPullParser.START_TAG)when(name){
                "workbookPr"->epoch1904=attr("date1904").yes()
                "sheet"->if(attr("state") in setOf(null,"visible")){
                    val path=refs[attr("id")] ?: return@parse
                    sheets+=attr("name").orEmpty().take(100) to path
                }
            }
        }
        val strings=mutableListOf<String>()
        files["xl/sharedStrings.xml"]?.let{data->
            val s=StringBuilder();var writing=false;var phonetic=false
            parse(data){e->
                if(e==XmlPullParser.START_TAG)when(name){"si"->s.clear();"rPh"->phonetic=true;"t"->writing=!phonetic}
                if(e.characters() && writing)s.append(text)
                if(e==XmlPullParser.END_TAG)when(name){
                    "t"->writing=false;"rPh"->phonetic=false
                    "si"->{require(strings.size<100000){TOO_LARGE};strings+=s.toString()}
                }
            }
        }
        val formats=mutableMapOf<Int,String>()
        val styles=mutableListOf<Int>()
        files["xl/styles.xml"]?.let{data->
            var cellStyles=false
            parse(data){e->
                if(e==XmlPullParser.START_TAG)when(name){
                    "numFmt"->attr("numFmtId")?.toIntOrNull()?.let{formats[it]=attr("formatCode").orEmpty()}
                    "cellXfs"->cellStyles=true
                    "xf"->if(cellStyles)styles+=attr("numFmtId")?.toIntOrNull() ?: 0
                }
                if(e==XmlPullParser.END_TAG && name=="cellXfs")cellStyles=false
            }
        }
        val seen=mutableSetOf<String>()
        for((title,path) in sheets){
            require(seen.add(path)){BAD}
            out.header=title
            var column=0;var row=0;var hiddenRow=false;var visible=false;var formula=false
            val hidden=java.util.BitSet()
            var type="";var style=0;var valueTag=false;var phonetic=false
            val value=StringBuilder();val line=StringBuilder()
            parse(requireNotNull(files[path]){BAD}){e->
                if(e==XmlPullParser.START_TAG)when(name){
                    "col"->if(attr("hidden").yes()){
                        val lo=attr("min")?.toIntOrNull() ?: 1;val hi=attr("max")?.toIntOrNull() ?: lo
                        require(lo in 1..16384 && hi in lo..16384){BAD};hidden.set(lo,hi+1)
                    }
                    "row"->{column=0;row=attr("r")?.toIntOrNull() ?: row+1;hiddenRow=attr("hidden").yes();line.clear()}
                    "c"->{
                        val letters=attr("r").orEmpty().takeWhile{it in 'A'..'Z'}
                        require(letters.length<=3){BAD}
                        column=if(letters.isEmpty())column+1 else letters.fold(0){n,ch->n*26+(ch-'A')+1}
                        require(column in 1..16384){BAD}
                        type=attr("t").orEmpty();style=attr("s")?.toIntOrNull() ?: 0
                        visible=!hiddenRow && !hidden[column] && formats[styles.getOrNull(style)]!=";;;"
                        value.clear();formula=false
                    }
                    "f"->formula=true
                    "rPh"->phonetic=true
                    "v","t"->valueTag=visible && !phonetic
                }
                if(e.characters() && valueTag)value.append(text)
                if(e==XmlPullParser.END_TAG)when(name){
                    "rPh"->phonetic=false
                    "t","v"->valueTag=false
                    "c"->if(visible){
                        val raw=value.toString()
                        val fmt=styles.getOrNull(style) ?: 0
                        val display=when{
                            formula && raw.isEmpty()->"[формула без сохранённого значения]"
                            raw.isBlank()->""
                            type=="s"->requireNotNull(raw.toIntOrNull()?.let{strings.getOrNull(it)}){BAD}
                            type=="b"->if(raw=="1")"Да" else "Нет"
                            type=="" || type=="n"->formatNumber(raw,fmt,formats[fmt].orEmpty(),epoch1904)
                            else->raw
                        }
                        if(display.isNotBlank()){
                            if(line.isNotEmpty())line.append(" | ")
                            line.append(columnName(column)).append(row).append(" = ").append(display)
                            require(line.length<=24000){TOO_LARGE}
                        }
                        visible=false
                    }
                    "row"->if(!hiddenRow)out.line(line.toString())
                }
            }
            out.finish()
        }
    }
    private fun columnName(column:Int):String{
        var n=column;var s=""
        while(n>0){n--;s=('A'+n%26)+s;n/=26}
        return s
    }
    private fun formatNumber(raw:String,id:Int,pattern:String,epoch1904:Boolean):String{
        if(raw.length>64)return raw
        val number=raw.toBigDecimalOrNull() ?: return raw
        if(number.scale() !in -32..32)return raw
        val fmt=pattern.lowercase().replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."),"")
        if(id==9 || id==10 || '%' in fmt)return number.movePointRight(2).stripTrailingZeros().toPlainString()+"%"
        val date=id in 14..17 || id==22 || 'y' in fmt || 'd' in fmt
        val time=id in 18..22 || id in 45..47 || 'h' in fmt || 's' in fmt
        if(!date && !time)return raw
        val day=number.toLong()
        if(number<BigDecimal.ZERO || number>BigDecimal(2958465) || (!epoch1904 && day==60L) || (!date && day>0))return raw
        val origin=LocalDate.of(if(epoch1904)1904 else 1899,if(epoch1904)1 else 12,if(epoch1904)1 else if(day<60)31 else 30)
        val seconds=number.remainder(BigDecimal.ONE).multiply(BigDecimal(86400)).setScale(0,java.math.RoundingMode.HALF_UP).toLong()
        return listOfNotNull(if(date)origin.plusDays(day+seconds/86400).toString() else null,
            if(time)LocalTime.ofSecondOfDay(seconds%86400).toString() else null).joinToString(" ")
    }
}
