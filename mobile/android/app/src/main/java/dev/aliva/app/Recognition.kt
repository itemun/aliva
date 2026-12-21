package dev.aliva.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

@Serializable private data class RecognitionRequest(val pageId:String,val action:String?=null,val images:List<String> = emptyList(),val handwritten:Boolean=false,val sourceText:String?=null)

// Missing classification (including an older server) must not enable proposals.
internal fun Extraction.checkedForReview(handwritten:Boolean):Extraction{
    val p=pages.single().copy(compared=false,detail=null)
    if(!handwritten && p.checkedPrint && p.review==null && p.status=="ok" &&
        p.text.isNotBlank() && !p.text.contains("[неразборчиво]"))return copy(pages=listOf(p))
    val review=p.review ?: PageReview("unavailable")
    val safe=p.copy(review=review,checkedPrint=false,status=if(p.status=="ok")"partial" else p.status)
    return copy(tasks=emptyList(),summary="",pages=listOf(safe))
}
class Recognition(private val c:Context){
    private val prefs=c.getSharedPreferences("aliva-recognition",Context.MODE_PRIVATE)
    init {
        if(!prefs.getBoolean("ruDefault",false)){
            val previous=prefs.getString("url",null)?.trim()?.trimEnd('/')
            val edit=prefs.edit().putBoolean("ruDefault",true)
            if(previous==OLD_URL)edit.putString("url",DEFAULT_URL)
            edit.apply()
        }
    }
    val url get()=prefs.getString("url",null)?.takeIf{it.isNotBlank()} ?: DEFAULT_URL
    val token get()=prefs.getString("sealedToken",null)?.let{runCatching{c.app().store.vault.openToken(it)}.getOrDefault("")} ?: prefs.getString("token","").orEmpty()
    internal fun protectCredential(){
        val clear=prefs.getString("token",null) ?: return
        val vault=c.app().store.vault
        val sealed=vault.sealToken(clear)
        check(vault.openToken(sealed)==clear)
        check(prefs.edit().putString("sealedToken",sealed).remove("token").commit())
    }
    val configured get()=url.isNotBlank() && token.isNotBlank()
    fun configure(url:String,token:String){
        require(url.isBlank() || (url.startsWith("https://") && android.net.Uri.parse(url).host!=null)){"Нужен HTTPS-адрес отдельного сервера Aliva"}
        prefs.edit().putString("url",url.trim().trimEnd('/')).putString("sealedToken",c.app().store.vault.sealToken(token.trim())).remove("token").apply()
    }
    suspend fun checkConnection(url:String=this.url,token:String=this.token)=withContext(Dispatchers.IO){
        val endpoint=url.trim().trimEnd('/')
        require(endpoint.startsWith("https://") && android.net.Uri.parse(endpoint).host!=null){"Нужен HTTPS-адрес сервера Aliva"}
        check(token.isNotBlank()){"Введите код доступа к серверу"}
        val request=Request.Builder().url("$endpoint/v1/status").header("Authorization","Bearer "+token.trim()).build()
        val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(15,TimeUnit.SECONDS).build()
        client.newCall(request).execute().use{response->
            check(response.isSuccessful){if(response.code==401)"Проверьте код доступа к серверу" else "Сервер пока недоступен. Попробуйте позже"}
            check(response.body?.string()?.contains("\"status\":\"ok\"")==true){"Неожиданный ответ сервера"}
        }
    }
    private fun encode(bitmap:Bitmap):String=ByteArrayOutputStream().use{out->
        for(quality in listOf(90,80,68,50)){
            out.reset()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,out))
            if(out.size()<=3_932_100)return@use "data:image/jpeg;base64,"+Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP)
        }
        error("JPEG exceeds page payload")
    }
    fun pageImage(d:Document,p:DocumentPage):String{
        val store=c.app().store
        if(p.mime=="application/pdf")return store.descriptor(p.filename).use{fd->PdfRenderer(fd).use{pdf->pdf.openPage(p.pdfIndex).use{page->
            val scale=1800f/maxOf(page.width,page.height)
            val bitmap=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
            try{bitmap.eraseColor(Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);encode(bitmap)}finally{bitmap.recycle()}
        }}}
        val bitmap=store.decodePageBitmap(p.filename);return try{encode(bitmap)}finally{bitmap.recycle()}
    }
    internal fun pageText(page:DocumentPage):String?=when{
        page.mime.isOffice()->requireNotNull(page.officeText?.takeIf{it.isNotBlank() && it.length<=25000})
        page.mime=="application/pdf"->c.app().store.pdfText(page)
        else->null
    }
    // Freeze the endpoint for this worker, including result acknowledgement.
    private val endpoint by lazy { url }
    private val credential by lazy { token }

    private suspend fun send(payload:RecognitionRequest):Pair<Int,String> {
        val request=Request.Builder().url("$endpoint/v1/recognize")
            .header("Authorization","Bearer $credential")
            .post(json.encodeToString(payload).toRequestBody("application/json".toMediaType())).build()
        val call=client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation{ call.cancel() }
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:java.io.IOException){
                    continuation.resumeWith(Result.failure(e))
                }
                override fun onResponse(call:Call,response:Response){
                    continuation.resumeWith(runCatching { response.use {
                        val body=it.peekBody(1_048_577L).string()
                        if(body.toByteArray().size>1_048_576)throw PageFailure("Ответ слишком большой")
                        it.code to body
                    } })
                }
            })
        }
    }

    internal suspend fun recognizePage(d:Document,page:DocumentPage,id:String,
        onStage:(OcrStage)->Unit={}):Extraction=withContext(Dispatchers.IO){
        if(!configured)throw PageFailure("Подключите распознавание в настройках.")
        val poll=RecognitionRequest(pageId=id,action="status")
        var upload=false
        var sent=false
        onStage(OcrStage.CONNECTING)
        while(true){
            ensureActive()
            val (code,body)=if(upload)uploads.withPermit{
                onStage(OcrStage.PREPARING)
                val payload=try{
                    val text=if(d.ocr?.handwritten==true)null else pageText(page)
                    if(text!=null)RecognitionRequest(pageId=id,sourceText=text)
                    else RecognitionRequest(pageId=id,images=listOf(pageImage(d,page)),handwritten=d.ocr?.handwritten==true)
                }catch(e:Exception){
                    throw PageFailure("Не удалось открыть страницу. Проверьте оригинал или переснимите её.")
                }
                if(payload.images.any{it.length>5*1024*1024})throw PageFailure("Фото слишком большое. Откройте «Изменить страницы» и переснимите лист.")
                sent=true
                onStage(OcrStage.UPLOADING)
                send(payload)
            }else send(poll)
            when(code){
                200->{
                    val result=try{json.decodeFromString<Extraction>(body)}catch(e:Exception){
                        throw PageFailure("Не удалось прочитать ответ сервера.",renew=true)
                    }
                    val p=result.pages.singleOrNull()
                    if(p?.page!=1 || p.status !in listOf("ok","partial","unreadable") ||
                        result.tasks.any{it.sourcePage!=null && it.sourcePage!=1})
                        throw PageFailure("Сервер вернул неполную страницу.",renew=true)
                    return@withContext result.checkedForReview(d.ocr?.handwritten==true)
                }
                202->{
                    upload=false
                    val stage=serverStage(body)
                    onStage(stage)
                    delay(if(stage.fastPoll)1000L else 3000L)
                }
                400,404->{
                    // Missing job after expiry/restart, or a previous synchronous server.
                    if(!upload && !sent)upload=true
                    else throw PageFailure("Сервер не принял страницу. Проверьте подключение.",transient=code==404)
                }
                401,403->throw PageFailure("Проверьте код доступа к распознаванию в профиле.")
                409,410->throw PageFailure("Запрос устарел. Продолжите распознавание.",renew=true)
                413->throw PageFailure("Фото слишком большое. Откройте «Изменить страницы» и переснимите лист.")
                429->if(body.contains("\"hourly_limit\""))
                    throw PageFailure("Часовой лимит исчерпан. Он обновится в течение часа.",transient=true,quota=true)
                else throw PageFailure("Сервис занят.",transient=true)
                502->if(body.contains("\"invalid_result\""))throw PageFailure("Модель вернула неполный ответ. Повторите эту страницу. Если ошибка повторится, проверьте снимок.",renew=true)
                    else throw PageFailure("Сервис временно недоступен.",transient=true)
                503,504->throw PageFailure(if(code==504)"Модель не успела ответить." else "Модель временно недоступна.",
                    transient=true,renew=body.contains("\"provider_timeout\"") || body.contains("\"provider_unavailable\""))
                else->throw PageFailure("Не удалось получить ответ сервера.",transient=code in 500..599)
            }
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    suspend fun acknowledge(id:String){
        // A missing receipt is harmless: the cache also expires on the server.
        try{withTimeoutOrNull(4000){send(RecognitionRequest(pageId=id,action="ack"))}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){ /* checkpoint already committed */ }
    }
    companion object {
        const val DEFAULT_URL="https://api-ru.aliva.dev:9443"
        const val OLD_URL="https://api.aliva.dev:8443"
        // Never hold six bitmaps/base64 payloads in memory during inference.
        private val uploads=Semaphore(2)
        private val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(15,TimeUnit.SECONDS).writeTimeout(40,TimeUnit.SECONDS)
            .readTimeout(100,TimeUnit.SECONDS).callTimeout(120,TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
    }
}

fun Store.decodePageBitmap(name:String,limit:Int=2400):Bitmap{
        val file=vault.original(name)
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};vault.read(file).use{BitmapFactory.decodeStream(it,null,bounds)}
        require(bounds.outWidth>0 && bounds.outHeight>0){"Не удалось прочитать изображение"}
        var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>limit)sample*=2
        val bitmap=vault.read(file).use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample})} ?: error("Не удалось прочитать изображение")
        val orientation=runCatching{vault.read(file).buffered().use{android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1)}}.getOrDefault(1)
        val matrix=android.graphics.Matrix().apply{when(orientation){
            2->setScale(-1f,1f);3->setRotate(180f);4->setScale(1f,-1f)
            5->{setRotate(90f);postScale(-1f,1f)};6->setRotate(90f)
            7->{setRotate(-90f);postScale(-1f,1f)};8->setRotate(-90f)
        }}
        val upright=if(matrix.isIdentity)bitmap else Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,matrix,true)
        if(upright!==bitmap)bitmap.recycle()
        return upright
}
