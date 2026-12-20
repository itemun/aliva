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
    private var dense=false
    private var cloud=false
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);dense=arguments?.getString("dense")=="true";cloud=arguments?.getString("cloud")=="true";start()}
    override fun onStart(){
        val result=Bundle()
        if(cloud && dense){
            try{runBlocking{denseCheck()};result.putString("stream","PASS: 6 dense pages, 153 rows, 6 tasks on correct pages, saved locally\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL dense: ${t.javaClass.simpleName} at ${t.stackTrace.firstOrNull()}\n");finish(Activity.RESULT_CANCELED,result)}
            return
        }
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
            check(first.pages.isEmpty() && store.pageCount(first)==1){"legacy photos must show one page without migration"}
            check(store.pageCount(Document(name="Empty draft",filename="",mime="image/jpeg",hash="",draft=true))==0)
            val abandoned=store.createDraft()
            check(!abandoned.hasDraftContent())
            store.updateDraftMetadata(abandoned.id,"Я","   ")
            check(store.discardEmptyDraft(abandoned.id))
            check(store.discardEmptyDraft(abandoned.id)){"cancel must be idempotent"}
            val afterCancel=Store(c);afterCancel.load()
            check(afterCancel.state.value.documents.none{it.id==abandoned.id}){"empty draft must not return after reload"}
            val namedDraft=store.createDraft()
            store.updateDraftMetadata(namedDraft.id,"Я","Test draft title")
            check(!store.discardEmptyDraft(namedDraft.id)){"typed metadata must survive cancellation of a file picker"}
            val namedReload=Store(c);namedReload.load()
            check(namedReload.state.value.documents.first{it.id==namedDraft.id}.name=="Test draft title")
            store.deleteDocument(namedDraft)
            val ownerDraft=store.createDraft()
            store.updateDraftMetadata(ownerDraft.id,"Family Test",ownerDraft.name)
            check(!store.discardEmptyDraft(ownerDraft.id)){"selected owner is user input"}
            store.deleteDocument(ownerDraft)
            val pageDraft=store.createDraft()
            check(!pageDraft.hasDraftContent()) // Stale UI snapshot before the import completes.
            store.addPages(pageDraft.id,uri)
            check(!store.discardEmptyDraft(pageDraft.id)){"a newly imported page must not be discarded by stale UI"}
            val draftFile=store.original(store.state.value.documents.first{it.id==pageDraft.id})
            check(draftFile.exists())
            store.deleteDocument(pageDraft)
            check(!draftFile.exists()){"explicit discard must remove the draft's private files"}
            check(!store.discardEmptyDraft(first.id)){"saved documents must not be removed"}
            check(store.original(first).readBytes().contentEquals(original))
            check(listOf(1,2,5,11,21,22).map(::pageCountLabel)==listOf("1 страница","2 страницы","5 страниц","11 страниц","21 страница","22 страницы"))
            val timezone=java.time.ZoneId.of("Europe/Moscow")
            val selectedDay=java.time.LocalDate.of(2026,12,7)
            val undated=Task(title="Undated")
            val completedUndated=Task(title="Completed undated",done=true)
            val sameDay=Task(title="At local midnight",due=java.time.Instant.parse("2026-12-06T21:30:00Z").toEpochMilli())
            val otherDay=Task(title="Another day",due=java.time.Instant.parse("2026-12-08T09:00:00Z").toEpochMilli())
            val calendarTasks=listOf(completedUndated,otherDay,undated,sameDay)
            val selectedSections=calendarTaskSections(calendarTasks,selectedDay,timezone)
            check(selectedSections.dated==listOf(sameDay))
            check(selectedSections.undated==listOf(undated,completedUndated)){"undated tasks stay visible for any selected day"}
            check(calendarTaskSections(calendarTasks,selectedDay.plusDays(3),timezone).let{it.dated.isEmpty() && it.undated==selectedSections.undated})
            check(calendarTaskSections(calendarTasks,null,timezone).let{it.dated==listOf(sameDay,otherDay) && (it.dated+it.undated).map{t->t.id}.distinct().size==4})
            val scheduled=undated.copy(due=sameDay.due)
            check(calendarTaskSections(listOf(scheduled),selectedDay,timezone).let{it.dated==listOf(scheduled) && it.undated.isEmpty()})

            val other=store.import(uri,"Family Test");check(other.id!=first.id){"profiles must not share document records"}
            val reopened=Store(c);reopened.load();check(reopened.state.value.documents.any{it.id==first.id}){"document must survive reload"}
            val localRecognition=Recognition(c)
            val savedUrl=localRecognition.url;val savedToken=localRecognition.token
            val prefs=c.getSharedPreferences("aliva-recognition",0)
            try{
                localRecognition.configure(Recognition.OLD_URL,"synthetic-code")
                prefs.edit().remove("ruDefault").commit()
                check(Recognition(c).url==Recognition.DEFAULT_URL && localRecognition.token=="synthetic-code")
                localRecognition.configure("https://example.test","synthetic-code")
                prefs.edit().remove("ruDefault").commit()
                check(Recognition(c).url=="https://example.test")
                localRecognition.configure(savedUrl,"")
                check(runCatching{localRecognition.recognizePage(first,store.pages(first).first(),java.util.UUID.randomUUID().toString())}.isFailure){"recognition must require separate configuration"}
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
            Reminders.schedule(c,store.state.value.tasks.first{it.id==alarm.id});delay(200)
            check(c.getSystemService(NotificationManager::class.java).activeNotifications.any{it.tag==alarm.id}){"resuming app must preserve delivered notifications"}
            check(reminderLabel(alarm,false,true).contains("запрещены"))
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
            val legacyPdf=store.import(FileProvider.getUriForFile(c,"${c.packageName}.files",pdfFile),"Legacy PDF Test")
            check(legacyPdf.pages.isEmpty() && store.pageCount(legacyPdf)==2 && store.pages(legacyPdf).size==2){"legacy PDF must count actual pages"}
            store.deleteDocument(legacyPdf)
            store.addPages(draft.id,FileProvider.getUriForFile(c,"${c.packageName}.files",pdfFile))
            check(doc().pages.size==4 && store.pageCount(doc())==4 && doc().pages[2].pdfIndex==0 && doc().pages[3].pdfIndex==1)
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
            // Confirmed metadata must survive a fresh extraction, including changed model proposals.
            store.confirm(draft.id,"My own title","2025-01-03","Test","УЗИ",emptyList())
            store.saveExtraction(draft.id,partial.copy(title="Model title",date="2026-12-01",category="Other"),doc().revision)
            check(doc().displayName()=="My own title" && doc().displayDate()=="2025-01-03" && doc().category=="УЗИ" && doc().metadataConfirmed && !doc().reviewed)
            store.beginOcr(draft.id,"new-job")
            check(runCatching{store.saveExtraction(draft.id,e,doc().revision,"old-job")}.isFailure)
            store.setOcrState(draft.id,"old-job","failed","stale error")
            check(doc().ocrState=="queued")
            store.setOcrState(draft.id,"new-job","failed","Synthetic interrupted job")
            val resultDoc=store.createDraft();store.addPages(resultDoc.id,photoUri());store.finishDraft(resultDoc.id,"Test","Result")
            val ownerTask=store.saveTask(Task(title="Owner change test",person="Test"))
            store.linkResult(resultDoc.id,ownerTask.id,false)
            store.saveTask(ownerTask.copy(person="Family Test"))
            check(store.state.value.documents.first{it.id==resultDoc.id}.resultForTaskId==null){"changing task owner must detach another person's result"}
            store.deleteTask(ownerTask)
            store.linkResult(resultDoc.id,linked.id,true)
            check(store.state.value.tasks.first{it.id==linked.id}.done)
            store.saveGroup(null,"Backup group","Test","2025-01-03",setOf(draft.id,resultDoc.id))
            val backupFile=File(c.cacheDir,"camera/test-backup.zip")
            val backupUri=FileProvider.getUriForFile(c,"${c.packageName}.files",backupFile)
            Backups.export(c,backupUri)
            val prepared=Backups.prepare(c,backupUri)
            val before=store.state.value
            val savedPages=doc().pages.map{it.id to it.pdfIndex}
            check(Backups.counts(before,prepared.library).documents==0)
            val malicious=File(c.cacheDir,"camera/invalid-backup.zip")
            java.util.zip.ZipOutputStream(malicious.outputStream()).use{z->z.putNextEntry(java.util.zip.ZipEntry("../library.json"));z.write("{}".toByteArray());z.closeEntry()}
            check(runCatching{Backups.prepare(c,FileProvider.getUriForFile(c,"${c.packageName}.files",malicious))}.isFailure)
            val broken=File(c.cacheDir,"camera/broken-backup.zip")
            java.util.zip.ZipInputStream(backupFile.inputStream()).use{input->java.util.zip.ZipOutputStream(broken.outputStream()).use{out->while(true){val entry=input.nextEntry ?: break;out.putNextEntry(java.util.zip.ZipEntry(entry.name));if(entry.name=="library.json")out.write("{}".toByteArray())else input.copyTo(out);out.closeEntry()}}}
            check(runCatching{Backups.prepare(c,FileProvider.getUriForFile(c,"${c.packageName}.files",broken))}.isFailure)
            check(store.state.value==before){"invalid archives must leave the library intact"}
            store.deleteDocument(doc());store.deleteDocument(resultDoc);store.deleteTask(linked)
            val restored=Backups.restore(c,prepared)
            check(restored.documents==2 && restored.tasks==1 && restored.groups==1)
            check(doc().pages.map{it.id to it.pdfIndex}==savedPages && doc().pages.all{File(c.filesDir,"documents/${it.filename}").exists()})
            check(store.state.value.documents.first{it.id==resultDoc.id}.resultForTaskId==linked.id)
            check(store.state.value.tasks.first{it.id==linked.id}.done)
            store.confirm(draft.id,"Newer title","2025-01-03","Test","УЗИ",emptyList())
            val again=Backups.restore(c,prepared)
            check(again.documents==0 && again.tasks==0 && doc().name=="Newer title"){"restore must be additive and idempotent"}
            prepared.close();backupFile.delete();broken.delete();malicious.delete()
            store.deleteDocument(store.state.value.documents.first{it.id==resultDoc.id})
            resumeCheck()
            // The durable worker schedules a retry on network errors. Stop it explicitly.
            val rc=Recognition(c);val previousAddress=rc.url;val previousCode=rc.token
            try{
                rc.configure("https://127.0.0.1:1","synthetic-test")
                RecognitionWork.enqueue(c,doc())
                withTimeout(25000){while(!doc().ocrError.contains("автоматически"))delay(100)}
                check(doc().ocrState=="queued")
                RecognitionWork.cancel(c,doc())
                check(doc().ocrState=="failed" && doc().ocrError.isNotBlank())
                val freshWorkerState=Store(c);freshWorkerState.load();check(freshWorkerState.state.value.documents.first{it.id==draft.id}.ocrState=="failed")
                store.beginOcr(draft.id,java.util.UUID.randomUUID().toString());RecognitionWork.recover(c)
                check(doc().ocrState=="failed"){"orphaned queue state must recover"}
            }finally{RecognitionWork.cancel(c,doc());rc.configure(previousAddress,previousCode)}
            val files=doc().pages.map{File(c.filesDir,"documents/${it.filename}")}
            store.deleteDocument(doc());check(files.none{it.exists()});check(store.state.value.tasks.first{it.id==linked.id}.documentId==null);store.deleteTask(linked)
            val empty=store.createDraft();check(runCatching{store.finishDraft(empty.id,"Test")}.isFailure);store.deleteDocument(empty)
            photo.delete();pdfFile.delete()
            val account=LocalAccount(c)
            if(!account.exists)account.create("test-user","test-password-123")
            check(account.verify("test-user","test-password-123"));check(!account.verify("test-user","wrong-password"))
            check(!validDate("2026-02-30"));check(validDate("2026-12-04"));check(isoMillis("not a date")==null)
            result.putString("stream","PASS: 6-page interruption/reload, retry and cancellation, late response rejection, legacy photo/PDF page counts, calendar undated sections and date assignment, backup roundtrip/integrity/traversal rejection/idempotence, durable OCR failure and recovery, preserved confirmed metadata, result-task linking, retained delivered notifications, multipage drafts, reload, ordering, replacement, PDF pages, stale OCR rejection, rerecognition task identity, partial results, import, legacy migration, suggestion identity and deduplication, editable source binding, persisted examination groups, profile separation, offline recognition failure, confirmation, real alarm delivery, completion, deletion, local password, date validation\n")
        };finish(Activity.RESULT_OK,result)}catch(t:Throwable){result.putString("stream","FAIL: ${t.javaClass.simpleName}: ${t.message}\n${t.stackTraceToString()}");finish(Activity.RESULT_CANCELED,result)}
    }
    private suspend fun resumeCheck(){
        val c=targetContext
        val owner=c.app().store
        val draft=owner.createDraft()
        val src=File(c.cacheDir,"camera/resume.jpg").apply{parentFile!!.mkdirs()}
        try{
            repeat(6){i->
                val bitmap=Bitmap.createBitmap(32,48,Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.rgb(i*40,35,80))
                src.outputStream().use{bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)}
                bitmap.recycle()
                owner.addPages(draft.id,FileProvider.getUriForFile(c,"${c.packageName}.files",src))
            }
            owner.finishDraft(draft.id,"Synthetic")
            var db=owner
            fun doc()=db.state.value.documents.first{it.id==draft.id}
            val pages=doc().pages
            val calls=mutableListOf<Int>()
            var job="first"
            var pending=""
            suspend fun step(index:Int){
                processPage(db,doc(),job,index,{page,key->
                    val n=pages.indexOf(page)+1
                    calls+=n
                    if(n==4 && job=="first"){pending=key;throw java.io.IOException()}
                    if(n==4)check(key==pending){"changed key after interruption"}
                    val text="Sample $n follow-up"
                    Extraction(title="T$n",date=if(n==6)"2026-01-02" else "2026-01-01",
                        pages=listOf(PageText(1,text,if(n==3)"partial" else "ok")),
                        tasks=if(n>=5)listOf(SuggestedTask("Visit",evidence="follow-up",sourcePage=1)) else emptyList())
                },{if(index==1 && job=="first")throw CancellationException("after checkpoint")})
            }
            db.beginOcr(draft.id,job)
            step(0)
            check(runCatching{step(1)}.exceptionOrNull() is CancellationException)
            step(1);step(2)
            check(runCatching{step(3)}.exceptionOrNull() is java.io.IOException)
            db.setOcrState(draft.id,job,"failed","test")
            db=Store(c);db.load()
            check(doc().ocr!!.done.size==3 && doc().extraction==null)
            job="second"
            db.beginOcr(draft.id,job)
            for(i in 3..5)step(i)
            val e=doc().extraction!!
            check(calls==listOf(1,2,3,4,4,5,6) && doc().ocr==null)
            check(e.title=="T1" && e.date==null && e.pages.map{it.page}==(1..6).toList())
            check(e.tasks.single().sourcePage==5 && e.pages[2].status=="partial" && e.text.contains("Страница 6"))
            db.beginOcr(draft.id,"old")
            val outdated=doc().ocr!!
            db.movePage(draft.id,pages.first().id,1)
            check(doc().ocr==null && !doc().ocrBusy())
            check(runCatching{db.checkpoint(draft.id,"old",outdated,Extraction(pages=listOf(PageText(1,"Late"))))}.isFailure)
            check(doc().extraction==e && doc().stale())
        }finally{owner.load();owner.deleteDocument(draft);src.delete()}
    }

    /** Opt-in only. Install the six synthetic benchmark JPEGs in the test cache. */
    private suspend fun denseCheck(){
        val c=targetContext
        val store=c.app().store
        store.load()
        val credentials=File(c.cacheDir,"cloud-test-connection.json")
        val config=org.json.JSONObject(credentials.readText())
        credentials.delete()
        val rc=Recognition(c)
        val oldUrl=rc.url
        val oldCode=rc.token
        val doc=store.createDraft()
        fun current()=store.state.value.documents.first{it.id==doc.id}
        try{
            rc.configure(Recognition.DEFAULT_URL,config.getString("token"))
            rc.checkConnection()
            for(i in 1..6){
                val file=File(c.cacheDir,"camera/doc-0$i.jpg")
                store.addPages(doc.id,FileProvider.getUriForFile(c,"${c.packageName}.files",file))
                file.delete()
            }
            store.finishDraft(doc.id,"Synthetic")
            RecognitionWork.enqueue(c,current())
            withTimeout(900_000){
                var last=""
                while(current().ocrBusy()){
                    val state=current()
                    val label="${state.ocrState}:${state.ocr?.done?.size}"
                    if(label!=last){last=label;File(c.cacheDir,"dense-progress").writeText(label)}
                    delay(200)
                }
            }
            val result=checkNotNull(current().extraction)
            check(result.pages.size==6 && result.date==null && current().ocr==null)
            var rows=0
            result.pages.forEach{p->
                val i=p.page
                val flat=p.text.replace(Regex("[\\s|:]+")," ")
                check(flat.contains("END-ALIVA-0$i"))
                for(k in 1..(24+i%4)){
                    val marker=String.format(java.util.Locale.US,"Тестовый показатель %02d-%02d %.2f",i,k,i*10+k/10.0).replace('.',',')
                    if(flat.contains("$marker "))rows++
                }
                check(result.tasks.any{it.sourcePage==i && it.date=="2027-01-${10+i}"})
            }
            check(rows==153 && store.state.value.tasks.none{it.documentId==doc.id})
            val fresh=Store(c);fresh.load()
            check(fresh.state.value.documents.first{it.id==doc.id}.extraction==result)
        }finally{
            rc.configure(oldUrl,oldCode)
            RecognitionWork.cancel(c,current())
            store.deleteDocument(doc)
        }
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
            RecognitionWork.enqueue(c,imported)
            withTimeout(540000){while(store.state.value.documents.first{it.id==imported.id}.ocrBusy())delay(250)}
            val completed=store.state.value.documents.first{it.id==imported.id}
            check(completed.ocrState.isEmpty())
            val extraction=completed.extraction ?: error("Worker did not save extraction")
            check(extraction.date=="2026-12-04" && (extraction.text.contains("5.2") || extraction.text.contains("5,2")))
            check(extraction.pages.size==2 && extraction.pages.all{it.status=="ok"})
            check(extraction.tasks.any{it.date=="2026-12-18" && it.sourcePage==2})
            store.saveExtraction(imported.id,extraction,imported.revision)
            val reopened=Store(c);reopened.load()
            check(reopened.state.value.documents.first{it.id==imported.id}.extraction!!.pages.size==2)
            check(reopened.state.value.tasks.none{it.documentId==imported.id})
        }finally{doc?.let{RecognitionWork.cancel(c,it);store.deleteDocument(it)};file.delete();recognition.configure(previousUrl,previousToken)}
    }
}
