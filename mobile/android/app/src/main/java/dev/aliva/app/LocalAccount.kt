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

    val hasPin get()=prefs.contains("pinVerifier")
    val biometric get()=prefs.getBoolean("biometric",false)
    val timeout get()=prefs.getInt("lockMinutes",1).takeIf{it in listOf(1,5,15)} ?: 1
    fun setTimeout(minutes:Int){
        require(minutes in listOf(1,5,15))
        prefs.edit().putInt("lockMinutes",minutes).apply()
    }
    fun enableBiometric(enabled:Boolean){check(exists);prefs.edit().putBoolean("biometric",enabled).apply()}

    // A copy of the preferences alone must not permit checking all six-digit PINs.
    private fun verifier(pin:String,salt:ByteArray,create:Boolean):ByteArray{
        val alias="dev.aliva.pin.v1"
        val keys=java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val key=keys.getKey(alias,null) ?: run{
            check(create)
            val props=android.security.keystore.KeyGenParameterSpec.Builder(alias,android.security.keystore.KeyProperties.PURPOSE_SIGN)
                .setDigests(android.security.keystore.KeyProperties.DIGEST_SHA256).build()
            javax.crypto.KeyGenerator.getInstance("HmacSHA256","AndroidKeyStore").run{init(props);generateKey()}
        }
        return javax.crypto.Mac.getInstance("HmacSHA256").run{init(key);doFinal(hash(pin,salt))}
    }
    fun setPin(password:String,pin:String?){
        require(verify(username,password)){"Проверьте пароль профиля"}
        val edit=prefs.edit().remove("attempts").remove("waitUntil")
        if(pin==null)edit.remove("pinSalt").remove("pinVerifier")
        else{
            require(pin.matches(Regex("[0-9]{6}")))
            val salt=ByteArray(16).also{SecureRandom().nextBytes(it)}
            edit.putString("pinSalt",Base64.encodeToString(salt,Base64.NO_WRAP))
                .putString("pinVerifier",Base64.encodeToString(verifier(pin,salt,true),Base64.NO_WRAP))
        }
        check(edit.commit())
    }
    val waitSeconds get()=((prefs.getLong("waitUntil",0)-System.currentTimeMillis()+999)/1000).coerceIn(0,900)
    fun verifyPin(pin:String):Boolean=synchronized(pinLock){
        if(!hasPin || waitSeconds>0 || !pin.matches(Regex("[0-9]{6}")))return false
        val salt=Base64.decode(prefs.getString("pinSalt",""),Base64.NO_WRAP)
        val match=MessageDigest.isEqual(verifier(pin,salt,false),Base64.decode(prefs.getString("pinVerifier",""),Base64.NO_WRAP))
        val failures=if(match)0 else prefs.getInt("attempts",0)+1
        val pause=if(failures<5)0L else minOf(900_000L,30_000L shl minOf(failures-5,5))
        check(prefs.edit().putInt("attempts",failures).putLong("waitUntil",System.currentTimeMillis()+pause).commit())
        match
    }
    companion object{private val pinLock=Any()}
}
