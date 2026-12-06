package dev.aliva.app

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class LocalAccount(context:Context){
    private val prefs=context.getSharedPreferences("aliva-local-account",Context.MODE_PRIVATE)
    val exists get()=prefs.contains("hash")
    val username get()=prefs.getString("username","")!!
    private fun hash(password:String,salt:ByteArray):ByteArray{
        val spec=PBEKeySpec(password.toCharArray(),salt,210000,256)
        return try{SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded}finally{spec.clearPassword()}
    }
    fun create(name:String,password:String){
        check(!exists); require(name.trim().length>=2 && password.length>=8)
        val salt=ByteArray(16).also{SecureRandom().nextBytes(it)}
        check(prefs.edit().putString("username",name.trim()).putString("salt",Base64.encodeToString(salt,Base64.NO_WRAP)).putString("hash",Base64.encodeToString(hash(password,salt),Base64.NO_WRAP)).commit())
    }
    fun verify(name:String,password:String):Boolean{
        if(name.trim()!=username || !exists)return false
        return MessageDigest.isEqual(hash(password,Base64.decode(prefs.getString("salt","")!!,Base64.NO_WRAP)),Base64.decode(prefs.getString("hash","")!!,Base64.NO_WRAP))
    }
}
