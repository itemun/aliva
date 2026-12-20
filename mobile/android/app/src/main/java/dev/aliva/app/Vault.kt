package dev.aliva.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import java.io.*
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun streaming(key:ByteArray):StreamingAead =
    try { AesGcmHkdfStreaming(key,"HmacSha256",32,256*1024,0) } finally { key.fill(0) }

internal fun sha256(input:InputStream):String = input.use {
    val digest=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(65536)
    while(true){
        val n=it.read(buffer)
        if(n<0)break
        digest.update(buffer,0,n)
    }
    digest.digest().joinToString(""){b->"%02x".format(b)}
}

private fun syncDirectory(dir:File){
    val fd=Os.open(dir.path,OsConstants.O_RDONLY,0)
    try { Os.fsync(fd) } finally { Os.close(fd) }
}

// Never truncate a committed index. Close the AEAD stream (including its final tag) before fsync.
private fun replaceFile(target:File,write:(OutputStream)->Unit){
    val dir=target.parentFile!!
    val tmp=File.createTempFile(".write-",".part",dir)
    try{
        tmp.outputStream().use{out->
            write(object:FilterOutputStream(out){
                override fun write(b:ByteArray,off:Int,len:Int)=out.write(b,off,len)
                override fun close()=flush()
            })
            out.fd.sync()
        }
        Os.rename(tmp.path,target.path)
    }finally{tmp.delete()}
}

internal class NeedSpace:IOException()
internal class MissingSource:IOException()

/** The phone key wraps a random streaming key. Only the latter is ever present in app memory.
 * No generated replacement is accepted for an existing vault. Workers need access after boot.
 */
internal class Vault(private val root:File){
    constructor(context:Context):this(context.filesDir)
    private val dir=File(root,"vault-v1")
    private val legacy=AtomicFile(File(root,"aliva-library.json"))
    private val oldDocs=File(root,"documents")
    val documents=File(dir,"documents")
    val index=File(dir,"library.enc")
    private lateinit var cipher:StreamingAead
    private val keyContext="dev.aliva.archive.key.v1".toByteArray()

    private fun unlock(folder:File,create:Boolean):StreamingAead {
        val alias="dev.aliva.archive.v1"
        val keys=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val key=keys.getKey(alias,null) as? SecretKey ?: run {
            check(create && !keys.containsAlias(alias))
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
                init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setKeySize(256)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
        val file=File(folder,"key.wrap")
        val aes=Cipher.getInstance("AES/GCM/NoPadding")
        if(create){
            val raw=ByteArray(32).also{SecureRandom().nextBytes(it)}
            try{
                aes.init(Cipher.ENCRYPT_MODE,key)
                aes.updateAAD(keyContext)
                check(aes.iv.size==12)
                val wrapped=aes.iv+aes.doFinal(raw)
                replaceFile(file){it.write(wrapped)}
            }finally{raw.fill(0)}
        }
        check(file.length()==60L)
        val wrapped=file.readBytes()
        aes.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,wrapped,0,12))
        aes.updateAAD(keyContext)
        return streaming(aes.doFinal(wrapped,12,48))
    }

    fun original(name:String):File { require(safeName(name));return File(documents,name) }
    private fun aad(file:File)=("aliva.v1/"+when(file.parentFile?.name){
        "documents"->"original/"
        "vault-v1",".vault-staging"->"index/"
        else->"temporary/"
    }+file.name).toByteArray()
    fun read(file:File):InputStream{
        val input=file.inputStream()
        return try{cipher.newDecryptingStream(input,aad(file))}catch(e:Exception){input.close();throw e}
    }
    fun channel(file:File):java.nio.channels.SeekableByteChannel{
        val raw=file.inputStream().channel
        return try{cipher.newSeekableDecryptingChannel(raw,aad(file))}catch(e:Exception){raw.close();throw e}
    }
    fun write(file:File,block:(OutputStream)->Unit){
        replaceFile(file){out->cipher.newEncryptingStream(out,aad(file)).use(block)}
        if(file.parentFile==documents)syncDirectory(documents)
    }
    private val credentialContext="aliva.v1/recognition-token".toByteArray()
    fun sealToken(value:String):String{
        val out=ByteArrayOutputStream()
        cipher.newEncryptingStream(out,credentialContext).use{it.write(value.toByteArray())}
        return android.util.Base64.encodeToString(out.toByteArray(),android.util.Base64.NO_WRAP)
    }
    fun openToken(value:String):String{
        val bytes=android.util.Base64.decode(value,android.util.Base64.NO_WRAP)
        return cipher.newDecryptingStream(bytes.inputStream(),credentialContext).bufferedReader().use{it.readText()}
    }
    fun save(bytes:ByteArray){
        write(index){it.write(bytes)}
        // A failure after rename must not roll back associated originals in the caller.
        runCatching{syncDirectory(dir)}
    }

    private fun oldFiles():List<File> = if(oldDocs.exists())checkNotNull(oldDocs.listFiles()).toList() else emptyList()

    fun open(space:Long?=null,checkpoint:(String)->Unit={}):Library = synchronized(migrationLock){
        val stage=File(root,".vault-staging")
        val hasOld=legacy.baseFile.exists() || File(root,"aliva-library.json.bak").exists()
        if(!dir.exists()){
            val files=oldFiles()
            if(!hasOld && (files.isNotEmpty() || File(root,".vault-created").exists()))throw MissingSource()
            // Staging is disposable only while the intact legacy source is still authoritative.
            if(stage.exists()){check(hasOld || !File(stage,"documents").listFiles().orEmpty().any());check(stage.deleteRecursively())}
            val bytes=if(hasOld)legacy.openRead().use{it.readBytes()}else """{"documents":[],"tasks":[],"groups":[]}""".toByteArray()
            val library=json.decodeFromString<Library>(bytes.decodeToString(throwOnInvalidSequence=true))
            if(!files.all{it.isFile && safeName(it.name)} || !files.map{it.name}.toSet().containsAll(library.sourceFiles()))throw MissingSource()
            val needed=files.sumOf{it.length()+it.length()/1024+4096}+bytes.size*2L+2L*1024*1024
            if((space ?: root.usableSpace)<needed)throw NeedSpace()
            val stagedDocs=File(stage,"documents")
            check(stagedDocs.mkdirs())
            cipher=unlock(stage,true)
            for(source in files){
                val dest=File(stagedDocs,source.name)
                write(dest){out->source.inputStream().use{it.copyTo(out,65536)}}
                check(sha256(read(dest))==sha256(source.inputStream()))
                checkpoint("original")
            }
            val stagedIndex=File(stage,index.name)
            write(stagedIndex){it.write(bytes)}
            cipher=unlock(stage,false)
            check(read(stagedIndex).use{it.readBytes()}.contentEquals(bytes))
            syncDirectory(stagedDocs);syncDirectory(stage)
            checkpoint("verified")
            Os.rename(stage.path,dir.path)
            syncDirectory(root)
            checkpoint("published")
        }
        cipher=unlock(dir,false)
        val bytes=read(index).use{it.readBytes()}
        val library=json.decodeFromString<Library>(bytes.decodeToString(throwOnInvalidSequence=true))
        if(!documents.isDirectory || library.sourceFiles().any{!original(it).isFile})throw MissingSource()
        val marker=File(root,".vault-created")
        if(!marker.exists()){replaceFile(marker){it.write(1)};syncDirectory(root)}
        if(hasOld){
            check(legacy.openRead().use{it.readBytes()}.contentEquals(bytes))
            val remaining=oldFiles()
            // Also covers restart after a crash between publication and cleanup.
            for(file in remaining)check(sha256(file.inputStream())==sha256(read(original(file.name))))
            for(file in remaining){check(file.delete());checkpoint("cleanup")}
            oldDocs.delete()
            legacy.delete()
            check(!legacy.baseFile.exists())
            syncDirectory(root)
        }
        library
    }
    companion object {private val migrationLock=Any()}
}
