package dev.aliva.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.models.selection.SelectionBoundary
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.ext.SdkExtensions

// Only use a complete, legible native text layer. Empty, mixed and ambiguous
// pages keep the existing image + handwriting checks. Decide per selected page.
internal fun usablePdfText(raw:String):String? {
    val text=raw.replace("\r\n","\n").replace('\r','\n').trim()
    if(text.length !in 64..24000 || text.count{it.isLetterOrDigit()}<40 ||
        text.count{it.isLetter()}<15 || text.count{it.isWhitespace()}<4 ||
        text.contains("[неразборчиво]") || text.contains("(cid:") ||
        text.any{it=='\uFFFD' || it in '\uE000'..'\uF8FF' || it.isISOControl() && it !in "\n\t"} ||
        text.count{it=='?'}>text.length/30 || text.count{it.isLetterOrDigit()}*3<text.length)return null
    return text
}

internal fun Store.pdfText(p:DocumentPage):String?{
    if(p.mime!="application/pdf" || Build.VERSION.SDK_INT<31)return null
    return try{
        val (text,boxes)=when{
            Build.VERSION.SDK_INT>=35->descriptor(p.filename).use{fd->PdfRenderer(fd).use{pdf->
                if(pdf.pdfFormType!=PdfRenderer.PDF_FORM_TYPE_NONE)return null
                pdf.openPage(p.pdfIndex).use{page->
                    if(page.imageContents.isNotEmpty())return null
                    val raw=page.textContents.joinToString("\n"){it.text}
                    val readable=usablePdfText(raw) ?: return null
                    val selection=page.selectContent(SelectionBoundary(0),SelectionBoundary(raw.lastIndex)) ?: return null
                    readable to selection.selectedTextContents.flatMap{it.bounds}
                }
            }}
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)>=13->
                descriptor(p.filename).use{fd->PdfRendererPreV(fd).use{pdf->
                    if(pdf.pdfFormType!=PdfRendererPreV.PDF_FORM_TYPE_NONE)return null
                    pdf.openPage(p.pdfIndex).use{page->
                        if(page.imageContents.isNotEmpty())return null
                        val raw=page.textContents.joinToString("\n"){it.text}
                        val readable=usablePdfText(raw) ?: return null
                        val selection=page.selectContent(SelectionBoundary(0),SelectionBoundary(raw.lastIndex)) ?: return null
                        readable to selection.selectedTextContents.flatMap{it.bounds}
                    }
                }}
            else->return null
        }
        // Some readers expose only tagged images. A scan behind a small text
        // header, blank render, or coloured pen marks should still take the image path.
        if(boxes.size in 1..3000 && looksLikeText(p,text,boxes))text else null
    }catch(_:Exception){null}catch(_:LinkageError){null}
}

private fun Store.looksLikeText(p:DocumentPage,text:String,boxes:List<RectF>):Boolean=
    descriptor(p.filename).use{fd->PdfRenderer(fd).use{pdf->pdf.openPage(p.pdfIndex).use{page->
        val scale=860f/maxOf(page.width,page.height)
        val b=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),
            (page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
        try{
            b.eraseColor(Color.WHITE)
            page.render(b,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            // Android may omit untagged images and vector ink from imageContents.
            // Compare visible ink with the text selection. Ignore straight table rules.
            val w=b.width;val h=b.height
            val pixels=IntArray(w*h)
            b.getPixels(pixels,0,w,0,0,w,h)
            var colored=0;var ink=0
            val dark=BooleanArray(pixels.size)
            for((i,pixel) in pixels.withIndex()){
                val r=Color.red(pixel);val g=Color.green(pixel);val blue=Color.blue(pixel)
                if(maxOf(r,g,blue)-minOf(r,g,blue)>38)colored++
                if(minOf(r,g,blue)<215){dark[i]=true;ink++}
            }
            if(colored>=36 || ink !in text.length..text.length*90)return false
            val covered=BooleanArray(pixels.size)
            var budget=4*w*h
            for(rect in boxes){
                val l=((rect.left*scale).toInt()-3).coerceIn(0,w)
                val r=((rect.right*scale).toInt()+4).coerceIn(0,w)
                val t=((rect.top*scale).toInt()-3).coerceIn(0,h)
                val end=((rect.bottom*scale).toInt()+4).coerceIn(0,h)
                if(l>=r || t>=end)return false
                budget-=(r-l)*(end-t)
                if(budget<0)return false
                for(y in t until end)covered.fill(true,y*w+l,y*w+r)
            }
            fun rule(start:Int,stride:Int,length:Int){
                var run=0
                for(i in 0..length){
                    if(i<length && dark[start+i*stride])run++ else{
                        if(run>=42)for(j in i-run until i)covered[start+j*stride]=true
                        run=0
                    }
                }
            }
            for(y in 0 until h)rule(y*w,1,w)
            for(x in 0 until w)rule(x,w,h)
            var outside=0
            for(i in dark.indices)if(dark[i] && !covered[i] && ++outside>25)return false
            true
        }finally{b.recycle()}
    }}}
