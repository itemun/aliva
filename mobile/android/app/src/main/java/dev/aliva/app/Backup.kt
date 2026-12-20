package dev.aliva.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.*

@Serializable data class BackupManifest(val version:Int=1,val hashes:Map<String,String>,val libraryHash:String)
data class PreparedBackup(val directory:File,val library:Library){fun close(){directory.deleteRecursively()}}
data class RestoreCounts(val documents:Int,val tasks:Int,val groups:Int)
private fun digest(file:File):String{
    val md=MessageDigest.getInstance("SHA-256");file.inputStream().use{input->val bytes=ByteArray(8192);while(true){val n=input.read(bytes);if(n<0)break;md.update(bytes,0,n)}}
    return md.digest().joinToString(""){"%02x".format(it)}
}
private fun Library.sourceFiles()=documents.flatMap{d->(d.pages.map{it.filename}+d.filename).filter{it.isNotBlank()}}.distinct()
private fun safeName(name:String)=name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,180}")) && !name.contains("..")
object Backups {
    suspend fun export(c:Context,uri:Uri)=withContext(Dispatchers.IO){
        val tmp=File(c.cacheDir,"backup-export-${UUID.randomUUID()}.zip")
        try{
            c.app().store.snapshot{lib->
                val library=lib.copy(documents=lib.documents.map{it.copy(ocrState=if(it.ocrBusy())"failed" else it.ocrState,ocrJobId=null,ocr=null,ocrError=if(it.ocrBusy())"Распознавание не переносится в копию. Его можно запустить снова." else it.ocrError)})
                val metadata=File(c.cacheDir,"backup-library-${UUID.randomUUID()}.json")
                try{
                    metadata.writeText(json.encodeToString(library))
                    val originals=library.sourceFiles().associateWith{File(c.filesDir,"documents/$it")}
                    require(originals.all{safeName(it.key) && it.value.isFile}){"Не все оригиналы доступны. Копия не создана."}
                    require(library.documents.size<=5000 && library.tasks.size<=20000 && library.groups.size<=5000 && originals.size<=10000 && metadata.length()<=10L*1024*1024){"Архив превышает лимит этой версии резервных копий"}
                    require(originals.values.sumOf{it.length()}+metadata.length()<=1024L*1024*1024){"Копия больше 1 ГБ — экспорт пока не поддерживается"}
                    val manifest=BackupManifest(hashes=originals.mapValues{digest(it.value)},libraryHash=digest(metadata))
                    ZipOutputStream(tmp.outputStream().buffered()).use{zip->
                        fun entry(name:String,file:File){zip.putNextEntry(ZipEntry(name));file.inputStream().use{it.copyTo(zip)};zip.closeEntry()}
                        zip.putNextEntry(ZipEntry("manifest.json"));zip.write(json.encodeToString(manifest).toByteArray());zip.closeEntry()
                        entry("library.json",metadata)
                        originals.forEach{(name,file)->entry("documents/$name",file)}
                    }
                }finally{metadata.delete()}
            }
            c.contentResolver.openOutputStream(uri,"wt")!!.use{output->tmp.inputStream().use{it.copyTo(output)}}
            c.getSharedPreferences("aliva-backup",Context.MODE_PRIVATE).edit().putLong("lastExport",System.currentTimeMillis()).apply()
        }finally{tmp.delete()}
    }
    suspend fun prepare(c:Context,uri:Uri):PreparedBackup=withContext(Dispatchers.IO){
        val dir=File(c.cacheDir,"backup-import-${UUID.randomUUID()}").apply{mkdirs()}
        try{
            var total=0L;var entries=0;val seen=mutableSetOf<String>()
            ZipInputStream(c.contentResolver.openInputStream(uri)!!.buffered()).use{zip->
                while(true){val entry=zip.nextEntry ?: break;val name=entry.name
                    require(++entries<=10002 && seen.add(name) && !entry.isDirectory){"Некорректная структура копии"}
                    require(name in setOf("library.json","manifest.json") || name.startsWith("documents/") && safeName(name.removePrefix("documents/"))){"Недопустимый путь в копии"}
                    val target=File(dir,name);target.parentFile!!.mkdirs();var size=0L
                    target.outputStream().use{out->val buffer=ByteArray(8192);while(true){val n=zip.read(buffer);if(n<0)break;size+=n;total+=n
                        require(size<=if(name.startsWith("documents/"))MAX_ORIGINAL_BYTES else 10L*1024*1024){"Файл в копии слишком большой"}
                        require(total<=1024L*1024*1024){"Копия больше 1 ГБ. Разделите архив перед переносом."};out.write(buffer,0,n)
                    }};zip.closeEntry()
                }
            }
            val manifest=json.decodeFromString<BackupManifest>(File(dir,"manifest.json").readText())
            require(manifest.version==1){"Обновите Aliva для этой версии резервной копии"}
            val libraryFile=File(dir,"library.json");require(digest(libraryFile)==manifest.libraryHash){"Данные копии повреждены"}
            val lib=json.decodeFromString<Library>(libraryFile.readText())
            require(lib.documents.size<=5000 && lib.tasks.size<=20000 && lib.groups.size<=5000){"В копии слишком много записей"}
            require(lib.documents.map{it.id}.distinct().size==lib.documents.size && lib.tasks.map{it.id}.distinct().size==lib.tasks.size && lib.groups.map{it.id}.distinct().size==lib.groups.size){"В копии повторяются идентификаторы"}
            val sources=lib.sourceFiles();require(sources.toSet()==manifest.hashes.keys){"Не совпадает состав оригиналов"}
            require(seen==sources.map{"documents/$it"}.toSet()+setOf("manifest.json","library.json")){"В копии есть неизвестные файлы"}
            sources.forEach{name->require(safeName(name) && digest(File(dir,"documents/$name"))==manifest.hashes[name]){"Оригинал в копии повреждён"}}
            lib.documents.forEach{d->
                require(d.person.isNotBlank() && (d.draft || d.filename.isNotBlank()) && d.pages.all{it.pdfIndex>=0}){"Некорректный документ в копии"}
                require(d.groupId==null || lib.groups.any{it.id==d.groupId && it.person==d.person}){"Нарушена связь обследования"}
                require(d.resultForTaskId==null || lib.tasks.any{it.id==d.resultForTaskId && it.person==d.person}){"Нарушена связь результата"}
            }
            lib.tasks.forEach{t->
                require(t.repeatEvery in 1..365 && (t.repeatUnit==RepeatUnit.NONE || t.due!=null) &&
                    t.leads.isNotEmpty() && t.leads.all{it in 0..MAX_LEAD} &&
                    (t.repeatAnchor==null || runCatching{java.time.LocalDateTime.parse(t.repeatAnchor)}.isSuccess)){"Некорректное расписание задачи"}
                require(t.documentId==null || lib.documents.any{it.id==t.documentId && it.person==t.person}){"Нарушена связь задачи"}}
            PreparedBackup(dir,lib)
        }catch(e:Exception){dir.deleteRecursively();throw IllegalArgumentException(e.message ?: "Не удалось прочитать копию",e)}
    }
    fun counts(current:Library,incoming:Library)=RestoreCounts(incoming.documents.count{d->current.documents.none{it.id==d.id}},incoming.tasks.count{t->current.tasks.none{it.id==t.id}},incoming.groups.count{g->current.groups.none{it.id==g.id}})
    suspend fun restore(c:Context,backup:PreparedBackup):RestoreCounts=withContext(Dispatchers.IO){
        val copied=mutableListOf<File>();var committed=false;var counts=RestoreCounts(0,0,0)
        try{
            val incoming=backup.library
            val names=incoming.sourceFiles().associateWith{UUID.randomUUID().toString()+"."+it.substringAfterLast('.',"bin")}
            names.forEach{(old,new)->val dest=File(c.filesDir,"documents/$new");dest.parentFile!!.mkdirs();copied+=dest;File(backup.directory,"documents/$old").copyTo(dest)}
            withContext(NonCancellable){c.app().store.change{current->
                counts=counts(current,incoming)
                val tasks=current.tasks+incoming.tasks.filter{t->current.tasks.none{it.id==t.id}}.map{t->
                    // Restoring an old archive must not produce a burst of old notifications.
                    val source=current.documents.firstOrNull{it.id==t.documentId} ?: incoming.documents.firstOrNull{it.id==t.documentId}
                    t.copy(delivered=(t.delivered+t.pendingLeads().filter{t.alarmAt(it)<=System.currentTimeMillis()}).distinct(),remind=t.remind && t.due!=null && t.due>System.currentTimeMillis(),documentId=if(source?.person==t.person)t.documentId else null,evidence=if(source?.person==t.person)t.evidence else "",suggestionId=if(source?.person==t.person)t.suggestionId else null)
                }
                val groups=current.groups+incoming.groups.filter{g->current.groups.none{it.id==g.id}}
                val docs=current.documents+incoming.documents.filter{d->current.documents.none{it.id==d.id}}.map{d->d.copy(
                    filename=names[d.filename] ?: "",pages=d.pages.map{it.copy(filename=names.getValue(it.filename))},ocrJobId=null,ocr=null,ocrState=if(d.ocrBusy())"failed" else d.ocrState,
                    groupId=d.groupId?.takeIf{id->groups.any{it.id==id && it.person==d.person}},resultForTaskId=d.resultForTaskId?.takeIf{id->tasks.any{it.id==id && it.person==d.person}})}
                Library(docs,tasks,groups.filter{g->docs.any{it.groupId==g.id}})
            };committed=true}
            val used=c.app().store.state.value.sourceFiles().toSet();copied.filter{it.name !in used}.forEach{it.delete()}
            c.app().store.state.value.tasks.forEach{Reminders.schedule(c,it)}
            counts
        }finally{if(!committed)copied.forEach{it.delete()}}
    }
}
