package com.portraitcoach.app

import androidx.compose.material3.*
import androidx.compose.runtime.Composable

@Composable
fun AiSketchSettings(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Seedream 云端手绘") },
        text = {
            Text("已使用项目服务器，无需填写地址或令牌。默认使用本地轮廓。只有点击上传并生成手绘后，项目服务器才会将裁剪图发送给火山方舟。每次生成都可能收费。")
        },
        confirmButton = { TextButton(onClick = onClose) { Text("知道了") } },
    )
}
