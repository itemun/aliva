package dev.aliva.app

import android.app.Instrumentation
import android.app.Activity
import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.Bundle
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/** Local regression suite by default. Explicit cloud=true uses a synthetic fixture only. */
class MvpInstrumentation:Instrumentation(){
    private val secret="synthetic-backup-2026"
    private var expected:String?=null
    private var transfer=false
    private var dense=false
    private var sparse=false
    private var cloud=false
    private var formats=false
    private var readingDemo=false
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);formats=arguments?.getString("formats")=="true";readingDemo=arguments?.getString("readingDemo")=="true";transfer=arguments?.getString("transfer")=="true";expected=arguments?.getString("migration");sparse=arguments?.getString("sparse")=="true";dense=arguments?.getString("dense")=="true";cloud=arguments?.getString("cloud")=="true";start()}
    override fun onStart(){
        val result=Bundle()
        if(formats){
            try{runBlocking{targetContext.app().store.load();formatChecks(targetContext,true)}
                result.putString("stream","PASS DOCX, XLSX, mixed PDF, HEIC, encrypted backup\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL "+t.stackTraceToString());finish(Activity.RESULT_CANCELED,result)}
            return
        }
        if(readingDemo){
            try{runBlocking{seedReadingDemo()};result.putString("stream","PASS: synthetic comparison ready\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL: ${t.javaClass.simpleName}\n");finish(Activity.RESULT_CANCELED,result)}
            return
        }
        if(transfer){
            try{runBlocking{transferCheck()};result.putString("stream","PASS: restored synthetic 500/50/50 on another device with a new vault key\\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL transfer: ${t.stackTraceToString()}");finish(Activity.RESULT_CANCELED,result)}
            return
        }
        expected?.let{digest->
            try{runBlocking{verifyUpgrade(digest)};result.putString("stream","PASS: 0.1.12 upgrade, exact library hash, 500 documents, 50 tasks, 50 groups, all originals, repeated open\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL upgrade: ${t.stackTraceToString()}");finish(Activity.RESULT_CANCELED,result)}
            return
        }
        if(cloud && dense){
            try{runBlocking{denseCheck()};result.putString("stream","PASS: 6 dense pages, 153 rows, 6 tasks on correct pages, saved locally\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL dense: ${t.javaClass.simpleName} at ${t.stackTrace.firstOrNull()}\n");finish(Activity.RESULT_CANCELED,result)}
            return
        }
        if(cloud){
            try{runBlocking{liveCheck()};result.putString("stream",if(sparse)"PASS: selected 7/13, two batches, original page numbers and persisted recommendation on 13\n" else "PASS: Android HTTPS, token check, two-page DeepInfra OCR, page text and source page, persistence, no automatic tasks\n");finish(Activity.RESULT_OK,result)}
            catch(t:Throwable){result.putString("stream","FAIL cloud: ${t.javaClass.simpleName}\n");finish(Activity.RESULT_CANCELED,result)}
            return
        }
        try{runBlocking{
            val c=targetContext;val store=c.app().store;store.load();check(store.ready.value)
            formatChecks(c)
            progressChecks()
            migrationCheck()
            val file=File(c.cacheDir,"camera/test-document.jpg").apply{parentFile!!.mkdirs()}
            val bitmap=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888)
            file.outputStream().use{bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)};bitmap.recycle()
            val uri=FileProvider.getUriForFile(c,"${c.packageName}.files",file)
            val first=store.import(uri,"Test");val original=store.vault.read(store.original(first)).use{it.readBytes()}
            check(original.contentEquals(file.readBytes()) && !store.original(first).readBytes().contentEquals(original))
            check(c.contentResolver.openInputStream(OriginalProvider.share(c,first))!!.use{it.readBytes()}.contentEquals(original))
            check(store.import(uri,"Test").id==first.id){"duplicate must not create another document"}
            check(first.pages.isEmpty() && store.pageCount(first)==1){"legacy photos must show one page without migration"}
            check(store.pageCount(Document(name="Empty draft",filename="",mime="image/jpeg",hash="",draft=true))==0)
            val inherited=store.createDraft("Family Test")
            check(inherited.person=="Family Test" && store.discardEmptyDraft(inherited.id))
            readingChecks(store,first)
            release112Checks(store,first)
            release111Checks(store,first)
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
            val conflict=runCatching{store.addPages(pageDraft.id,uri)}.exceptionOrNull()
            check(conflict is DuplicateOriginal && conflict.existing.id==first.id)
            check(store.state.value.documents.first{it.id==pageDraft.id}.pages.isEmpty())
            store.addPages(pageDraft.id,uri,approvedDuplicate=conflict.digest)
            check(!store.discardEmptyDraft(pageDraft.id)){"a newly imported page must not be discarded by stale UI"}
            val draftFile=store.original(store.state.value.documents.first{it.id==pageDraft.id})
            check(draftFile.exists())
            store.deleteDocument(pageDraft)
            check(!draftFile.exists()){"explicit discard must remove the draft's private files"}
            check(!store.discardEmptyDraft(first.id)){"saved documents must not be removed"}
            check(store.vault.read(store.original(first)).use{it.readBytes()}.contentEquals(original))
            check(listOf(1,2,5,11,21,22).map(::pageCountLabel)==listOf("1 страница","2 страницы","5 страниц","11 страниц","21 страница","22 страницы"))
            val timezone=java.time.ZoneId.of("Europe/Moscow")
            val selectedDay=java.time.LocalDate.of(2026,12,7)
            val undated=Task(title="Undated")
            val completedUndated=Task(title="Completed undated",done=true)
            val sameDay=Task(title="At local midnight",due=java.time.Instant.parse("2026-12-06T21:30:00Z").toEpochMilli())
            val otherDay=Task(title="Another day",due=java.time.Instant.parse("2026-12-08T09:00:00Z").toEpochMilli())
            val calendarTasks=listOf(completedUndated,otherDay,undated,sameDay)
            val jan=otherDay.copy(id="jan",due=java.time.Instant.parse("2026-12-31T21:30:00Z").toEpochMilli())
            val january=calendarTaskSections(calendarTasks+jan,null,timezone,java.time.YearMonth.of(2027,1))
            check(january.dated==listOf(jan) && january.undated==listOf(undated,completedUndated))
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
                check(runCatching{localRecognition.checkConnection("http://invalid.test","different-code")}.isFailure)
                check(runCatching{localRecognition.checkConnection("https://invalid.test","")}.isFailure)
                check(Recognition(c).let{it.url=="https://example.test" && it.token=="synthetic-code"})
                localRecognition.configure(savedUrl,"")
                check(runCatching{localRecognition.recognizePage(first,store.pages(first).first(),java.util.UUID.randomUUID().toString())}.isFailure){"recognition must require separate configuration"}
            }finally{localRecognition.configure(savedUrl,savedToken)}
            check(store.vault.read(store.original(first)).use{it.readBytes()}.contentEquals(original)){"recognition failure must preserve original"}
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
            store.vault.write(store.original(extra)){it.write(original)};store.change{it.copy(documents=it.documents+extra)}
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
            check(store.state.value.groups.any{it.id==group} && store.vault.read(store.original(first)).use{it.readBytes()}.contentEquals(original))
            store.deleteDocument(extra)
            check(store.state.value.groups.none{it.id==group} && store.original(first).exists())
            val task=Task(title="Repeat appointment",person="Test",documentId=first.id,evidence="Repeat appointment")
            store.confirm(first.id,"Reviewed report","2026-12-04","Test","Заключение",listOf(task))
            store.confirm(first.id,"Reviewed report","2026-12-04","Test","Заключение",listOf(task.copy(id="other-id")))
            check(store.state.value.tasks.count{it.documentId==first.id}==1){"confirmation must be idempotent"}
            store.saveTask(task.copy(title="Legacy renamed"))
            check(store.state.value.taskForSuggestion(first.id,suggestion)?.id==task.id){"legacy source identity must survive renaming"}
            val alarm=task.copy(due=System.currentTimeMillis()+63000,remind=true,leads=listOf(1))
            store.saveTask(alarm)
            withTimeout(18000){while(c.getSystemService(NotificationManager::class.java).activeNotifications.none{it.tag==alarm.id} || store.state.value.tasks.first{it.id==alarm.id}.notifiedAt==null)delay(250)}
            check(store.state.value.tasks.first{it.id==alarm.id}.notifiedAt!=null){"delivery must be persisted"}
            check(System.currentTimeMillis()<alarm.due!! && store.state.value.tasks.first{it.id==alarm.id}.delivered==listOf(1))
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
            val oldFile=store.vault.original(doc().pages[0].filename)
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
            val pdfSource=store.vault.original(doc().pages[2].filename)
            check(doc().pages[2].sharesPdf(doc().pages))
            store.removePage(draft.id,doc().pages[2].id);check(pdfSource.exists())
            check(doc().pages.none{it.sharesPdf(doc().pages)})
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
            photoBytes(android.graphics.Color.MAGENTA)
            val resultDoc=store.createDraft();store.addPages(resultDoc.id,photoUri());store.finishDraft(resultDoc.id,"Test","Result")
            val ownerTask=store.saveTask(Task(title="Owner change test",person="Test"))
            store.linkResult(resultDoc.id,ownerTask.id,false)
            store.saveTask(ownerTask.copy(person="Family Test"))
            check(store.state.value.documents.first{it.id==resultDoc.id}.resultForTaskId==null){"changing task owner must detach another person's result"}
            store.deleteTask(ownerTask)
            store.linkResult(resultDoc.id,linked.id,true)
            check(store.state.value.tasks.first{it.id==linked.id}.done)
            store.saveGroup(null,"Backup group","Test","2025-01-03",setOf(draft.id,resultDoc.id))
            store.correctText(doc().id,doc().revision,doc().pages[1].id,"[неразборчиво]","Backup correction")
            val backupFile=File(c.cacheDir,"camera/test-backup.zip")
            val backupUri=FileProvider.getUriForFile(c,"${c.packageName}.files",backupFile)
            Backups.export(c,backupUri,secret)
            val intact=backupFile.readBytes()
            check(!intact.decodeToString().contains("library.json"))
            check(runCatching{Backups.prepare(c,backupUri)}.exceptionOrNull() is BackupPasswordRequired)
            check(runCatching{Backups.prepare(c,backupUri,"invalid-password")}.isFailure)
            val unchanged=store.state.value
            backupFile.writeBytes(intact.dropLast(1).toByteArray())
            check(runCatching{Backups.prepare(c,backupUri,secret)}.isFailure)
            backupFile.writeBytes(intact.copyOf().apply{this[60]=(this[60].toInt() xor 1).toByte()})
            check(runCatching{Backups.prepare(c,backupUri,secret)}.isFailure)
            check(store.state.value==unchanged)
            backupFile.writeBytes(intact)
            val prepared=Backups.prepare(c,backupUri,secret)
            val old=File(c.cacheDir,"camera/old.zip")
            backupFile.inputStream().use{raw->backupInput(raw,secret).use{input->old.outputStream().use{input.copyTo(it)}}}
            val oldBackup=Backups.prepare(c,FileProvider.getUriForFile(c,"${c.packageName}.files",old))
            check(oldBackup.library==prepared.library)
            oldBackup.close()
            val before=store.state.value
            val savedPages=doc().pages.map{it.id to it.pdfIndex}
            check(Backups.counts(before,prepared.library).documents==0)
            val malicious=File(c.cacheDir,"camera/invalid-backup.zip")
            java.util.zip.ZipOutputStream(malicious.outputStream()).use{z->z.putNextEntry(java.util.zip.ZipEntry("../library.json"));z.write("{}".toByteArray());z.closeEntry()}
            check(runCatching{Backups.prepare(c,FileProvider.getUriForFile(c,"${c.packageName}.files",malicious))}.isFailure)
            val broken=File(c.cacheDir,"camera/broken-backup.zip")
            java.util.zip.ZipInputStream(old.inputStream()).use{input->java.util.zip.ZipOutputStream(broken.outputStream()).use{out->while(true){val entry=input.nextEntry ?: break;out.putNextEntry(java.util.zip.ZipEntry(entry.name));if(entry.name=="library.json")out.write("{}".toByteArray())else input.copyTo(out);out.closeEntry()}}}
            check(runCatching{Backups.prepare(c,FileProvider.getUriForFile(c,"${c.packageName}.files",broken))}.isFailure)
            check(store.state.value==before){"invalid archives must leave the library intact"}
            store.deleteDocument(doc());store.deleteDocument(resultDoc);store.deleteTask(linked)
            val restored=Backups.restore(c,prepared)
            check(restored.documents==2 && restored.tasks==1 && restored.groups==1)
            check(doc().transcript().first{it.number==2}.text=="Backup correction" && doc().extraction!!.pages[1].text=="[неразборчиво]")
            check(doc().pages.map{it.id to it.pdfIndex}==savedPages && doc().pages.all{store.vault.original(it.filename).exists()})
            check(store.state.value.documents.first{it.id==resultDoc.id}.resultForTaskId==linked.id)
            check(store.state.value.tasks.first{it.id==linked.id}.done)
            store.confirm(draft.id,"Newer title","2025-01-03","Test","УЗИ",emptyList())
            val again=Backups.restore(c,prepared)
            check(again.documents==0 && again.tasks==0 && doc().name=="Newer title"){"restore must be additive and idempotent"}
            prepared.close();backupFile.delete();broken.delete();malicious.delete();old.delete()
            store.deleteDocument(store.state.value.documents.first{it.id==resultDoc.id})
            resumeCheck()
            largeCheck()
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
            val files=doc().pages.map{store.vault.original(it.filename)}
            store.deleteDocument(doc());check(files.none{it.exists()});check(store.state.value.tasks.first{it.id==linked.id}.documentId==null);store.deleteTask(linked)
            val empty=store.createDraft();check(runCatching{store.finishDraft(empty.id,"Test")}.isFailure);store.deleteDocument(empty)
            photo.delete();pdfFile.delete()
            val account=LocalAccount(c)
            if(!account.exists)account.create("test-user","test-password-123")
            check(account.verify("test-user","test-password-123"));check(!account.verify("test-user","wrong-password"))
            check(runCatching{account.setPin("wrong-password","123456")}.isFailure)
            account.setPin("test-password-123","352701")
            check(LocalAccount(c).verifyPin("352701"))
            repeat(5){check(!account.verifyPin("404040"))}
            check(!LocalAccount(c).verifyPin("352701") && account.waitSeconds>0)
            account.setPin("test-password-123",null)
            check(!account.hasPin && !account.verifyPin("352701"))
            for(n in listOf(1,5,15)){
                account.setTimeout(n)
                val session=AlivaSession()
                session.unlocked=true;session.backgroundAt=42
                session.resume(41+n*60000L,LocalAccount(c).timeout)
                check(session.unlocked)
                session.backgroundAt=42
                session.resume(42+n*60000L,LocalAccount(c).timeout)
                check(!session.unlocked)
            }
            account.setTimeout(1)
            check(!validDate("2026-02-30"));check(validDate("2026-12-04"));check(isoMillis("not a date")==null)
            result.putString("stream","PASS: 0.1.13 migration, faults, low space, tamper, PIN, timeout, backup passwords, legacy ZIP, encrypted originals; 0.1.12 corrections, filtering, repeat calendar, multiple alerts, advance alarm, recommendation reminders, result flows; 0.1.11 dates, ownership safeguards, duplicate import, month, settings; 100 MiB PDF + overflow, 13 pages, sparse selection, 6+6+1, 0.1.9 progress, 6-page interruption/reload, retry and cancellation, late response rejection, legacy photo/PDF page counts, calendar undated sections and date assignment, backup roundtrip/integrity/traversal rejection/idempotence, durable OCR failure and recovery, preserved confirmed metadata, result-task linking, retained delivered notifications, multipage drafts, reload, ordering, replacement, PDF pages, stale OCR rejection, rerecognition task identity, partial results, import, legacy migration, suggestion identity and deduplication, editable source binding, persisted examination groups, profile separation, offline recognition failure, confirmation, real alarm delivery, completion, deletion, local password, date validation\n")
        };finish(Activity.RESULT_OK,result)}catch(t:Throwable){result.putString("stream","FAIL: ${t.javaClass.simpleName}: ${t.message}\n${t.stackTraceToString()}");finish(Activity.RESULT_CANCELED,result)}
    }
    private suspend fun progressChecks(){
        check(serverStage("""{"status":"running"}""")==OcrStage.GENERIC)
        check(serverStage("unavailable")==OcrStage.GENERIC)
        check(serverStage("""{"stage":"untrusted"}""")==OcrStage.GENERIC)
        check(serverStage("""{"stage":"reading"}""")==OcrStage.READING)
        check(serverStage("""{"stage":"handwriting"}""")==OcrStage.HANDWRITING)
        check(serverStage("""{"stage":"fragment","fragment":1,"fragments":1}""")==OcrStage.FRAGMENT)
        check(serverStage("""{"stage":"fragment","fragment":2,"fragments":2}""")==OcrStage.SECOND)
        check(serverStage("""{"stage":"fragment","fragment":3,"fragments":2}""")==OcrStage.GENERIC)
        check(elapsedLabel(1000,105000)=="1:44" && elapsedLabel(1000,3602000)=="1:00:01")
        check(elapsedLabel(2000,1000)=="0:00")
        val run="progress-test"
        coroutineScope{(1..6).map{n->launch(Dispatchers.Default){OcrStages.report(run,n,OcrStage.READING)}}.joinAll()}
        OcrStages.report("old",1,OcrStage.UPLOADING)
        OcrStages.report(run,4,OcrStage.HANDWRITING)
        val snapshot=OcrStages.forJob(run).first()
        check(snapshot.size==6 && snapshot[4]==OcrStage.HANDWRITING && snapshot[1]==OcrStage.READING)
        OcrStages.finish("old",1)
        (1..6).forEach{OcrStages.finish(run,it)}
        check(OcrStages.forJob(run).first().isEmpty())
        val c=targetContext
        val manager=c.getSystemService(NotificationManager::class.java)
        val id="synthetic-document"
        try{
            OcrNotifications.completed(c,id)
            val n=withTimeout(5000){while(manager.activeNotifications.none{it.tag==id})delay(100)
                manager.activeNotifications.single{it.tag==id}.notification}
            check(n.visibility==android.app.Notification.VISIBILITY_SECRET && n.contentIntent!=null)
            check(!n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains(id))
        }finally{manager.cancel(id,2)}
    }

    // Opt-in visual QA on an isolated emulator with the synthetic regression profile.
    private suspend fun seedReadingDemo(){
        val c=targetContext
        check(LocalAccount(c).verify("test-user","test-password-123"))
        val store=c.app().store
        store.load()
        val file=File(c.cacheDir,"camera/review-demo.jpg").apply{parentFile!!.mkdirs()}
        val image=Bitmap.createBitmap(900,1200,Bitmap.Config.ARGB_8888)
        try{
            val canvas=android.graphics.Canvas(image)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{textSize=55f}
            canvas.drawText("Тестовый документ",60f,110f,paint)
            paint.color=android.graphics.Color.BLUE
            paint.textSkewX=-0.2f
            canvas.drawText("Контроль 12 января",65f,585f,paint)
            file.outputStream().use{image.compress(Bitmap.CompressFormat.JPEG,90,it)}
            val doc=store.import(FileProvider.getUriForFile(c,"${c.packageName}.files",file),"Тест сверки")
            val review=PageReview("handwriting","Контроль 11 января",
                listOf(ReadingFragment(listOf(20,375,945,570),"Контроль 10 января","Контроль 12 января")))
            store.saveExtraction(doc.id,Extraction(title="Тест сверки",pages=listOf(
                PageText(1,"Контроль 10 января","partial",review=review))))
        }finally{image.recycle();file.delete()}
    }

    private suspend fun readingChecks(store:Store,first:Document){
        val initial=store.state.value
        val fragment=ReadingFragment(listOf(0,200,1000,700),"Контроль 10","Контроль 12")
        val review=PageReview("handwriting","Контроль 11",listOf(fragment))
        val source=store.pages(first).single()
        val bitmap=store.renderOriginal(source)
        val crop=checkNotNull(fragment.crop(bitmap))
        check(crop.width==20 && crop.height==10)
        check(fragment.copy(box=listOf(-1,200,1000,700)).crop(bitmap)==null)
        crop.recycle();bitmap.recycle()
        check(differingLines("A\nСтрока 12\nA","A\nСтрока 10")==listOf("Строка 12","A"))
        check(differingLines("10\n12","12\n10")==listOf("10","12"))
        val span=emphasizeChange("Контроль 12 января","Контроль 10 января").spanStyles.single()
        check(span.start==9 && span.end==11)
        val task=SuggestedTask("Контроль",evidence="Контроль 10",sourcePage=1)
        val printed=Extraction(title="Synthetic",summary="Печать",tasks=listOf(task),
            pages=listOf(PageText(1,"Контроль 10",checkedPrint=true)))
        val unsafe=printed.copy(pages=listOf(printed.pages.single().copy(review=review,compared=true)))
        check(printed.checkedForReview(false).tasks.size==1)
        check(printed.checkedForReview(true).tasks.isEmpty())
        val old=json.decodeFromString<PageText>("""{"page":1,"text":"Контроль 10"}""")
        check(printed.copy(pages=listOf(old)).checkedForReview(false).tasks.isEmpty())
        val safe=unsafe.checkedForReview(false)
        check(safe.tasks.isEmpty() && safe.summary.isEmpty() && !safe.pages.single().compared)
        val start=OcrProgress.start(0,3,setOf(2,3),null)
        check(!start.handwritten)
        val pending=start.append(2,unsafe)
        check(pending.done.single().tasks.isEmpty())
        val resumed=OcrProgress.start(0,3,null,pending)
        check(!resumed.handwritten && resumed.requestIds==pending.requestIds)
        val changed=OcrProgress.start(0,3,null,pending.copy(handwritten=true))
        check(!changed.handwritten)
        check(changed.requestIds[3]!=pending.requestIds[3] && changed.done==pending.done)
        val combined=changed.append(3,printed).combine()
        check(combined.tasks.single().sourcePage==3 && combined.pages.first().review==review)
        val doc=first.copy(id="synthetic-review",pages=listOf(source,source.copy(id="b"),source.copy(id="c")),extraction=combined)
        fun current()=store.state.value.documents.first{it.id==doc.id}
        try{
            store.change{it.copy(documents=it.documents+doc)}
            val page=combined.pages.first()
            check(doc.needsReview(page))
            val obsolete=SuggestedTask("Old suggestion",evidence="Контроль 10",sourcePage=2)
            val injected=combined.copy(tasks=combined.tasks+obsolete+obsolete.copy(sourcePage=null))
            check(injected.allowedSuggestions()==combined.tasks)
            val invalid=Task(title=obsolete.title,documentId=doc.id,person=doc.person,
                evidence=obsolete.evidence,suggestionId=obsolete.key())
            check(runCatching{store.saveTask(invalid)}.isFailure)
            check(runCatching{store.confirm(doc.id,doc.name,"",doc.person,doc.category,listOf(invalid))}.isFailure)
            store.compareReading(doc,page,"Контроль 12")
            val disk=Store(targetContext);disk.load()
            val restored=disk.state.value.documents.first{it.id==doc.id}
            check(!restored.needsReview(restored.extraction!!.pages.first()))
            check(restored.transcript().first().text=="Контроль 12" && restored.corrections["b"]?.original=="Контроль 10")
            check(disk.state.value.tasks==initial.tasks && restored.extraction.tasks.single().sourcePage==3)
            check(runCatching{store.compareReading(doc,page,"Late edit")}.isFailure)
            val sparse=OcrProgress.start(0,3,setOf(3),null).append(3,printed).combine(restored.extraction)
            check(sparse.pages.first().compared && sparse.tasks.single().sourcePage==3)
            store.correctText(doc.id,0,"b","Контроль 12","Контроль 13")
            check(current().needsReview(current().extraction!!.pages.first()))
            store.movePage(doc.id,"b",-1)
            check(runCatching{store.compareReading(doc,page,"Moved")}.isFailure)
        }finally{store.change{initial}}
    }

    private suspend fun release112Checks(store:Store,first:Document){
        val initial=store.state.value
        val now=System.currentTimeMillis()
        val page=store.pages(first).single()
        val doc=first.copy(id="report-112",person="A",pages=listOf(page,page.copy(id="b")),
            extraction=Extraction(title="Synthetic",date="2025-03-15",category="Анализы",
                pages=listOf(PageText(1,"machine1"),PageText(2,"machine2"))))
        val timed=Task(title="Visit",person="A",documentId=doc.id,suggestionId="synth",
            due=now+9*86400000L,remind=true,leads=listOf(0,15,1440),repeatEvery=6,repeatUnit=RepeatUnit.MONTH)
        fun source()=store.state.value.documents.first{it.id==doc.id}
        try{
            store.change{it.copy(documents=it.documents+doc)}
            check(doc.status()==DocStatus.REVIEW && doc.status().attention)
            check(doc.copy(ocr=OcrProgress.start(0,9,setOf(3,8),null),ocrState="running").statusLine().contains("0 из 2"))
            check(doc.copy(ocrState="failed").status().attention && !doc.copy(reviewed=true).status().attention)
            check(doc.copy(extraction=Extraction(pages=listOf(PageText(2,"",status="unreadable")))).status()==DocStatus.PARTIAL)
            store.correctText(doc.id,0,"b","machine2","manual correction")
            val filter=ArchiveFilter("A","Анализы",DocStatus.REVIEW,from="2025-03-15",to="2025-03-15")
            check(filter.accepts(source(),"Manual") && !filter.accepts(source(),"machine2"))
            check(!filter.copy(owner="B").accepts(source()) && !filter.copy(to="2025-03-14").accepts(source()))
            check(source().extraction==doc.extraction)
            val disk=Store(targetContext);disk.load()
            check(disk.state.value.documents.first{it.id==doc.id}.visibleText().contains("manual"))
            check(runCatching{store.correctText(doc.id,0,"b","machine2","stale")}.isFailure)
            store.movePage(doc.id,"b",-1)
            check(source().stale() && !source().visibleText().contains("manual"))
            store.saveExtraction(doc.id,Extraction(pages=listOf(PageText(1,"new OCR"))))
            check(source().transcript().single().text=="manual correction" && source().corrections["b"]?.original=="machine2")
            store.correctText(doc.id,1,"b","manual correction",null)
            check(source().transcript().single().text=="new OCR" && source().corrections.isEmpty())
            val old=json.decodeFromString<Task>("""{"title":"old","remind":true,"due":1234}""")
            check(old.nextAlarm()==1234L && old.repeatUnit==RepeatUnit.NONE)
            val legacy=first.copy(extraction=Extraction(text="legacy"))
            check(legacy.transcript().single().machine=="legacy")
            check(timed.nextAlarm()==timed.alarmAt(1440))
            val afterDay=timed.markDelivered(timed.alarmAt(1440))
            check(afterDay.nextAlarm()==timed.alarmAt(15) && afterDay.notifiedAt==null)
            val later=afterDay.copy(leads=listOf(0,15,60,1440))
            later.validatePlan(timed.alarmAt(1440)+5000,afterDay)
            check(later.nextAlarm()==timed.alarmAt(60))
            check(json.decodeFromString<Task>(json.encodeToString(Task.serializer(),later))==later)
            check(afterDay.markDelivered(timed.due!!).nextAlarm()==null)
            check(runCatching{timed.copy(due=now+1000).validatePlan(now)}.isFailure)
            check(runCatching{timed.copy(due=null,remind=false).validatePlan(now)}.isFailure)
            check(runCatching{timed.copy(leads=listOf(-1)).validatePlan(now)}.isFailure)
            val jan=timed.copy(due=isoMillis("2027-01-31"),repeatEvery=1,remind=false)
            val feb=jan.nextOccurrence(jan.due!!)!!
            check(feb.due==isoMillis("2027-02-28") && feb.nextOccurrence(feb.due!!)!!.due==isoMillis("2027-03-31"))
            check(jan.nextOccurrence(isoMillis("2027-08-03")!!)!!.due==isoMillis("2027-08-31"))
            val leap=jan.copy(due=isoMillis("2024-02-29"),repeatUnit=RepeatUnit.YEAR)
            check(leap.nextOccurrence(isoMillis("2027-05-01")!!)!!.due==isoMillis("2028-02-29"))
            check(jan.copy(repeatUnit=RepeatUnit.WEEK,repeatEvery=2).nextOccurrence(jan.due!!)!!.due==isoMillis("2027-02-14"))
            check(jan.copy(repeatUnit=RepeatUnit.DAY).nextOccurrence(jan.due!!)!!.due==isoMillis("2027-02-01"))
            check(store.confirm(doc.id,"Test","","A","Анализы",listOf(timed))==1)
            check(store.confirm(doc.id,"Test","","A","Анализы",listOf(timed))==0)
            store.setCompleted(timed.id,true);store.setCompleted(timed.id,true)
            val history=store.state.value.tasks.filter{it.documentId==doc.id}
            val next=history.single{!it.done}
            check(next.repeatEvery==6 && next.leads==timed.leads && next.suggestionId==null && next.due!!>timed.due!!)
            val done=history.single{it.done}
            check(!done.canUseResult(doc) && !done.canUseResult(first))
            val blank=store.createDraft("A",timed.id)
            check(store.discardEmptyDraft(blank.id))
            val draft=store.createDraft("A",timed.id)
            store.change{lib->lib.copy(documents=lib.documents.map{if(it.id==draft.id)it.copy(pages=listOf(page))else it})}
            store.finishDraft(draft.id,"A","Result")
            check(store.state.value.documents.single{it.id==draft.id}.resultForTaskId==timed.id)
            check(runCatching{store.linkResult(doc.id,timed.id,false,true)}.isFailure)
            check(runCatching{store.linkResult(draft.id,timed.id,false,true)}.isFailure)
            val another=doc.copy(id="existing-result",extraction=null)
            store.change{it.copy(documents=it.documents+another)}
            store.linkResult(another.id,timed.id,false,true)
            check(store.state.value.documents.count{it.resultForTaskId==timed.id}==2)
            store.setCompleted(timed.id,false);store.setCompleted(timed.id,true)
            check(store.state.value.tasks.count{it.documentId==doc.id}==2)
        }finally{
            store.state.value.tasks.filter{it.documentId==doc.id}.forEach{Reminders.cancel(targetContext,it.id)}
            store.change{initial}
        }
    }

    private suspend fun release111Checks(store:Store,first:Document){
        val initial=store.state.value
        val src=first.copy(id="two-visits",person="A")
        val result=first.copy(id="visit-result",person="A")
        val dates=listOf("2026-12-14","2027-01-15")
        val visits=dates.map{SuggestedTask("Контроль",it,"Контроль 14 декабря и 15 января",1)}
        val imported=visits.map{Task(title=it.title,person="A",documentId=src.id,due=isoMillis(it.date!!),dateOnly=true,
            evidence=it.evidence,suggestionId=it.key())}
        fun doc()=store.state.value.documents.first{it.id==src.id}
        fun links()=store.state.value.ownerLinks(doc())
        suspend fun assign(person:String,choice:OwnerChoice?=null,confirmed:OwnerLinks?=null)=
            store.confirm(src.id,"Visits","",person,"План",emptyList(),choice,confirmed)
        try{
            store.change{it.copy(documents=it.documents+src+result)}
            val collided=visits.reversed().map{it.copy(identity=visits.first().key())}
            check(collided.separateVisits().map{it.key()}==visits.reversed().map{it.key()})
            val extraction=Extraction(title="Visits",tasks=visits)
            store.saveExtraction(src.id,extraction)
            check(store.confirm(src.id,"Visits","","A","План",imported+imported)==2)
            check(store.confirm(src.id,"Visits","","A","План",imported)==0)
            store.saveExtraction(src.id,extraction.copy(tasks=visits.reversed()))
            check(doc().extraction!!.tasks.map{it.key()}==visits.reversed().map{it.key()})
            visits.forEachIndexed{i,v->check(store.state.value.taskForSuggestion(src.id,v)?.id==imported[i].id)}
            val old=Library(tasks=imported.map{it.copy(suggestionId=null)})
            visits.forEachIndexed{i,v->check(old.taskForSuggestion(src.id,v)?.id==imported[i].id)}
            store.saveGroup(null,"Visit","A","2026-12-14",setOf(src.id,result.id))
            val stale=links()
            store.linkResult(result.id,imported.first().id,true)
            check(runCatching{assign("B")}.isFailure)
            check(runCatching{assign("B",OwnerChoice.TRANSFER_TASKS,stale)}.isFailure)
            check(doc().person=="A" && links().tasks.size==2 && links().results==setOf(result.id))
            assign("B",OwnerChoice.TRANSFER_TASKS,links())
            check(doc().groupId==null && doc().person=="B" && links().results.isEmpty())
            check(store.state.value.tasks.count{it.documentId==src.id && it.person=="B"}==2)
            check(store.state.value.documents.first{it.id==result.id}.resultForTaskId==null)
            assign("A",OwnerChoice.KEEP_TASKS,links())
            check(doc().person=="A" && !links().connected)
            check(store.state.value.tasks.count{it.person=="B" && it.documentId==null && it.evidence.isEmpty() && it.suggestionId==null && it.id in imported.map{t->t.id}}==2)
        }finally{store.change{initial}}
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
            var pending=""
            val arrived=CompletableDeferred<Unit>()
            val count=java.util.concurrent.atomic.AtomicInteger()
            suspend fun step(job:String,numbers:List<Int>)=processBatch(db,doc(),job,numbers,{page,key->
                val n=pages.indexOf(page)+1
                synchronized(calls){calls+=n}
                if(job=="first"){
                    if(count.incrementAndGet()==6)arrived.complete(Unit)
                    withTimeout(5000){arrived.await()}
                    delay(40L*(7-n))
                    if(n==4){pending=key;throw PageFailure("offline",transient=true)}
                }else if(n==4)check(key==pending){"changed key after interruption"}
                val text="Sample $n follow-up"
                Extraction(title="T$n",date=if(n==6)"2026-01-02" else "2026-01-01",
                    pages=listOf(PageText(1,text,if(n==3)"partial" else "ok")),
                    tasks=if(n>=5)listOf(SuggestedTask("Visit",evidence="follow-up",sourcePage=1)) else emptyList())
            },{})
            db.beginOcr(draft.id,"first")
            val all=(1..6).toList()
            check(doc().ocr!!.requestIds.values.toSet().size==6)
            check(step("first",all).keys==setOf(4))
            db.setOcrState(draft.id,"first","failed","test")
            db=Store(c);db.load()
            val resume=doc().ocr!!
            check(resume.startedAt>0L && resume.upgraded().startedAt==resume.startedAt)
            check(resume.done.map{it.pages.single().page}==listOf(1,2,3,5,6) && doc().extraction==null)
            check(defaultSelection(6,resume,null)==setOf(4))
            db.beginOcr(draft.id,"second")
            check(step("second",all).isEmpty())
            val e=doc().extraction!!
            check(calls.sorted()==listOf(1,2,3,4,4,5,6) && doc().ocr==null)
            check(e.title=="T1" && e.date==null && e.pages.map{it.page}==all)
            check(e.tasks.single().sourcePage==5 && e.pages[2].status=="partial" && e.text.contains("Страница 6"))
            val legacy=json.decodeFromString<OcrProgress>("""{"revision":4,"total":3,"requestId":"previous","done":[{"pages":[{"page":1,"text":"a"}]},{"pages":[{"page":1,"text":"b"}]}]}""").upgraded()
            check(legacy.pending==listOf(3) && legacy.requestIds[3]=="previous" && legacy.done.last().pages.single().page==2)
            val refreshed=OcrProgress.start(doc().revision,6,setOf(5),null)
                .append(5,Extraction(pages=listOf(PageText(1,"Replaced")))).combine(e)
            check(refreshed.tasks.single().sourcePage==6){"unselected evidence was lost"}
            db.beginOcr(draft.id,"ack",selection=setOf(1))
            val savedBeforeAck=runCatching{
                processBatch(db,doc(),"ack",listOf(1),{_,_->Extraction(pages=listOf(PageText(1,"Durable")))},
                    {throw CancellationException("after checkpoint")})
            }
            check(savedBeforeAck.exceptionOrNull() is CancellationException && doc().ocr!!.pending.isEmpty())
            db=Store(c);db.load()
            var completed=0
            processBatch(db,doc(),"ack",listOf(1),{_,_->error("checkpointed page uploaded twice")},{},
                onSaved={check(doc().ocr==null && doc().extraction!=null);completed++})
            check(completed==1)
            val committed=doc().extraction!!
            check(committed.pages.first().text=="Durable" && committed.pages.size==6)
            db.beginOcr(draft.id,"old")
            val outdated=doc().ocr!!.requestIds.getValue(1)
            db.movePage(draft.id,pages.first().id,1)
            check(doc().ocr==null && !doc().ocrBusy())
            check(runCatching{db.checkpoint(draft.id,"old",1,outdated,Extraction(pages=listOf(PageText(1,"Late"))))}.isFailure)
            check(doc().extraction==committed && doc().stale())
        }finally{owner.load();owner.deleteDocument(draft);src.delete()}
    }

    /** Put padding in an unreferenced stream, leaving a valid PDF and cross-reference at the end. */
    private fun boundaryPdf(file:File){
        java.io.RandomAccessFile(file,"rw").use{pdf->
            pdf.setLength(0)
            val offsets=mutableListOf<Long>()
            fun obj(value:String){
                offsets+=pdf.filePointer
                pdf.writeBytes("${offsets.size} 0 obj\n$value\nendobj\n")
            }
            pdf.writeBytes("%PDF-1.4\n")
            obj("<< /Type /Catalog /Pages 2 0 R >>")
            obj("<< /Type /Pages /Count 13 /Kids [${(3..15).joinToString(" "){"$it 0 R"}}] >>")
            repeat(13){i->obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Resources << /Font << /F1 16 0 R >> >> /Contents ${17+i} 0 R >>")}
            obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
            repeat(13){i->
                val line="BT /F1 18 Tf 18 250 Td (Synthetic page ${i+1}) Tj ET\n"
                obj("<< /Length ${line.length} >>\nstream\n${line}endstream")
            }
            offsets+=pdf.filePointer
            val end="\nendstream\nendobj\n"
            val table="xref\n0 31\n0000000000 65535 f \n"+offsets.joinToString(""){it.toString().padStart(10,'0')+" 00000 n \n"}+
                "trailer\n<< /Size 31 /Root 1 0 R >>\nstartxref\n"
            val eof="\n%%EOF\n"
            val xref=MAX_ORIGINAL_BYTES-table.length-9-eof.length
            val prefix="30 0 obj\n<< /Length "
            val suffix=" >>\nstream\n"
            val padding=xref-end.length-pdf.filePointer-prefix.length-9-suffix.length
            pdf.writeBytes(prefix+padding+suffix)
            pdf.seek(pdf.filePointer+padding)
            pdf.writeBytes(end+table+xref+eof)
            check(pdf.length()==MAX_ORIGINAL_BYTES)
        }
    }

    private suspend fun verifyUpgrade(digest:String){
        val c=targetContext
        check(digest.matches(Regex("[a-f0-9]{64}")))
        repeat(2){
            val store=Store(c);store.load()
            check(store.ready.value)
            val lib=store.state.value
            check(sha256(store.vault.read(store.vault.index))==digest)
            check(lib.documents.size==500 && lib.tasks.size==50 && lib.groups.size==50)
            check(lib.documents.map{it.person}.distinct().size==5)
            check(lib.tasks.all{t->lib.documents.any{it.id==t.documentId && it.person==t.person}})
            check(lib.documents.all{d->lib.groups.any{it.id==d.groupId && it.person==d.person}})
            check(lib.documents.any{it.draft} && lib.documents.any{it.resultForTaskId!=null})
            check(lib.documents.any{it.corrections.isNotEmpty()} && lib.tasks.any{it.remind && it.repeatUnit==RepeatUnit.MONTH})
            check(lib.tasks.any{it.done} && lib.tasks.any{it.due==null})
            for(d in lib.documents.distinctBy{it.filename}){
                check(sha256(store.vault.read(store.original(d)))==d.hash)
                check(Recognition(c).pageImage(d,store.pages(d).first()).startsWith("data:image/jpeg;base64,"))
            }
            check(!File(c.filesDir,"aliva-library.json").exists() && !File(c.filesDir,"documents").exists())
            check(!store.vault.index.readBytes().decodeToString().contains("Needle"))
        }
        val store=c.app().store
        store.load()
        check(android.os.Build.FINGERPRINT.contains("emulator") || android.os.Build.MODEL.contains("sdk_gphone"))
        check(store.state.value.documents.all{it.id.startsWith("doc") && it.filename.startsWith("report-")})
        val file=File(c.filesDir,"transfer/synthetic.aliva").apply{parentFile!!.mkdirs()}
        Backups.export(c,FileProvider.getUriForFile(c,"${c.packageName}.files",file),secret)
    }

    private suspend fun transferCheck(){
        check(android.os.Build.FINGERPRINT.contains("emulator") || android.os.Build.MODEL.contains("sdk_gphone"))
        val c=targetContext
        val store=c.app().store
        store.load()
        val file=File(c.filesDir,"transfer/synthetic.aliva")
        val prepared=Backups.prepare(c,FileProvider.getUriForFile(c,"${c.packageName}.files",file),secret)
        try{
            check(prepared.library.documents.size==500 && prepared.library.documents.all{it.id.startsWith("doc")})
            val counts=Backups.restore(c,prepared)
            check(counts==RestoreCounts(500,50,50))
            val reopened=Store(c);reopened.load()
            val lib=reopened.state.value
            val docs=lib.documents.filter{it.id in prepared.library.documents.map{d->d.id}}
            check(docs.size==500 && docs.any{it.corrections.isNotEmpty()} && docs.any{it.draft})
            check(lib.tasks.any{it.id=="t4" && it.remind && it.repeatUnit==RepeatUnit.MONTH})
            check(docs.any{it.resultForTaskId=="t1"})
            for(d in docs.distinctBy{it.filename})check(sha256(reopened.vault.read(reopened.original(d)))==d.hash)
        }finally{prepared.close();file.delete()}
    }

    private fun migrationCheck(){
        val root=File(targetContext.cacheDir,"migration-fixtures")
        val src=ByteArray(310000){(it%251).toByte()}
        val pages=listOf("first.jpg","second.jpg").map{DocumentPage(filename=it,mime="image/jpeg",hash=sha256(src.inputStream()))}
        val legacy=Library(
            documents=listOf(Document(name="Confidential",filename=pages.first().filename,mime="image/jpeg",hash=pages.first().hash,
                pages=pages,groupId="exam",id="doc",extraction=Extraction(text="confidential synthetic transcript"))),
            tasks=listOf(Task(title="Synthetic task",documentId="doc",due=1990000000000L,remind=true,repeatUnit=RepeatUnit.MONTH,leads=listOf(0,30)),Task(title="Undated")),
            groups=listOf(ExamGroup(id="exam",name="Example")))
        val bytes=json.encodeToString(Library.serializer(),legacy).toByteArray()
        try{
            for(point in listOf("space","original","verified","published","cleanup","missing","malformed","tamper")){
                val dir=File(root,point);dir.deleteRecursively()
                val docs=File(dir,"documents");check(docs.mkdirs())
                val index=File(dir,"aliva-library.json");index.writeBytes(bytes)
                pages.forEach{File(docs,it.filename).writeBytes(src)}
                if(point=="missing")File(docs,"first.jpg").delete()
                if(point=="malformed")index.writeText("broken")
                val vault=Vault(dir)
                check(runCatching{vault.open(if(point=="space")1 else Long.MAX_VALUE){phase->
                    if(point==phase)error("interrupt")
                    if(point=="tamper" && phase=="published")vault.original("first.jpg").appendBytes(byteArrayOf(42))
                }}.isFailure)
                check(index.exists())
                if(point!="cleanup")check(File(docs,"second.jpg").exists())
                if(point=="tamper"){check(Vault(dir).runCatching{open()}.isFailure);continue}
                if(point=="missing")File(docs,"first.jpg").writeBytes(src)
                if(point=="malformed")index.writeBytes(bytes)
                val reopened=Vault(dir)
                check(reopened.open()==legacy && Vault(dir).open()==legacy)
                check(!docs.exists() && !index.exists())
                check(reopened.read(reopened.index).use{it.readBytes()}.contentEquals(bytes))
                for(page in pages)check(sha256(reopened.read(reopened.original(page.filename)))==page.hash)
                val wrap=File(dir,"vault-v1/key.wrap")
                val encrypted=reopened.index.readBytes()
                wrap.delete()
                check(runCatching{Vault(dir).open()}.isFailure && !wrap.exists())
                check(reopened.index.readBytes().contentEquals(encrypted))
            }
        }finally{root.deleteRecursively()}
    }

    private suspend fun largeCheck(){
        val c=targetContext
        val store=c.app().store
        // The source and destination stand in for user-selected external files.
        // Android may evict cacheDir during the 100 MiB copy on small test devices.
        val fixtureDir=File(c.filesDir,"transfer").apply{mkdirs()}
        val file=File.createTempFile("boundary-", ".pdf",fixtureDir)
        val backup=File.createTempFile("boundary-", ".zip",fixtureDir)
        fun uri(f:File)=FileProvider.getUriForFile(c,"${c.packageName}.files",f)
        val draft=store.createDraft()
        fun doc()=store.state.value.documents.first{it.id==draft.id}
        try{
            boundaryPdf(file)
            store.addPages(draft.id,uri(file))
            check(doc().pages.size==13 && store.vault.channel(store.original(doc())).use{it.size()}==MAX_ORIGINAL_BYTES)
            check(Recognition(c).pageImage(doc(),doc().pages.last()).startsWith("data:image/jpeg;base64,"))
            java.io.RandomAccessFile(file,"rw").use{it.setLength(MAX_ORIGINAL_BYTES+1)}
            check(runCatching{store.addPages(draft.id,uri(file))}.exceptionOrNull()?.message?.contains("100 МБ")==true)
            check(doc().pages.size==13)
            file.delete()
            store.finishDraft(draft.id,"Synthetic")
            for(invalid in listOf(emptySet(),setOf(0),setOf(14))){
                check(runCatching{store.beginOcr(draft.id,"invalid",selection=invalid)}.isFailure)
            }
            val submitted=mutableListOf<Int>()
            suspend fun runBatch(job:String,numbers:List<Int>){
                check(processBatch(store,doc(),job,numbers,{page,_->
                    val n=page.pdfIndex+1
                    synchronized(submitted){submitted+=n}
                    Extraction(title="Page $n",summary="Report $n",pages=listOf(PageText(1,"$job $n")),
                        tasks=listOf(SuggestedTask("Task $n",evidence="Evidence $n",sourcePage=1)))
                },{}).isEmpty())
            }
            val subset=setOf(13,2,7)
            store.beginOcr(draft.id,"subset",selection=subset)
            runBatch("subset",doc().ocr!!.pending)
            check(submitted.sorted()==subset.sorted())
            val extracted=doc().extraction!!
            check(extracted.pages.map{it.page}==listOf(2,7,13) && extracted.tasks.map{it.sourcePage}==listOf(2,7,13))
            check(defaultSelection(13,null,extracted)==(1..13).toSet()-subset)
            store.beginOcr(draft.id,"more",selection=setOf(1,7))
            runBatch("more",listOf(1,7))
            check(doc().extraction!!.pages.map{it.text}==listOf("more 1","subset 2","more 7","subset 13"))
            submitted.clear()
            store.beginOcr(draft.id,"all")
            val groups=doc().ocr!!.pending.chunked(OCR_PARALLELISM)
            check(groups.map{it.size}==listOf(6,6,1))
            for(group in groups)runBatch("all",group)
            check(submitted.sorted()==(1..13).toList() && doc().extraction!!.pages.size==13)
            Backups.export(c,uri(backup),secret)
            val prepared=Backups.prepare(c,uri(backup),secret)
            try{
                store.deleteDocument(doc())
                check(Backups.restore(c,prepared).documents==1)
                check(doc().pages.size==13 && store.vault.channel(store.original(doc())).use{it.size()}==MAX_ORIGINAL_BYTES)
                check(doc().extraction!!.tasks.last().sourcePage==13)
            }finally{prepared.close()}
        }finally{
            store.deleteDocument(draft)
            file.delete()
            backup.delete()
        }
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
                val file=File(c.filesDir,"transfer/doc-0$i.jpg")
                // The cross-device fixture can contain these same six synthetic scans.
                store.addPages(doc.id,FileProvider.getUriForFile(c,"${c.packageName}.files",file),approvedDuplicate=sha256(file.inputStream()))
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
            val fixture=if(sparse)(1..13).map{n->when(n){
                1->lines[0].drop(1)+"Synthetic sample 1"
                13->lines[1].drop(1)+"Synthetic sample 13"
                else->listOf("Synthetic sample $n","Date: 2026-12-04","Blood test","Glucose: 5.2 mmol/L",
                    if(n%2==0)"EXCLUDED" else "INCLUDED")
            }}else lines
            for(page in fixture){
                val bitmap=Bitmap.createBitmap(1200,1600,Bitmap.Config.ARGB_8888);val canvas=android.graphics.Canvas(bitmap);canvas.drawColor(android.graphics.Color.WHITE)
                val paint=android.graphics.Paint().apply{color=android.graphics.Color.BLACK;textSize=34f;isAntiAlias=true}
                page.forEachIndexed{i,line->canvas.drawText(line,50f,100f+i*100f,paint)}
                file.outputStream().use{bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)};bitmap.recycle()
                store.addPages(draft.id,FileProvider.getUriForFile(c,"${c.packageName}.files",file))
            }
            store.finishDraft(draft.id,"Cloud Test")
            val imported=store.state.value.documents.first{it.id==draft.id}
            val selection=if(sparse)(1..13 step 2).toSet() else setOf(1,2)
            RecognitionWork.enqueue(c,imported,selection)
            withTimeout(540000){while(store.state.value.documents.first{it.id==imported.id}.ocrBusy())delay(250)}
            val completed=store.state.value.documents.first{it.id==imported.id}
            check(completed.ocrState.isEmpty())
            val extraction=completed.extraction ?: error("Worker did not save extraction")
            check(extraction.date=="2026-12-04" && (extraction.text.contains("5.2") || extraction.text.contains("5,2")))
            check(extraction.pages.map{it.page}==selection.toList() && extraction.pages.all{it.status=="ok"})
            check(!extraction.text.contains("EXCLUDED"))
            check(extraction.tasks.any{it.date=="2026-12-18" && it.sourcePage==selection.last()})
            store.saveExtraction(imported.id,extraction,imported.revision)
            val reopened=Store(c);reopened.load()
            check(reopened.state.value.documents.first{it.id==imported.id}.extraction!!.pages.size==selection.size)
            check(reopened.state.value.tasks.none{it.documentId==imported.id})
        }finally{doc?.let{RecognitionWork.cancel(c,it);store.deleteDocument(it)};file.delete();recognition.configure(previousUrl,previousToken)}
    }
}
