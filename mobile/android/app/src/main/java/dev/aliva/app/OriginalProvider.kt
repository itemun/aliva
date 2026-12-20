package dev.aliva.app

import android.content.*
import android.database.MatrixCursor
import android.net.Uri
import android.os.*
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.UUID

/** A seekable read-only descriptor for PdfRenderer and image decoders. No decrypted cache file. */
private val ioHandler by lazy { Handler(HandlerThread("Aliva originals").apply{start()}.looper) }

internal fun Store.descriptor(name:String):ParcelFileDescriptor{
    val source=vault.channel(vault.original(name))
    try{
        return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,object:ProxyFileDescriptorCallback(){
                override fun onGetSize():Long = try{source.size()}catch(e:Exception){throw ErrnoException("size",OsConstants.EIO)}
                override fun onRead(offset:Long,size:Int,data:ByteArray):Int{
                    try{
                        if(offset>=source.size())return 0
                        source.position(offset)
                        val buffer=ByteBuffer.wrap(data,0,size)
                        while(buffer.hasRemaining() && source.read(buffer)>0)continue
                        return buffer.position()
                    }catch(e:Exception){throw ErrnoException("read",OsConstants.EIO)}
                }
                override fun onRelease(){runCatching{source.close()}}
            },ioHandler)
    }catch(e:Exception){source.close();throw e}
}

/** Only an explicit "open original" can grant a reader a short-lived capability. */
class OriginalProvider:ContentProvider(){
    private data class Grant(val name:String,val mime:String,val expires:Long)
    companion object{
        private val grants=java.util.concurrent.ConcurrentHashMap<String,Grant>()
        fun share(c:Context,d:Document):Uri{
            val id=UUID.randomUUID().toString()
            grants[id]=Grant(d.filename,d.mime,SystemClock.elapsedRealtime()+300_000)
            val uri=Uri.parse("content://${c.packageName}.original/$id")
            val app=c.applicationContext
            Handler(Looper.getMainLooper()).postDelayed({
                grants.remove(id)
                app.revokeUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },300_000)
            return uri
        }
    }
    private fun grant(uri:Uri)=grants[uri.lastPathSegment ?: ""]?.takeIf{it.expires>SystemClock.elapsedRealtime()} ?: throw FileNotFoundException()
    override fun onCreate()=true
    override fun getType(uri:Uri)=grant(uri).mime
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException()
        return requireNotNull(context).app().store.descriptor(grant(uri).name)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):MatrixCursor{
        val item=grant(uri)
        val columns=projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns.toTypedArray()).apply{
            addRow(columns.map{when(it){
                OpenableColumns.DISPLAY_NAME->"Aliva."+item.name.substringAfterLast('.')
                OpenableColumns.SIZE->requireNotNull(context).app().store.vault.run{channel(original(item.name)).use{it.size()}}
                else->null
            }})
        }
    }
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=throw UnsupportedOperationException()
    override fun insert(uri:Uri,values:ContentValues?)=throw UnsupportedOperationException()
}
