package dev.aliva.app

import android.app.Instrumentation
import android.app.Activity
import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.Bundle
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File

/** Local regression suite by default. Explicit cloud=true uses a synthetic fixture only. */
class MvpInstrumentation:Instrumentation(){
    private var cloud=false
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);cloud=arguments?.getString("cloud")=="true";start()}
    override fun onStart(){
        val result=Bundle()
        if(cloud){
            try{runBlocking{liveCheck()};result.putString("stream","PASS: Android HTTPS, token check, two-page DeepInfra OCR, page text and source page, persistence, no automatic tasks\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL cloud: ${t.javaClass.simpleName}\n");finish(Activity.RESULT_CANCELED,result)}
            return
        }
        try{runBlocking{
            val c=targetContext;val store=c.app().store;store.load();check(store.ready.value)
            val file=File(c.cacheDir,"camera/test-document.jpg").apply{parentFile!!.mkdirs()}
            val bitmap=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888)
            file.outputStream().use{bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)};bitmap.recycle()
            val uri=FileProvider.getUriForFile(c,"${c.packageName}.files",file)
            val first=store.import(uri,"Test");val original=store.original(first).readBytes()
            check(store.import(uri,"Test").id==first.id){"duplicate must not create another document"}
            val other=store.import(uri,"Family Test");check(other.id!=first.id){"profiles must not share document records"}
            val reopened=Store(c);reopened.load();check(reopened.state.value.documents.any{it.id==first.id}){"document must survive reload"}
            val localRecognition=Recognition(c)
            val savedUrl=localRecognition.url;val savedToken=localRecognition.token
            try{
                localRecognition.configure(savedUrl,"")
                check(runCatching{localRecognition.recognize(first)}.isFailure){"recognition must require separate configuration"}
            }finally{localRecognition.configure(savedUrl,savedToken)}
            check(store.original(first).readBytes().contentEquals(original)){"recognition failure must preserve original"}
            val extraction=Extraction(title="Test report",date="2026-12-04",text="Repeat appointment",tasks=listOf(SuggestedTask("Repeat appointment",evidence="Repeat appointment")))
            store.saveExtraction(first.id,extraction)
            check(store.state.value.tasks.none{it.documentId==first.id}){"extraction must not silently add tasks"}
            val unreviewed=store.state.value.documents.first{it.id==first.id}
            check(unreviewed.displayName()=="Test report" && unreviewed.displayDate()=="2026-12-04")
            check(!unreviewed.reviewed && unreviewed.name==first.name){"draft metadata must not silently confirm extraction"}
            check(first.copy(name="cb5328a2-704b-424c-8430-c2f8d688238d.jpg").displayName()=="Фото документа")
            val legacy=json.decodeFromString<Task>("""{"id":"legacy","title":"Old task","due":1796630400000,"remind":true}""")
            check(!legacy.dateOnly && legacy.remind){"updating the app must preserve old scheduled times"}
            val dateOnlyTask=Task(title="No time",due=isoMillis("2026-12-18"),dateOnly=true)
            check(dateOnlyTask.whenText().contains("без времени") && !dateOnlyTask.whenText().contains("10:00"))
            store.saveTask(dateOnlyTask)
            val dateStore=Store(c);dateStore.load()
            check(dateStore.state.value.tasks.first{it.id==dateOnlyTask.id}.dateOnly)
            store.deleteTask(dateOnlyTask)
            val oldLibrary=json.decodeFromString<Library>("""{"documents":[],"tasks":[{"id":"old","title":"Old task","due":1796630400000,"remind":true}]}""")
            check(oldLibrary.groups.isEmpty() && oldLibrary.tasks.single().suggestionId==null && oldLibrary.tasks.single().remind)
            check(store.confirm(first.id,"Reviewed report","2026-12-04","Test","Заключение",emptyList())==0)
            val suggestion=extraction.tasks.single()
            val added=store.saveTask(Task(title=suggestion.title,person="Test",documentId=first.id,evidence=suggestion.evidence,suggestionId=suggestion.key()))
            val renamed=added.copy(title="Edited title")
            store.saveTask(renamed)
            val duplicate=store.saveTask(added.copy(id="duplicate-key"))
            check(duplicate.id==added.id && duplicate.title==renamed.title)
            check(store.state.value.taskForSuggestion(first.id,suggestion)?.id==added.id)
            val extra=first.copy(id="extra-document",filename="extra-test.jpg",hash="extra-hash",person="Test")
            store.original(extra).writeBytes(original);store.change{it.copy(documents=it.documents+extra)}
            store.saveGroup(null,"Test examination","Test","2026-12-04",setOf(first.id,extra.id))
            val group=store.state.value.documents.first{it.id==first.id}.groupId!!
            val grouped=Store(c);grouped.load();check(grouped.state.value.documents.count{it.groupId==group}==2)
            check(runCatching{store.saveGroup(group,"Bad group","Test","",setOf(first.id,other.id))}.isFailure)
            val moved=store.saveTask(renamed.copy(documentId=extra.id))
            check(moved.suggestionId==null && moved.evidence.isEmpty())
            val detached=store.saveTask(moved.copy(documentId=null))
            check(detached.documentId==null && detached.suggestionId==null)
            store.deleteTask(detached)
            store.ungroup(first.id)
            check(store.state.value.groups.any{it.id==group} && store.original(first).readBytes().contentEquals(original))
            store.deleteDocument(extra)
            check(store.state.value.groups.none{it.id==group} && store.original(first).exists())
            val task=Task(title="Repeat appointment",person="Test",documentId=first.id,evidence="Repeat appointment")
            store.confirm(first.id,"Reviewed report","2026-12-04","Test","Заключение",listOf(task))
            store.confirm(first.id,"Reviewed report","2026-12-04","Test","Заключение",listOf(task.copy(id="other-id")))
            check(store.state.value.tasks.count{it.documentId==first.id}==1){"confirmation must be idempotent"}
            store.saveTask(task.copy(title="Legacy renamed"))
            check(store.state.value.taskForSuggestion(first.id,suggestion)?.id==task.id){"legacy source identity must survive renaming"}
            val alarm=task.copy(due=System.currentTimeMillis()+2500,remind=true)
            store.saveTask(alarm)
            withTimeout(18000){while(c.getSystemService(NotificationManager::class.java).activeNotifications.none{it.tag==alarm.id} || store.state.value.tasks.first{it.id==alarm.id}.notifiedAt==null)delay(250)}
            check(store.state.value.tasks.first{it.id==alarm.id}.notifiedAt!=null){"delivery must be persisted"}
            store.saveTask(alarm.copy(done=true));withTimeout(5000){while(c.getSystemService(NotificationManager::class.java).activeNotifications.any{it.tag==alarm.id})delay(100)}
            store.deleteDocument(first);check(!store.original(first).exists());check(store.state.value.tasks.first{it.id==task.id}.documentId==null)
            store.deleteTask(task);store.deleteDocument(other);file.delete()
            // A capture session is one durable document, including imported PDF pages.
            val draft=store.createDraft()
            val photo=File(c.cacheDir,"camera/multipage.jpg")
            fun photoBytes(color:Int){val b=Bitmap.createBitmap(32,48,Bitmap.Config.ARGB_8888);b.eraseColor(color);photo.outputStream().use{b.compress(Bitmap.CompressFormat.JPEG,90,it)};b.recycle()}
            fun photoUri()=FileProvider.getUriForFile(c,"${c.packageName}.files",photo)
            photoBytes(android.graphics.Color.RED);store.addPages(draft.id,photoUri())
            photoBytes(android.graphics.Color.BLUE);store.addPages(draft.id,photoUri())
            fun doc()=store.state.value.documents.first{it.id==draft.id}
            check(doc().pages.size==2 && doc().draft)
            check(runCatching{store.addPages(draft.id,photoUri())}.isFailure){"duplicate input must not create another page"}
            val fresh=Store(c);fresh.load();check(fresh.state.value.documents.first{it.id==draft.id}.pages.size==2)
            val secondId=doc().pages[1].id;store.movePage(draft.id,secondId,-1);check(doc().pages[0].id==secondId)
            val oldFile=File(c.filesDir,"documents/${doc().pages[0].filename}")
            photoBytes(android.graphics.Color.GREEN);store.addPages(draft.id,photoUri(),secondId);check(!oldFile.exists())
            check(Recognition(c).pageImage(doc(),doc().pages[0]).startsWith("data:image/jpeg;base64,"))
            val pdfFile=File(c.cacheDir,"camera/two-pages.pdf")
            val pdf=android.graphics.pdf.PdfDocument()
            try{
                repeat(2){i->val page=pdf.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300,400,i+1).create());page.canvas.drawText("Synthetic page ${i+1}",20f,50f,android.graphics.Paint().apply{textSize=18f});pdf.finishPage(page)}
                pdfFile.outputStream().use{pdf.writeTo(it)}
            }finally{pdf.close()}
            store.addPages(draft.id,FileProvider.getUriForFile(c,"${c.packageName}.files",pdfFile))
            check(doc().pages.size==4 && doc().pages[2].pdfIndex==0 && doc().pages[3].pdfIndex==1)
            val pdfSource=File(c.filesDir,"documents/${doc().pages[2].filename}")
            store.removePage(draft.id,doc().pages[2].id);check(pdfSource.exists())
            store.finishDraft(draft.id,"Test");check(!doc().draft && doc().person=="Test")
            val rev=doc().revision
            val e=Extraction(title="Combined report",text="One\nTwo",pages=listOf(PageText(1,"One"),PageText(2,"Two")),tasks=listOf(SuggestedTask("Follow up",evidence="Two",sourcePage=2)))
            store.saveExtraction(draft.id,e,rev)
            val linked=store.saveTask(Task(title="Renamed task",person="Test",documentId=draft.id,evidence="Two",suggestionId=e.tasks[0].key()))
            store.movePage(draft.id,doc().pages.last().id,-1);check(doc().stale())
            check(runCatching{store.saveExtraction(draft.id,e,rev)}.isFailure){"stale OCR must not overwrite revised pages"}
            store.saveExtraction(draft.id,e.copy(tasks=listOf(e.tasks[0].copy(title="Updated wording",sourcePage=1))),doc().revision)
            val updated=doc().extraction!!.tasks.single();check(updated.key()==e.tasks[0].key())
            check(store.state.value.taskForSuggestion(draft.id,updated)?.id==linked.id){"recognizing again must preserve task identity"}
            val partial=e.copy(pages=listOf(PageText(1,"One"),PageText(2,"[неразборчиво]","unreadable")))
            store.saveExtraction(draft.id,partial,doc().revision);check(doc().extraction!!.pages.any{it.status=="unreadable"})
            val files=doc().pages.map{File(c.filesDir,"documents/${it.filename}")}
            store.deleteDocument(doc());check(files.none{it.exists()});check(store.state.value.tasks.first{it.id==linked.id}.documentId==null);store.deleteTask(linked)
            val empty=store.createDraft();check(runCatching{store.finishDraft(empty.id,"Test")}.isFailure);store.deleteDocument(empty)
            photo.delete();pdfFile.delete()
            val account=LocalAccount(c)
            if(!account.exists)account.create("test-user","test-password-123")
            check(account.verify("test-user","test-password-123"));check(!account.verify("test-user","wrong-password"))
            check(!validDate("2026-02-30"));check(validDate("2026-12-04"));check(isoMillis("not a date")==null)
            result.putString("stream","PASS: multipage drafts, reload, ordering, replacement, PDF pages, stale OCR rejection, rerecognition task identity, partial results, import, legacy migration, suggestion identity and deduplication, editable source binding, persisted examination groups, profile separation, offline recognition failure, confirmation, real alarm delivery, completion, deletion, local password, date validation\n")
        };finish(Activity.RESULT_OK,result)}catch(t:Throwable){result.putString("stream","FAIL: ${t.javaClass.simpleName}: ${t.message}\n${t.stackTraceToString()}");finish(Activity.RESULT_CANCELED,result)}
    }
    private suspend fun liveCheck(){
        val c=targetContext;val store=c.app().store;store.load()
        val credentials=File(c.cacheDir,"cloud-test-connection.json")
        val config=org.json.JSONObject(credentials.readText());credentials.delete()
        val recognition=Recognition(c);val previousUrl=recognition.url;val previousToken=recognition.token
        val file=File(c.cacheDir,"camera/cloud-test.jpg").apply{parentFile!!.mkdirs()}
        var doc:Document?=null
        try{
            recognition.configure(config.getString("url"),"invalid-test-token")
            check(runCatching{recognition.checkConnection()}.isFailure)
            recognition.configure(config.getString("url"),config.getString("token"));recognition.checkConnection()
            val draft=store.createDraft();doc=draft
            val lines=listOf(
                listOf("SYNTHETIC TEST DOCUMENT - PAGE 1 OF 2", "Patient: TEST PERSON", "Date: 2026-12-04", "Blood test", "Glucose: 5.2 mmol/L"),
                listOf("SYNTHETIC TEST DOCUMENT - PAGE 2 OF 2", "Date: 2026-12-04", "Doctor recommendation:", "Repeat appointment on 2026-12-18.")
            )
            for(page in lines){
                val bitmap=Bitmap.createBitmap(1200,1600,Bitmap.Config.ARGB_8888);val canvas=android.graphics.Canvas(bitmap);canvas.drawColor(android.graphics.Color.WHITE)
                val paint=android.graphics.Paint().apply{color=android.graphics.Color.BLACK;textSize=34f;isAntiAlias=true}
                page.forEachIndexed{i,line->canvas.drawText(line,50f,100f+i*100f,paint)}
                file.outputStream().use{bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)};bitmap.recycle()
                store.addPages(draft.id,FileProvider.getUriForFile(c,"${c.packageName}.files",file))
            }
            store.finishDraft(draft.id,"Cloud Test")
            val imported=store.state.value.documents.first{it.id==draft.id}
            val extraction=recognition.recognize(imported)
            check(extraction.date=="2026-12-04" && (extraction.text.contains("5.2") || extraction.text.contains("5,2")))
            check(extraction.pages.size==2 && extraction.pages.all{it.status=="ok"})
            check(extraction.tasks.any{it.date=="2026-12-18" && it.sourcePage==2})
            store.saveExtraction(imported.id,extraction,imported.revision)
            val reopened=Store(c);reopened.load()
            check(reopened.state.value.documents.first{it.id==imported.id}.extraction!!.pages.size==2)
            check(reopened.state.value.tasks.none{it.documentId==imported.id})
        }finally{doc?.let{store.deleteDocument(it)};file.delete();recognition.configure(previousUrl,previousToken)}
    }
}
