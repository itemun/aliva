package dev.aliva.app

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.*

@Composable internal fun SecretField(value:String,label:String,pin:Boolean=false,change:(String)->Unit){
    OutlinedTextField(value,{if(!pin || it.length<=6 && it.all{ch->ch in '0'..'9'})change(it)},
        label={Text(label)},singleLine=true,modifier=Modifier.fillMaxWidth(),
        keyboardOptions=KeyboardOptions(keyboardType=if(pin)KeyboardType.NumberPassword else KeyboardType.Password),
        visualTransformation=PasswordVisualTransformation())
}

private const val STRONG=BiometricManager.Authenticators.BIOMETRIC_STRONG

@Composable internal fun BiometricButton(success:()->Unit){
    val activity=LocalContext.current as FragmentActivity
    val current by rememberUpdatedState(success)
    var message by remember{mutableStateOf("")}
    val prompt=remember(activity){
        BiometricPrompt(activity,object:BiometricPrompt.AuthenticationCallback(){
            override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult){current()}
            override fun onAuthenticationError(code:Int,text:CharSequence){message="Проверка отменена или недоступна. Можно войти по паролю."}
        })
    }
    DisposableEffect(prompt){onDispose{if(!activity.isChangingConfigurations)prompt.cancelAuthentication()}}
    if(BiometricManager.from(activity).canAuthenticate(STRONG)==BiometricManager.BIOMETRIC_SUCCESS){
        OutlinedButton({
            message=""
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("Открыть Aliva")
                .setAllowedAuthenticators(STRONG).setNegativeButtonText("Отмена").build())
        },Modifier.fillMaxWidth()){Text("Войти по биометрии")}
        if(message.isNotEmpty())Caption(message)
    }
}

@Composable fun SecurityPanel(lock:()->Unit){
    val c=LocalContext.current
    val account=remember{LocalAccount(c)}
    var minutes by remember{mutableIntStateOf(account.timeout)}
    var pin by remember{mutableStateOf(account.hasPin)}
    var bio by remember{mutableStateOf(account.biometric)}
    var action by remember{mutableStateOf("")}
    val available=BiometricManager.from(c).canAuthenticate(STRONG)==BiometricManager.BIOMETRIC_SUCCESS
    Panel{
        Eyebrow("Защита архива")
        Text("Данные зашифрованы",style=MaterialTheme.typography.titleMedium)
        Caption("Ключ хранится на этом телефоне. Удаление приложения удалит архив. Для переноса сохраните защищённую копию.")
        OutlinedButton({action="pin"},Modifier.fillMaxWidth()){Text(if(pin)"Изменить PIN" else "Настроить PIN")}
        if(pin)TextButton({action="remove"}){Text("Отключить PIN")}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Вход по биометрии",Modifier.weight(1f))
            Switch(bio,{if(it)action="bio" else{account.enableBiometric(false);bio=false}},enabled=available||bio)
        }
        if(!available)Caption("Защищённая биометрия недоступна. Проверьте настройки телефона.")
        Text("Блокировать после сворачивания")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            listOf(1,5,15).forEach{n->FilterChip(minutes==n,{account.setTimeout(n);minutes=n},{Text("$n мин")})}
        }
        TextButton(lock){Text("Заблокировать приложение")}
    }
    if(action.isNotEmpty())key(action){
        val scope=rememberCoroutineScope()
        var password by remember{mutableStateOf("")}
        var first by remember{mutableStateOf("")}
        var second by remember{mutableStateOf("")}
        var busy by remember{mutableStateOf(false)}
        var error by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={if(!busy)action=""},
            title={Text(when(action){"bio"->"Включить биометрию";"remove"->"Отключить PIN";else->"Новый PIN"})},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                SecretField(password,"Пароль профиля"){password=it}
                if(action=="pin"){
                    SecretField(first,"PIN · 6 цифр",true){first=it}
                    SecretField(second,"Повторите PIN",true){second=it}
                    if(second.length==6 && second!=first)Caption("PIN не совпадают")
                }
                if(action=="bio")Caption("Войти сможет любой человек, чья биометрия добавлена на этот телефон.")
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            }},
            confirmButton={TextButton({
                busy=true
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            if(action=="bio"){
                                require(account.verify(account.username,password))
                                account.enableBiometric(true)
                            }else account.setPin(password,first.takeIf{action=="pin"})
                        }
                        bio=account.biometric;pin=account.hasPin;action=""
                    }catch(e:Exception){error="Не удалось сохранить. Проверьте пароль профиля."}finally{busy=false}
                }
            },enabled=!busy && password.length>=8 && (action!="pin" || first.length==6 && first==second)){Text("Подтвердить")}},
            dismissButton={TextButton({action=""},enabled=!busy){Text("Отмена")}})
    }
}
