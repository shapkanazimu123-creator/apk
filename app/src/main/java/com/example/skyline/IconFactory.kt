package com.example.skyline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Рисует иконки приложений в форме «сквиркла» (суперэллипс), как в iOS. */
object IconFactory {

    // Кэш ограничен по объёму памяти, а не по количеству иконок
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 12).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun peek(app: AppEntry, size: Int): Bitmap? = cache.get("${app.id}@$size")

    fun get(context: Context, app: AppEntry, size: Int): Bitmap {
        val key = "${app.id}@$size"
        cache.get(key)?.let { return it }
        val bmp = render(context, app, size)
        cache.put(key, bmp)
        return bmp
    }

    private fun squircle(size: Int): Path {
        val n = 5.0
        val r = size / 2.0
        val steps = 160
        val path = Path()
        for (i in 0..steps) {
            val t = 2.0 * Math.PI * i / steps
            val c = Math.cos(t)
            val s = Math.sin(t)
            val x = r + r * Math.signum(c) * Math.pow(Math.abs(c), 2.0 / n)
            val y = r + r * Math.signum(s) * Math.pow(Math.abs(s), 2.0 / n)
            if (i == 0) path.moveTo(x.toFloat(), y.toFloat())
            else path.lineTo(x.toFloat(), y.toFloat())
        }
        path.close()
        return path
    }

    private fun render(context: Context, app: AppEntry, size: Int): Bitmap {
        val pm = context.packageManager
        val drawable: Drawable = try {
            pm.getActivityIcon(app.component)
        } catch (e: Exception) {
            pm.defaultActivityIcon
        }

        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val path = squircle(size)

        canvas.save()
        canvas.clipPath(path)

        if (drawable is AdaptiveIconDrawable) {
            // Рисуем слои сами, чтобы не получить системную маску (круг и т.п.)
            val layer = (size * 1.5f).toInt()
            val off = -((layer - size) / 2)
            drawable.background?.let {
                it.setBounds(off, off, off + layer, off + layer)
                it.draw(canvas)
            }
            drawable.foreground?.let {
                it.setBounds(off, off, off + layer, off + layer)
                it.draw(canvas)
            }
        } else {
            canvas.drawColor(Color.WHITE)
            val pad = (size * 0.08f).toInt()
            drawable.setBounds(pad, pad, size - pad, size - pad)
            drawable.draw(canvas)
        }
        canvas.restore()

        // Тонкая светлая обводка для объёма
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = size / 60f
            color = 0x30FFFFFF
        }
        canvas.drawPath(path, stroke)
        return out
    }
}

/** Асинхронная загрузка иконок в ImageView. */
object IconLoader {
    private val pool: ExecutorService = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** Заранее рисует иконки в фоне, чтобы при открытии экрана они появлялись мгновенно. */
    fun preload(context: Context, apps: List<AppEntry>, sizePx: Int) {
        val appCtx = context.applicationContext
        apps.forEach { app -> pool.execute { IconFactory.get(appCtx, app, sizePx) } }
    }

    fun loadBitmap(context: Context, app: AppEntry, sizePx: Int, callback: (Bitmap) -> Unit) {
        val cached = IconFactory.peek(app, sizePx)
        if (cached != null) {
            callback(cached)
            return
        }
        val appCtx = context.applicationContext
        pool.execute {
            val bmp = IconFactory.get(appCtx, app, sizePx)
            main.post { callback(bmp) }
        }
    }

    fun load(context: Context, app: AppEntry, sizePx: Int, target: ImageView) {
        val appCtx = context.applicationContext
        target.tag = app.id
        val cached = IconFactory.peek(app, sizePx)
        if (cached != null) {
            target.setImageBitmap(cached)
            return
        }
        target.setImageDrawable(null)
        pool.execute {
            val bmp = IconFactory.get(appCtx, app, sizePx)
            main.post {
                if (target.tag == app.id) target.setImageBitmap(bmp)
            }
        }
    }
}
