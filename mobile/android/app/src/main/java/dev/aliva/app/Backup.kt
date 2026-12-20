package dev.aliva.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.*
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import java.util.UUID
import java.util.zip.*

@Serializable data class BackupManifest(val version:Int=1,val hashes:Map<String,String>,val libraryHash:String)
data class PreparedBackup(val directory:File,val library:Library){fun close(){directory.deleteRecursively()}}
data class RestoreCounts(val documents:Int,val tasks:Int,val groups:Int)
private val signature="ALIVAB01".toByteArray()
private fun backupKey(password:String,salt:ByteArray):com.google.crypto.tink.StreamingAead{
    val spec=PBEKeySpec(password.toCharArray(),salt,600_000,256)
    return try{streaming(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)}
    finally{spec.clearPassword()}
}
class BackupPasswordRequired:IOException()
internal fun backupInput(raw:InputStream,password:String?):InputStream{
    val input=raw.buffered()
    input.mark(32)
    val head=ByteArray(signature.size)
    DataInputStream(input).readFully(head)
    if(!head.contentEquals(signature)){
        require(password==null && head.take(4)==listOf<Byte>(80,75,3,4)){"Неизвестный формат копии"}
        input.reset()
        return input
    }
    if(password==null)throw BackupPasswordRequired()
    val salt=ByteArray(32)
    DataInputStream(input).readFully(salt)
    return backupKey(password,salt).newDecryptingStream(input,signature+salt)
}
internal fun Library.sourceFiles()=documents.flatMap{d->(d.pages.map{it.filename}+d.filename).filter{it.isNotBlank()}}.distinct()
internal fun safeName(name:String)=name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,180}")) && !name.contains("..")
object Backups {
    suspend fun export(c:Context,uri:Uri,password:String)=withContext(Dispatchers.IO){
        require(password.length>=12 && password.isNotBlank()){"Минимум 12 символов"}
        val tmp=File(c.noBackupFilesDir,"backup-export-${UUID.randomUUID()}.aliva")
        val vault=c.app().store.vault
        val salt=ByteArray(32).also{SecureRandom().nextBytes(it)}
        val cipher=backupKey(password,salt)
        try{
            c.app().store.snapshot{lib->
                val library=lib.copy(documents=lib.documents.map{it.copy(ocrState=if(it.ocrBusy())"failed" else it.ocrState,ocrJobId=null,ocr=null,ocrError=if(it.ocrBusy())"Распознавание не переносится в копию. Его можно запустить снова." else it.ocrError)})
                val metadata=json.encodeToString(library).toByteArray()
                val originals=library.sourceFiles().associateWith{vault.original(it)}
                require(originals.all{it.value.isFile}){"Не все оригиналы доступны. Копия не создана."}
                require(library.documents.size<=5000 && library.tasks.size<=20000 && library.groups.size<=5000 && originals.size<=10000 && metadata.size<=10*1024*1024){"Архив превышает лимит этой версии резервных копий"}
                val manifest=BackupManifest(hashes=originals.mapValues{sha256(vault.read(it.value))},libraryHash=sha256(metadata.inputStream()))
                val header=json.encodeToString(manifest).toByteArray()
                require(originals.values.sumOf{it.length()}+metadata.size+header.size<=1024L*1024*1024){"Копия больше 1 ГБ — экспорт пока не поддерживается"}
                tmp.outputStream().buffered().use{output->
                    output.write(signature);output.write(salt)
                    ZipOutputStream(cipher.newEncryptingStream(output,signature+salt)).use{zip->
                        fun entry(name:String,input:InputStream){
                            input.use{zip.putNextEntry(ZipEntry(name));it.copyTo(zip,65536);zip.closeEntry()}
                        }
                        entry("manifest.json",header.inputStream())
                        entry("library.json",metadata.inputStream())
                        originals.forEach{(name,file)->entry("documents/$name",vault.read(file))}
                    }
                }
            }
            c.contentResolver.openOutputStream(uri,"wt")!!.use{output->tmp.inputStream().use{it.copyTo(output,65536)}}
            // Read back the provider's actual bytes before we advertise a successful export.
            require(sha256(c.contentResolver.openInputStream(uri)!!)==sha256(tmp.inputStream())){"Не удалось проверить сохранённую копию"}
            c.getSharedPreferences("aliva-backup",Context.MODE_PRIVATE).edit().putLong("lastEncryptedExport",System.currentTimeMillis()).apply()
        }finally{tmp.delete()}
    }
    suspend fun prepare(c:Context,uri:Uri,password:String?=null):PreparedBackup=withContext(Dispatchers.IO){
        val vault=c.app().store.vault
        val dir=File(c.noBackupFilesDir,"backup-import-${UUID.randomUUID()}").apply{mkdirs()}
        try{
            var total=0L;var entries=0;val seen=mutableSetOf<String>()
            c.contentResolver.openInputStream(uri)!!.use{raw->
              backupInput(raw,password).use{plain->
               ZipInputStream(plain).use{zip->
                while(true){val entry=zip.nextEntry ?: break;val name=entry.name
                    require(++entries<=10002 && seen.add(name) && !entry.isDirectory){"Некорректная структура копии"}
                    require(name in setOf("library.json","manifest.json") || name.startsWith("documents/") && safeName(name.removePrefix("documents/"))){"Недопустимый путь в копии"}
                    val target=File(dir,name);target.parentFile!!.mkdirs();var size=0L
                    vault.write(target){out->val buffer=ByteArray(8192);while(true){val n=zip.read(buffer);if(n<0)break;size+=n;total+=n
                        require(size<=if(name.startsWith("documents/"))MAX_ORIGINAL_BYTES else 10L*1024*1024){"Файл в копии слишком большой"}
                        require(total<=1024L*1024*1024){"Копия больше 1 ГБ. Разделите архив перед переносом."};out.write(buffer,0,n)
                    }};zip.closeEntry()
                }
                // ZIP readers may stop at the central directory. Authenticate through the final tag.
                val tail=ByteArray(8192)
                var remaining=0L
                while(true){val n=plain.read(tail);if(n<0)break;remaining+=n;require(remaining<=8L*1024*1024)}
               }
              }
            }
            val manifest=json.decodeFromString<BackupManifest>(vault.read(File(dir,"manifest.json")).bufferedReader().use{it.readText()})
            require(manifest.version==1){"Обновите Aliva для этой версии резервной копии"}
            val libraryFile=File(dir,"library.json");require(sha256(vault.read(libraryFile))==manifest.libraryHash){"Данные копии повреждены"}
            val lib=json.decodeFromString<Library>(vault.read(libraryFile).bufferedReader().use{it.readText()})
            require(lib.documents.size<=5000 && lib.tasks.size<=20000 && lib.groups.size<=5000){"В копии слишком много записей"}
            require(lib.documents.map{it.id}.distinct().size==lib.documents.size && lib.tasks.map{it.id}.distinct().size==lib.tasks.size && lib.groups.map{it.id}.distinct().size==lib.groups.size){"В копии повторяются идентификаторы"}
            val sources=lib.sourceFiles();require(sources.toSet()==manifest.hashes.keys){"Не совпадает состав оригиналов"}
            require(seen==sources.map{"documents/$it"}.toSet()+setOf("manifest.json","library.json")){"В копии есть неизвестные файлы"}
            sources.forEach{name->require(safeName(name) && sha256(vault.read(File(dir,"documents/$name")))==manifest.hashes[name]){"Оригинал в копии повреждён"}}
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
        }catch(e:Exception){
            dir.deleteRecursively()
            if(e is BackupPasswordRequired || e is CancellationException)throw e
            throw IllegalArgumentException(if(password!=null)"Неверный пароль или копия повреждена" else "Не удалось прочитать копию",e)
        }
    }
    fun counts(current:Library,incoming:Library)=RestoreCounts(incoming.documents.count{d->current.documents.none{it.id==d.id}},incoming.tasks.count{t->current.tasks.none{it.id==t.id}},incoming.groups.count{g->current.groups.none{it.id==g.id}})
    suspend fun restore(c:Context,backup:PreparedBackup):RestoreCounts=withContext(Dispatchers.IO){
        val copied=mutableListOf<File>();var committed=false;var counts=RestoreCounts(0,0,0)
        try{
            val incoming=backup.library
            val names=incoming.sourceFiles().associateWith{UUID.randomUUID().toString()+"."+it.substringAfterLast('.',"bin")}
            val vault=c.app().store.vault
            names.forEach{(old,new)->
                val dest=vault.original(new)
                check(!dest.exists())
                copied+=dest
                val source=File(backup.directory,"documents/$old")
                vault.write(dest){out->vault.read(source).use{it.copyTo(out,65536)}}
                check(sha256(vault.read(source))==sha256(vault.read(dest)))
            }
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
