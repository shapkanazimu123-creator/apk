package com.example.skyline

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import java.util.Locale

data class AppEntry(
    val label: String,
    val component: ComponentName,
    val category: String,
    val isSystem: Boolean
) {
    val pkg: String get() = component.packageName
    val id: String get() = component.flattenToString()
}

object AppRepository {

    fun load(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { ri ->
                val ai = ri.activityInfo
                AppEntry(
                    label = ri.loadLabel(pm).toString(),
                    component = ComponentName(ai.packageName, ai.name),
                    category = categoryOf(ai.applicationInfo),
                    isSystem = (ai.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    private fun categoryOf(info: ApplicationInfo): String = when (info.category) {
        ApplicationInfo.CATEGORY_SOCIAL -> "Общение"
        ApplicationInfo.CATEGORY_GAME -> "Игры"
        ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> "Музыка и видео"
        ApplicationInfo.CATEGORY_IMAGE -> "Фото"
        ApplicationInfo.CATEGORY_NEWS -> "Новости"
        ApplicationInfo.CATEGORY_MAPS -> "Навигация"
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Продуктивность"
        else ->
            if ((info.flags and ApplicationInfo.FLAG_SYSTEM) != 0) "Утилиты" else "Другое"
    }

    /** Телефон, сообщения, браузер, камера — как в доке iPhone. */
    fun defaultDock(context: Context, apps: List<AppEntry>): List<String> {
        val pm = context.packageManager
        val intents = listOf(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:")),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        )
        val result = mutableListOf<String>()
        for (i in intents) {
            val ri = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) ?: continue
            val match = apps.firstOrNull { it.pkg == ri.activityInfo.packageName } ?: continue
            if (match.id !in result) result += match.id
        }
        if (result.isEmpty()) result += apps.take(4).map { it.id }
        return result
    }
}
