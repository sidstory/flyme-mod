package com.smice.flymemod

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ThemeUnlimitedFeatures() {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
        BasicText("主题试用", style = MiuixTheme.textStyles.body1.copy(
            color = MiuixTheme.colorScheme.onSurface))
        BasicText("阻止主题试用到期恢复，支持已下载试用主题的混搭，保留主动切换主题功能。",
            modifier = Modifier.padding(top = 6.dp, bottom = 20.dp),
            style = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurfaceVariantSummary))
        BasicText("字体试用", style = MiuixTheme.textStyles.body1.copy(
            color = MiuixTheme.colorScheme.onSurface))
        BasicText("阻止字体试用到期恢复，保留主动切换字体功能。",
            modifier = Modifier.padding(top = 6.dp, bottom = 20.dp),
            style = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurfaceVariantSummary))
        BasicText("在 LSPosed 中启用 Flyme Mod，并勾选“主题美化”作用域。更新后需重启主题美化应用生效。",
            style = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurfaceVariantSummary))
    }
}
