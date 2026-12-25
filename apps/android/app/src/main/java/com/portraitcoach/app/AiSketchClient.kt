package com.portraitcoach.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** App gateway token only. Provider keys belong on the gateway, never in the APK. */
data class AiSketchConfig(val endpoint: String = "", val token: String = "") {
    fun validate() {
        val url=runCatching { URI(endpoint) }.getOrNull()
        require(url!=null && url.host!=null && url.userInfo==null && url.fragment==null && url.rawQuery==null &&
            (url.scheme=="https" || (url.scheme=="http" && url.host in setOf("127.0.0.1","localhost")))) {
            "请填写 HTTPS 接口完整地址，本机调试可用 http://127.0.0.1:8787/v1/sketch"
        }
        require(token.isNotBlank() && token.none { it=='\r' || it=='\n' }) { "手绘会话无效" }
    }
}
data class AiSketchResult(val sketch: Bitmap, val lines: List<PersonLine>)
internal data class ReviewSketch(val image: AiSketchResult, val frame: CropFrame)

internal suspend fun sketchSession(context: android.content.Context): AiSketchConfig {
    val base = BuildConfig.API_ORIGIN
    val prefs = context.getSharedPreferences("business-search", android.content.Context.MODE_PRIVATE)
    val key = "guest:$base"
    val secret = installationSecret(prefs.getString(key, null)) {
        prefs.edit().putString(key, it).apply()
    }
    return issueSketchSession(base, secret, BusinessHttpTransport())
}

internal suspend fun issueSketchSession(base: String, secret: String, transport: BusinessTransport): AiSketchConfig {
    safeServiceUrl(base)
    val response = transport.request("POST", "$base/v1/sessions", secret, null, null)
    require(response.status == 201) { "无法建立手绘会话，请稍后再试" }
    return AiSketchConfig("$base/v1/sketch", JSONObject(response.body).getString("access_token"))
        .also { it.validate() }
}

object AiSketchClient {
    suspend fun generate(config: AiSketchConfig, image: Bitmap): AiSketchResult = withContext(Dispatchers.IO) {
        config.validate()
        val stream=ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.JPEG,90,stream)
        val bytes=stream.toByteArray()
        require(bytes.size<=5_500_000) { "图片过大，请先裁剪" }
        val body=JSONObject().put("version",1).put("image_base64",Base64.encodeToString(bytes,Base64.NO_WRAP)).toString().toByteArray()
        val connection=URI(config.endpoint).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod="POST"
            connection.instanceFollowRedirects=false
            connection.connectTimeout=15_000; connection.readTimeout=210_000
            connection.doOutput=true
            connection.setRequestProperty("Content-Type","application/json")
            connection.setRequestProperty("Authorization","Bearer ${config.token}")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status=connection.responseCode
            require(status==200) {
                when(status) {
                    401,403 -> "手绘会话已失效，请重试"
                    413 -> "图片过大，请缩小后重试"
                    422 -> "AI 结果不是干净线稿，或图片无法处理；请重新生成"
                    429 -> "服务繁忙或今日额度已用完，请稍后再试"
                    502,503 -> "AI 服务尚未配置好或模型调用失败，请检查后端"
                    504 -> "AI 生成超时，未自动重试"
                    else -> "AI 接口返回 $status，请检查地址和协议"
                }
            }
            val output=ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer=ByteArray(8192)
                while(true) {
                    val count=input.read(buffer); if(count<0) break
                    require(output.size()+count<=12_000_000) { "AI 返回数据过大" }
                    output.write(buffer,0,count)
                }
            }
            val data=JSONObject(output.toString("UTF-8"))
            require(data.getInt("version")==1) { "AI 接口版本不支持" }
            val array=data.getJSONArray("person_lines")
            require(array.length() in 1..256) { "AI 结构线过多或为空" }
            var total=0
            val paths=(0 until array.length()).map { i ->
                val line=array.getJSONObject(i); val points=line.getJSONArray("points")
                total+=points.length()
                require(points.length() in 2..4096 && total<=65_536) { "AI 结构线过于复杂" }
                PersonLine((0 until points.length()).map { n ->
                    val p=points.getJSONObject(n)
                    GuidePoint(p.getDouble("x").toFloat(),p.getDouble("y").toFloat())
                },line.optBoolean("closed"),line.optBoolean("detail"))
            }
            require(paths.any { !it.detail }) { "AI 未返回主体结构" }
            val encoded=data.getString("sketch_base64")
            require(encoded.length<=10_000_000) { "AI 手绘图过大" }
            val decoded=Base64.decode(encoded,Base64.DEFAULT)
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(decoded,0,decoded.size,bounds)
            require(bounds.outWidth>0 && bounds.outHeight>0 && bounds.outWidth.toLong()*bounds.outHeight<=4_000_000) { "AI 手绘图尺寸不正确" }
            require(kotlin.math.abs((bounds.outWidth.toFloat()/bounds.outHeight)/(image.width.toFloat()/image.height)-1)<.02f) { "AI 改变了画幅比例，请重新生成" }
            val bitmap=BitmapFactory.decodeByteArray(decoded,0,decoded.size) ?: error("AI 手绘图无法解码")
            AiSketchResult(bitmap,paths)
        } finally { connection.disconnect() }
    }
}
