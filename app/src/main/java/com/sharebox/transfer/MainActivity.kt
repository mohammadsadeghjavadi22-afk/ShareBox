package com.sharebox.transfer

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.Inet4Address
import java.security.SecureRandom
import java.util.Locale

private const val PORT = 45454
private val Navy = Color(0xFF050509)
private val Panel = Color(0xFF10131C)
private val Purple = Color(0xFF8B5CF6)
private val Lavender = Color(0xFFB7A1FF)
private val NeonBlue = Color(0xFF168BFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ShareBoxApp(this) }
    }
}

private data class PickedFile(val uri: Uri, val name: String, val size: Long)

@Composable
private fun ShareBoxApp(context: Context) {
    var files by remember { mutableStateOf(listOf<PickedFile>()) }
    var ip by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var receiverPin by remember { mutableStateOf(newPin()) }
    var receiverOn by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var status by remember { mutableStateOf("برای شروع، ارسال یا دریافت را انتخاب کن.") }
    var server by remember { mutableStateOf<ServerSocket?>(null) }
    var history by remember { mutableStateOf(listOf<String>()) }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch(Dispatchers.IO) {
            val picked = uris.map { uri ->
                try {
                    context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                PickedFile(uri, displayName(context, uri), fileSize(context, uri))
            }
            withContext(Dispatchers.Main) {
                files = picked
                status = if (picked.isEmpty()) "انتخاب فایل لغو شد." else "${picked.size} فایل برای ارسال انتخاب شد."
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { try { server?.close() } catch (_: Exception) {} }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary=Purple, secondary=NeonBlue, background=Navy, surface=Panel, onSurface=Color.White)) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF11101B), Navy, Color(0xFF020204))))) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp, vertical=14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(54.dp).background(Brush.linearGradient(listOf(NeonBlue, Purple)), RoundedCornerShape(18.dp)), contentAlignment=Alignment.Center) {
                        Icon(Icons.Default.Share, null, tint=Color.White, modifier=Modifier.size(31.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("ShareBox", fontSize=28.sp, fontWeight=FontWeight.ExtraBold, color=Color.White)
                        Text("انتقال سریع • امن • بدون اینترنت", fontSize=12.sp, color=Color.LightGray)
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text("ارسال و دریافت", fontSize=21.sp, fontWeight=FontWeight.Bold, color=Color.White)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    ActionCard("انتخاب فایل", "چند فایل هم‌زمان", Icons.Default.FolderOpen, Modifier.weight(1f)) { picker.launch(arrayOf("*/*")) }
                    ActionCard(if(receiverOn) "توقف دریافت" else "دریافت فایل", "آماده‌سازی گوشی", Icons.Default.Download, Modifier.weight(1f)) {
                        if (!receiverOn) {
                            receiverPin = newPin()
                            scope.launch(Dispatchers.IO) {
                                try {
                                    val ss = ServerSocket(PORT)
                                    withContext(Dispatchers.Main) {
                                        server = ss; receiverOn = true
                                        ip = localIp(context).orEmpty()
                                        status = "آماده دریافت؛ IP و کد اتصال را به فرستنده بده."
                                    }
                                    while (!ss.isClosed) {
                                        val socket = ss.accept()
                                        try {
                                            val incomingNames = receiveBatch(context, socket, receiverPin) { fraction, message ->
                                                scope.launch(Dispatchers.Main) { progress = fraction; status = message }
                                            }
                                            withContext(Dispatchers.Main) {
                                                status = "دریافت ${incomingNames.size} فایل کامل شد."
                                                history = (incomingNames.map { "دریافت: $it" } + history).take(20)
                                                progress = 1f
                                            }
                                        } catch (e: Exception) {
                                            withContext(Dispatchers.Main) { status = "اتصال رد شد یا انتقال ناموفق بود: ${e.message ?: "خطا"}" }
                                        } finally { try { socket.close() } catch (_: Exception) {} }
                                    }
                                } catch (e: Exception) {
                                    withContext(Dispatchers.Main) {
                                        receiverOn = false
                                        if (e !is java.net.SocketException) status = "خطای دریافت: ${e.message}"
                                    }
                                }
                            }
                        } else {
                            try { server?.close() } catch (_: Exception) {}
                            server = null; receiverOn = false; status = "حالت دریافت متوقف شد."
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Card(colors=CardDefaults.cardColors(containerColor=Panel), shape=RoundedCornerShape(22.dp), modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(17.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Icon(Icons.Default.Wifi, null, tint=Lavender)
                            Spacer(Modifier.width(8.dp))
                            Text("اتصال محلی بدون اینترنت", fontWeight=FontWeight.Bold, fontSize=17.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("هر دو گوشی باید به یک Wi‑Fi یا هات‌اسپات وصل باشند. اینترنت لازم نیست.", color=Color.LightGray, fontSize=13.sp)
                        if (receiverOn) {
                            Spacer(Modifier.height(10.dp))
                            Text("آدرس این گوشی: ${ip.ifBlank { "IP پیدا نشد" }}", color=Lavender, fontWeight=FontWeight.Bold)
                            Text("درگاه: $PORT", color=Color.LightGray, fontSize=12.sp)
                            Text("کد اتصال: $receiverPin", color=Color(0xFF86EFAC), fontSize=22.sp, fontWeight=FontWeight.ExtraBold)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Card(colors=CardDefaults.cardColors(containerColor=Panel), shape=RoundedCornerShape(22.dp), modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(17.dp)) {
                        Text("ارسال به گوشی گیرنده", fontWeight=FontWeight.Bold, fontSize=17.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(value=ip, onValueChange={ip=it}, modifier=Modifier.fillMaxWidth(), label={Text("IP گیرنده")}, placeholder={Text("مثلاً 192.168.43.1")}, singleLine=true)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(value=pin, onValueChange={pin=it.filter(Char::isDigit).take(6)}, modifier=Modifier.fillMaxWidth(), label={Text("کد اتصال گیرنده")}, singleLine=true)
                        Spacer(Modifier.height(10.dp))
                        Text("فایل‌های انتخاب‌شده: ${files.size}", color=Lavender, fontWeight=FontWeight.SemiBold)
                        files.take(5).forEach { Text("• ${it.name}  ${formatSize(it.size)}", color=Color.LightGray, fontSize=12.sp) }
                        if (files.size > 5) Text("و ${files.size-5} فایل دیگر...", color=Color.Gray, fontSize=12.sp)
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick={
                                if (files.isEmpty()) picker.launch(arrayOf("*/*"))
                                else if (ip.isBlank() || pin.length != 6) status="IP و کد شش‌رقمی گیرنده را وارد کن."
                                else {
                                    sending=true; progress=0f; status="در حال اتصال به گیرنده..."
                                    val chosen=files
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            sendBatch(context, chosen, ip.trim(), pin) { fraction ->
                                                scope.launch(Dispatchers.Main) { progress=fraction; status="در حال ارسال فایل‌ها..." }
                                            }
                                            withContext(Dispatchers.Main) {
                                                status="ارسال ${chosen.size} فایل کامل شد."
                                                history=(chosen.map{"ارسال: ${it.name}"}+history).take(20)
                                                progress=1f
                                            }
                                        } catch(e:Exception) {
                                            withContext(Dispatchers.Main) { status="ارسال ناموفق: ${e.message ?: "اتصال برقرار نشد"}" }
                                        } finally { withContext(Dispatchers.Main) { sending=false } }
                                    }
                                }
                            },
                            enabled=!sending,
                            modifier=Modifier.fillMaxWidth(),
                            colors=ButtonDefaults.buttonColors(containerColor=Purple)
                        ) {
                            Icon(Icons.Default.Send, null); Spacer(Modifier.width(8.dp))
                            Text(if(sending) "در حال ارسال..." else "ارسال ${files.size} فایل")
                        }
                        if (sending || progress > 0f) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(progress={progress}, modifier=Modifier.fillMaxWidth(), color=Lavender)
                            Text("${(progress*100).toInt()}٪", color=Lavender, modifier=Modifier.align(Alignment.End))
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Card(colors=CardDefaults.cardColors(containerColor=Color(0xFF211B3B)), shape=RoundedCornerShape(18.dp), modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("وضعیت انتقال", color=Lavender, fontWeight=FontWeight.Bold)
                        Spacer(Modifier.height(6.dp)); Text(status, color=Color.White, fontSize=13.sp)
                    }
                }
                if (history.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Card(colors=CardDefaults.cardColors(containerColor=Panel), shape=RoundedCornerShape(18.dp), modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("تاریخچه اخیر", fontWeight=FontWeight.Bold, modifier=Modifier.weight(1f))
                                TextButton(onClick={history= emptyList()}) { Text("پاک‌کردن") }
                            }
                            history.forEach { Text("• $it", color=Color.LightGray, fontSize=12.sp, modifier=Modifier.padding(vertical=3.dp)) }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text("ShareBox • نسخه آزمایشی 1.1", color=Color.Gray, fontSize=11.sp)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ActionCard(title:String, subtitle:String, icon:androidx.compose.ui.graphics.vector.ImageVector, modifier:Modifier, onClick:()->Unit) {
    Card(onClick=onClick, modifier=modifier.height(142.dp), colors=CardDefaults.cardColors(containerColor=Panel), shape=RoundedCornerShape(24.dp), border=androidx.compose.foundation.BorderStroke(1.dp, NeonBlue.copy(alpha=.28f))) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement=Arrangement.Center, horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.size(58.dp).background(Brush.linearGradient(listOf(NeonBlue.copy(alpha=.30f), Purple.copy(alpha=.30f))), CircleShape), contentAlignment=Alignment.Center) {
                Icon(icon, null, tint=NeonBlue, modifier=Modifier.size(29.dp))
            }
            Spacer(Modifier.height(9.dp)); Text(title, fontWeight=FontWeight.Bold, color=Color.White, fontSize=14.sp)
            Text(subtitle, fontSize=10.sp, color=Color.LightGray)
        }
    }
}

private fun newPin():String = (100000 + SecureRandom().nextInt(900000)).toString()
private fun localIp(context:Context):String? {
    return try {
        val cm=context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net=cm.activeNetwork ?: return null
        val lp:LinkProperties=cm.getLinkProperties(net) ?: return null
        lp.linkAddresses.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }?.address?.hostAddress
    } catch(_:Exception){ null }
}

private fun displayName(context:Context, uri:Uri):String = try {
    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst()) it.getString(0) else "ShareBox-file"
    } ?: "ShareBox-file"
} catch(_:Exception){"ShareBox-file"}

private fun fileSize(context:Context, uri:Uri):Long = try {
    context.contentResolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use {
        if(it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
    } ?: -1L
} catch(_:Exception){-1L}

private fun formatSize(bytes:Long):String = if(bytes<0) "اندازه نامشخص" else String.format(Locale.US,"%.1f MB",bytes/1048576.0)

private suspend fun sendBatch(context:Context, files:List<PickedFile>, host:String, pin:String, onProgress:(Float)->Unit)=withContext(Dispatchers.IO) {
    Socket().use { socket ->
        socket.connect(java.net.InetSocketAddress(host,PORT),8000)
        socket.soTimeout=120000
        val out=DataOutputStream(socket.getOutputStream())
        val input=DataInputStream(socket.getInputStream())
        out.writeUTF(pin); out.flush()
        if(!input.readBoolean()) throw IllegalStateException("کد اتصال اشتباه است")
        out.writeInt(files.size)
        val total=files.sumOf { if(it.size>0) it.size else 0L }.coerceAtLeast(1L)
        var sentAll=0L
        files.forEach { file ->
            out.writeUTF(file.name.take(180))
            out.writeLong(file.size)
            context.contentResolver.openInputStream(file.uri).use { stream ->
                requireNotNull(stream) { "خواندن ${file.name} ممکن نیست" }
                val buf=ByteArray(64*1024)
                while(true) {
                    val n=stream.read(buf); if(n<0) break
                    out.write(buf,0,n); sentAll+=n
                    if(total>1) onProgress((sentAll.toFloat()/total).coerceIn(0f,1f))
                }
            }
            out.flush()
        }
        out.flush()
    }
}

private suspend fun receiveBatch(context:Context, socket:Socket, expectedPin:String, onProgress:(Float,String)->Unit):List<String> = withContext(Dispatchers.IO) {
    socket.soTimeout=120000
    val input=DataInputStream(socket.getInputStream())
    val out=DataOutputStream(socket.getOutputStream())
    val entered=input.readUTF()
    val accepted=entered==expectedPin
    out.writeBoolean(accepted); out.flush()
    if(!accepted) throw SecurityException("کد اتصال معتبر نیست")
    val count=input.readInt()
    if(count !in 1..100) throw IllegalArgumentException("تعداد فایل‌ها نامعتبر است")
    val names=mutableListOf<String>()
    repeat(count) { index ->
        val name=input.readUTF().substringAfterLast('/').take(180).ifBlank{"ShareBox-file"}
        val size=input.readLong()
        if(size < -1L) throw IllegalArgumentException("اندازه فایل نامعتبر است")
        val values=ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME,name)
            put(MediaStore.Downloads.MIME_TYPE,"application/octet-stream")
            if(Build.VERSION.SDK_INT>=29) put(MediaStore.Downloads.IS_PENDING,1)
        }
        val uri=context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)
            ?: throw IllegalStateException("ساخت فایل مقصد ممکن نشد")
        try {
            context.contentResolver.openOutputStream(uri,"w").use { output ->
                requireNotNull(output)
                val buf=ByteArray(64*1024); var got=0L
                while(size<0L || got<size) {
                    val wanted=if(size>=0L) minOf(buf.size.toLong(),size-got).toInt() else buf.size
                    val n=input.read(buf,0,wanted); if(n<0) break
                    output.write(buf,0,n); got+=n
                    val part=if(size>0) got.toFloat()/size else 0f
                    onProgress((index+part)/count,"دریافت فایل ${index+1} از $count: $name")
                }
                output.flush()
                if(size>=0L && got!=size) throw IllegalStateException("انتقال فایل ناقص بود")
            }
            if(Build.VERSION.SDK_INT>=29) {
                val done=ContentValues().apply { put(MediaStore.Downloads.IS_PENDING,0) }
                context.contentResolver.update(uri,done,null,null)
            }
            names.add(name)
        } catch(e:Exception) {
            context.contentResolver.delete(uri,null,null); throw e
        }
    }
    names
}
