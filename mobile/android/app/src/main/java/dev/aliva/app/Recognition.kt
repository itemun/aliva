package dev.aliva.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

@Serializable private data class RecognitionRequest(val images:List<String>)
class Recognition(private val c:Context){
    private val prefs=c.getSharedPreferences("aliva-recognition",Context.MODE_PRIVATE)
    val url get()=prefs.getString("url",null)?.takeIf{it.isNotBlank()} ?: "https://api.aliva.dev:8443"
    val token get()=prefs.getString("token","")!!
    val configured get()=url.isNotBlank() && token.isNotBlank()
    fun configure(url:String,token:String){
        require(url.isBlank() || (url.startsWith("https://") && android.net.Uri.parse(url).host!=null)){"Нужен HTTPS-адрес отдельного сервера Aliva"}
        prefs.edit().putString("url",url.trim().trimEnd('/')).putString("token",token.trim()).apply()
    }
    suspend fun checkConnection()=withContext(Dispatchers.IO){
        check(configured){"Введите код доступа к серверу"}
        val request=Request.Builder().url("$url/v1/status").header("Authorization","Bearer $token").build()
        val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(15,TimeUnit.SECONDS).build()
        client.newCall(request).execute().use{response->
            check(response.isSuccessful){if(response.code==401)"Проверьте код доступа к серверу" else "Сервер пока недоступен. Попробуйте позже"}
            check(response.body?.string()?.contains("\"status\":\"ok\"")==true){"Неожиданный ответ сервера"}
        }
    }
    private fun encode(bitmap:Bitmap):String=ByteArrayOutputStream().use{out->bitmap.compress(Bitmap.CompressFormat.JPEG,90,out);"data:image/jpeg;base64,"+Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP)}
    fun pageImage(d:Document,p:DocumentPage):String{
        val file=c.app().store.original(d.pageDocument(p))
        if(p.mime=="application/pdf")return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use{fd->PdfRenderer(fd).use{pdf->pdf.openPage(p.pdfIndex).use{page->
            val scale=1800f/maxOf(page.width,page.height)
            val bitmap=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
            try{bitmap.eraseColor(Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);encode(bitmap)}finally{bitmap.recycle()}
        }}}
        val bitmap=decodePageBitmap(file);return try{encode(bitmap)}finally{bitmap.recycle()}
    }
    suspend fun recognize(d:Document):Extraction=withContext(Dispatchers.IO){
        check(configured){"Подключите распознавание в настройках. Документ уже сохранён на телефоне."}
        val pages=c.app().store.pages(d)
        require(pages.size in 1..10){"Для распознавания нужен документ от 1 до 10 страниц"}
        val images=mutableListOf<String>();val positions=mutableListOf<Int>();val failed=mutableListOf<PageText>()
        pages.forEachIndexed{i,p->try{images+=pageImage(d,p);positions+=i+1}catch(e:Exception){failed+=PageText(i+1,"[Не удалось прочитать страницу]","unreadable")}}
        check(images.isNotEmpty()){"Не удалось прочитать страницы. Оригиналы сохранены — попробуйте переснять их."}
        val body=json.encodeToString(RecognitionRequest(images))
        require(body.length<=18*1024*1024){"Документ слишком большой для распознавания"}
        val request=Request.Builder().url("$url/v1/recognize").header("Authorization","Bearer $token").post(body.toRequestBody("application/json".toMediaType())).build()
        val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(15,TimeUnit.SECONDS).writeTimeout(40,TimeUnit.SECONDS)
            .readTimeout(95,TimeUnit.SECONDS).callTimeout(110,TimeUnit.SECONDS).build()
        val call=client.newCall(request)
        val result=suspendCancellableCoroutine<String>{continuation->
            continuation.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:java.io.IOException){if(continuation.isActive)continuation.resumeWith(Result.failure(e))}
                override fun onResponse(call:Call,response:Response){
                    val value=runCatching{response.use{
                        check(it.isSuccessful){when(it.code){401->"Проверьте код доступа к распознаванию";429->"Сервис занят. Попробуйте позже";else->"Распознавание недоступно. Оригинал сохранён; можно повторить."}}
                        it.body?.string() ?: error("Пустой ответ сервера")
                    }}
                    if(continuation.isActive)continuation.resumeWith(value)
                }
            })
        }
            check(result.length<=250000){"Ответ слишком большой"}
            val extraction=json.decodeFromString<Extraction>(result)
            check(extraction.pages.size==images.size && extraction.pages.map{it.page}.sorted()==(1..images.size).toList()){"Сервер не вернул все страницы. Оригиналы сохранены, повторите распознавание."}
            val mapped=(extraction.pages.map{it.copy(page=positions[it.page-1])}+failed).sortedBy{it.page}
            extraction.copy(pages=mapped,text=mapped.joinToString("\n\n"){"Страница ${it.page}\n${it.text}"},tasks=extraction.tasks.map{t->t.copy(sourcePage=t.sourcePage?.let{positions.getOrNull(it-1)})})
    }
}

fun decodePageBitmap(file:java.io.File):Bitmap{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,bounds)
        require(bounds.outWidth>0 && bounds.outHeight>0){"Не удалось прочитать изображение"}
        var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>2400)sample*=2
        val bitmap=BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample}) ?: error("Не удалось прочитать изображение")
        val orientation=runCatching{android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1)}.getOrDefault(1)
        val matrix=android.graphics.Matrix().apply{when(orientation){
            2->setScale(-1f,1f);3->setRotate(180f);4->setScale(1f,-1f)
            5->{setRotate(90f);postScale(-1f,1f)};6->setRotate(90f)
            7->{setRotate(-90f);postScale(-1f,1f)};8->setRotate(-90f)
        }}
        val upright=if(matrix.isIdentity)bitmap else Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,matrix,true)
        if(upright!==bitmap)bitmap.recycle()
        return upright
}
