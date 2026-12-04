package com.portraitcoach.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation

@Composable
fun AiSketchSettings(config: AiSketchConfig, onSave: (AiSketchConfig)->Unit, onClose: ()->Unit) {
    var endpoint by remember { mutableStateOf(config.endpoint) }
    var token by remember { mutableStateOf(config.token) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest=onClose,title={Text("Seedream 手绘接口")},text={
        Column {
            Text("使用火山引擎 Seedream 5.0 Flash。这里填本项目后端地址；方舟 API Key 在电脑启动脚本中输入，手机只填自设的后端访问令牌。")
            OutlinedTextField(value=endpoint,onValueChange={endpoint=it},label={Text("接口完整地址")},placeholder={Text("https://你的域名/v1/sketch")},singleLine=true,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(value=token,onValueChange={token=it},label={Text("后端访问令牌")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
            Text("只有点击“上传并生成 AI 手绘”时，才向该服务发送裁剪后的样图。AI 生成可能产生费用。")
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }
    },confirmButton={TextButton(onClick={
        val next=AiSketchConfig(endpoint.trim(),token.trim())
        try { next.validate(); onSave(next) } catch(e:IllegalArgumentException) { error=e.message }
    }) {Text("保存")}},dismissButton={TextButton(onClick=onClose) {Text("取消")}})
}
