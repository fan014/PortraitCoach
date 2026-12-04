package com.portraitcoach.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

enum class OutlineStyle(val title: String) { DASHED("虚线"), SOLID("实线"), DOTTED("点线") }
data class OutlineAppearance(val style: OutlineStyle = OutlineStyle.DASHED,
    val opacity: Float = .8f, val width: Float = 1.5f, val white: Boolean = false, val details: Boolean = true) {
    init { require(opacity in 0f..1f && width in .5f..4f) }
}

@Composable
fun OutlineControls(value: OutlineAppearance, onChange: (OutlineAppearance) -> Unit, enabled: Boolean = true) {
    Text("轮廓线条", style=MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlineStyle.entries.forEach { style ->
            FilterChip(selected=value.style==style,onClick={onChange(value.copy(style=style))},enabled=enabled,label={Text(style.title)})
        }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        FilterChip(selected=!value.white,onClick={onChange(value.copy(white=false))},enabled=enabled,label={Text("黑色")})
        FilterChip(selected=value.white,onClick={onChange(value.copy(white=true))},enabled=enabled,label={Text("白色")})
    }
    Text("不透明度 ${(value.opacity*100).toInt()}%",style=MaterialTheme.typography.labelMedium)
    Slider(value=value.opacity,onValueChange={onChange(value.copy(opacity=it))},enabled=enabled,valueRange=0f..1f)
    Text("线条粗细 ${"%.1f".format(java.util.Locale.ROOT,value.width)}",style=MaterialTheme.typography.labelMedium)
    Slider(value=value.width,onValueChange={onChange(value.copy(width=it))},enabled=enabled,valueRange=.5f..4f)
    Row {
        Text("衣服细节线",Modifier.weight(1f))
        Switch(checked=value.details,onCheckedChange={onChange(value.copy(details=it))},enabled=enabled)
    }
}
