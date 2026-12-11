
package com.sharebox.transfer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ShareBoxApp()
        }
    }
}

@Composable
fun ShareBoxApp() {
    var selectedFile by remember { mutableStateOf("هنوز فایلی انتخاب نشده") }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            selectedFile = uri.lastPathSegment ?: "فایل انتخاب شد"
        }
    }

    MaterialTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0B1020)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "ShareBox",
                    fontSize = 34.sp,
                    color = Color(0xFF70A5FF)
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "انتقال آسان فایل بین دستگاه‌ها",
                    color = Color.White
                )

                Spacer(modifier = Modifier.height(36.dp))

                Button(
                    onClick = {
                        picker.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF526DFF)
                    )
                ) {
                    Text("انتخاب فایل")
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = selectedFile,
                    color = Color.LightGray
                )

                Spacer(modifier = Modifier.height(28.dp))

                Text(
                    text = "نسخه آزمایشی 1.5",
                    color = Color.Gray,
                    fontSize = 12.sp
                )
            }
        }
    }
}
