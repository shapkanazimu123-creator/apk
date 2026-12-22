package com.example.skyline

import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class LauncherActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var pager: ViewPager
    private lateinit var dots: PageDots
    private lateinit var dockBar: LinearLayout
    private lateinit var overlayLayer: FrameLayout

    private var allApps: List<AppEntry> = emptyList()
    private var dockIds: List<String> = emptyList()
    private var topInset = 0
    private val overlays = ArrayList<FrameLayout>()
    private val bg = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("skyline", MODE_PRIVATE) }

    private val categoryOrder = listOf(
        "Общение", "Игры", "Музыка и видео", "Фото", "Продуктивность",
        "Навигация", "Новости", "Утилиты", "Другое"
    )

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            reload()
        }
    }

    private val gestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
            ): Boolean {
                val last = (pager.adapter?.count ?: 1) - 1
                if (e1 != null && overlays.isEmpty() &&
                    velocityY > 1200 &&
                    abs(velocityY) > abs(velocityX) * 1.5f &&
                    e2.y - e1.y > dp(100) &&
                    pager.currentItem < last
                ) {
                    showSpotlight()
                }
                return false
            }
        })
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
            false

        buildSkeleton()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(pkgReceiver, filter)

        reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(pkgReceiver)
        } catch (_: Exception) {
        }
        bg.shutdown()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            hideKeyboard()
            closeAllOverlays()
            if (::pager.isInitialized) pager.setCurrentItem(0, true)
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            overlays.isNotEmpty() -> popOverlay()
            pager.currentItem != 0 -> pager.setCurrentItem(0, true)
            else -> Unit // лаунчер не закрывается кнопкой «назад»
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------ skeleton

    private fun buildSkeleton() {
        root = FrameLayout(this)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        pager = ViewPager(this)
        pager.setPageTransformer(false, ViewPager.PageTransformer { page, position ->
            page.alpha = 1f - 0.6f * min(abs(position), 1f)
        })
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                dots.selected = position
            }
        })
        content.addView(pager, LinearLayout.LayoutParams(MATCH, 0, 1f))

        dots = PageDots(this)
        content.addView(dots, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        val pill = TextView(this).apply {
            text = "Поиск"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(7), dp(18), dp(7))
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            background = rounded(0x40000000, dpf(18f))
            setOnClickListener { showSpotlight() }
            pressScale()
        }
        content.addView(pill, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(2)
            bottomMargin = dp(10)
        })

        dockBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            weightSum = 4f
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = rounded(0x44FFFFFF, dpf(30f))
        }
        content.addView(dockBar, LinearLayout.LayoutParams(MATCH, dp(90)).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(8)
        })

        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        overlayLayer = FrameLayout(this)
        root.addView(overlayLayer, FrameLayout.LayoutParams(MATCH, MATCH))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInset = bars.top
            content.setPadding(0, bars.top, 0, bars.bottom)
            overlayLayer.setPadding(0, 0, 0, ime.bottom)
            insets
        }

        setContentView(root)
    }

    // ------------------------------------------------------------------ data

    private fun reload() {
        bg.execute {
            val apps = AppRepository.load(this)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                allApps = apps
                dockIds = loadDock()
                pager.doOnLayout {
                    buildPages()
                    buildDock()
                }
            }
        }
    }

    private fun loadDock(): List<String> {
        val saved = prefs.getString("dock", null)
        val ids = if (saved != null) {
            saved.split("|").filter { it.isNotEmpty() }
        } else {
            AppRepository.defaultDock(this, allApps)
        }
        return ids.filter { id -> allApps.any { it.id == id } }.take(4)
    }

    private fun saveDock(ids: List<String>) {
        dockIds = ids
        prefs.edit().putString("dock", ids.joinToString("|")).apply()
        buildPages()
        buildDock()
    }

    private fun addToDock(app: AppEntry) {
        if (dockIds.size >= 4) {
            toast("Док заполнен — сначала уберите одно приложение")
            return
        }
        saveDock(dockIds + app.id)
    }

    private fun removeFromDock(app: AppEntry) {
        saveDock(dockIds - app.id)
    }

    // ------------------------------------------------------------------ pages

    private fun buildPages() {
        val h = pager.height
        if (h <= 0) {
            pager.postDelayed({ buildPages() }, 100)
            return
        }
        val cols = 4
        val rows = max(3, h / dp(98))
        val pageApps = allApps.filter { it.id !in dockIds }

        val pages = ArrayList<View>()
        var idx = 0
        var pageIndex = 0
        while (idx < pageApps.size || pageIndex == 0) {
            val first = pageIndex == 0
            val r = if (first) rows - 1 else rows
            val per = cols * r
            val chunk = pageApps.subList(idx, min(pageApps.size, idx + per))

            val grid = GridPage(this, cols, r)
            chunk.forEach { grid.addView(makeIconCell(it, true, 60)) }

            if (first) {
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(buildClockWidget(), LinearLayout.LayoutParams(MATCH, h / rows))
                col.addView(grid, LinearLayout.LayoutParams(MATCH, 0, 1f))
                pages += col
            } else {
                pages += grid
            }
            idx += per
            pageIndex++
        }
        pages += buildLibraryPage()

        val keep = if (pager.adapter != null) pager.currentItem else 0
        pager.adapter = ViewsAdapter(pages)
        pager.offscreenPageLimit = pages.size
        pager.setCurrentItem(min(keep, pages.size - 1), false)
        dots.count = pages.size
        dots.selected = pager.currentItem
    }

    private fun buildDock() {
        dockBar.removeAllViews()
        for (id in dockIds) {
            val app = allApps.firstOrNull { it.id == id } ?: continue
            dockBar.addView(makeIconCell(app, false, 60), LinearLayout.LayoutParams(0, MATCH, 1f))
        }
    }

    private fun buildClockWidget(): View {
        val holder = FrameLayout(this).apply { setPadding(dp(16), dp(6), dp(16), dp(6)) }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0x33FFFFFF, dpf(22f))
            setPadding(dp(22), dp(4), dp(22), dp(4))
        }
        val time = TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "h:mm"
            textSize = 38f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
        }
        val date = TextClock(this).apply {
            format24Hour = "EEEE, d MMMM"
            format12Hour = "EEEE, d MMMM"
            textSize = 14f
            setTextColor(0xCCFFFFFF.toInt())
        }
        card.addView(time, LinearLayout.LayoutParams(WRAP, WRAP))
        card.addView(date, LinearLayout.LayoutParams(WRAP, WRAP))
        holder.addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
        return holder
    }

    // ------------------------------------------------------------------ app library

    private fun buildLibraryPage(): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(TextView(this).apply {
            text = "Библиотека приложений"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setShadowLayer(dpf(3f), 0f, dpf(1f), 0x66000000)
            setPadding(dp(24), dp(12), dp(24), dp(8))
        }, LinearLayout.LayoutParams(MATCH, WRAP))

        val screenW = resources.displayMetrics.widthPixels
        val cardW = (screenW - dp(32)) / 2
        val grid = GridLayout(this).apply {
            columnCount = 2
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        val groups = allApps.groupBy { it.category }
        for (cat in categoryOrder) {
            val list = groups[cat] ?: continue
            val lp = GridLayout.LayoutParams().apply {
                width = cardW
                height = WRAP
            }
            grid.addView(buildCategoryCard(cat, list, cardW), lp)
        }
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid)
        }
        page.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return page
    }

    private fun buildCategoryCard(cat: String, list: List<AppEntry>, cardW: Int): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val panelSize = cardW - dp(16)
        val cell = panelSize / 2
        val icon = (cell * 0.62f).toInt()

        val panel = GridLayout(this).apply {
            columnCount = 2
            minimumHeight = panelSize
            background = rounded(0x40FFFFFF, dpf(22f))
            setOnClickListener { showFolder(cat, list) }
            pressScale()
        }
        list.take(4).forEach { app ->
            val fl = FrameLayout(this)
            val iv = ImageView(this)
            fl.addView(iv, FrameLayout.LayoutParams(icon, icon, Gravity.CENTER))
            IconLoader.load(this, app, icon, iv)
            fl.setOnClickListener { launch(app, iv) }
            fl.pressScale()
            val lp = GridLayout.LayoutParams().apply {
                width = cell
                height = cell
            }
            panel.addView(fl, lp)
        }
        outer.addView(panel, LinearLayout.LayoutParams(panelSize, WRAP))
        outer.addView(TextView(this).apply {
            text = cat
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(dpf(2f), 0f, dpf(1f), 0x99000000.toInt())
            setPadding(0, dp(6), 0, 0)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        return outer
    }

    // ------------------------------------------------------------------ icon cell

    private fun makeIconCell(app: AppEntry, withLabel: Boolean, iconDp: Int): View {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val sizePx = dp(iconDp)
        val iv = ImageView(this)
        cell.addView(iv, LinearLayout.LayoutParams(sizePx, sizePx))
        IconLoader.load(this, app, sizePx, iv)

        if (withLabel) {
            val tv = TextView(this).apply {
                text = app.label
                setTextColor(Color.WHITE)
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setShadowLayer(dpf(2f), 0f, dpf(1f), 0x99000000.toInt())
                setPadding(dp(4), dp(6), dp(4), 0)
            }
            cell.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        cell.setOnClickListener { launch(app, iv) }
        cell.setOnLongClickListener {
            it.haptic()
            showContextMenu(cell, app)
            true
        }
        cell.pressScale()
        return cell
    }

    private fun launch(app: AppEntry, from: View? = null) {
        hideKeyboard()
        closeAllOverlays()
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            if (from != null && from.width > 0) {
                val opts = ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.width, from.height)
                startActivity(intent, opts.toBundle())
            } else {
                startActivity(intent)
            }
        } catch (e: Exception) {
            toast("Не удалось открыть «${app.label}»")
        }
    }

    private fun startActivitySafe(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            toast("Не удалось выполнить действие")
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ overlays

    private fun pushOverlay(dim: Int): FrameLayout {
        val ov = FrameLayout(this)
        ov.setBackgroundColor(dim)
        ov.isClickable = true
        ov.alpha = 0f
        overlayLayer.addView(ov, FrameLayout.LayoutParams(MATCH, MATCH))
        ov.animate().alpha(1f).setDuration(180).start()
        overlays += ov
        applyBlur()
        return ov
    }

    private fun popOverlay() {
        val ov = overlays.removeLastOrNull() ?: return
        hideKeyboard()
        ov.animate().alpha(0f).setDuration(150).withEndAction {
            overlayLayer.removeView(ov)
        }.start()
        applyBlur()
    }

    private fun closeAllOverlays() {
        overlays.clear()
        overlayLayer.removeAllViews()
        applyBlur()
    }

    private fun applyBlur() {
        if (Build.VERSION.SDK_INT < 31) return
        content.setRenderEffect(
            if (overlays.isNotEmpty())
                RenderEffect.createBlurEffect(30f, 30f, Shader.TileMode.CLAMP)
            else null
        )
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    // ------------------------------------------------------------------ folder

    private fun showFolder(title: String, apps: List<AppEntry>) {
        val ov = pushOverlay(0x66000000)
        ov.setOnClickListener { popOverlay() }

        val screen = resources.displayMetrics
        val panelW = screen.widthPixels - dp(40)
        val cellW = (panelW - dp(24)) / 4
        val cellH = dp(98)
        val rowsCount = (apps.size + 3) / 4
        val scrollH = min(rowsCount * cellH, (screen.heightPixels * 0.6f).toInt())

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xB0383840.toInt(), dpf(36f))
            setPadding(dp(12), dp(16), dp(12), dp(16))
            isClickable = true
        }
        panel.addView(TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }, LinearLayout.LayoutParams(MATCH, WRAP))

        val grid = GridLayout(this).apply { columnCount = 4 }
        apps.forEach { app ->
            val lp = GridLayout.LayoutParams().apply {
                width = cellW
                height = cellH
            }
            grid.addView(makeIconCell(app, true, 56), lp)
        }
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH, scrollH))

        ov.addView(panel, FrameLayout.LayoutParams(panelW, WRAP, Gravity.CENTER))
        panel.scaleX = 0.85f
        panel.scaleY = 0.85f
        panel.alpha = 0f
        panel.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    // ------------------------------------------------------------------ context menu

    private fun showContextMenu(anchor: View, app: AppEntry) {
        val ov = pushOverlay(0x55000000)
        ov.setOnClickListener { popOverlay() }

        val iconView = (anchor as? ViewGroup)?.getChildAt(0) ?: anchor
        val loc = IntArray(2)
        iconView.getLocationInWindow(loc)

        // Увеличенная копия иконки над затемнением
        val copy = ImageView(this)
        (iconView as? ImageView)?.let { copy.setImageDrawable(it.drawable) }
        ov.addView(copy, FrameLayout.LayoutParams(iconView.width, iconView.height).apply {
            leftMargin = loc[0]
            topMargin = loc[1]
        })
        copy.animate().scaleX(1.12f).scaleY(1.12f).setDuration(180).start()

        val menuW = dp(240)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xF0262628.toInt(), dpf(14f))
            isClickable = true
        }

        fun addItem(title: String, color: Int, action: () -> Unit) {
            if (card.childCount > 0) {
                card.addView(View(this).apply { setBackgroundColor(0x33FFFFFF) },
                    LinearLayout.LayoutParams(MATCH, 1))
            }
            val tv = TextView(this).apply {
                text = title
                setTextColor(color)
                textSize = 16f
                setPadding(dp(16), dp(13), dp(16), dp(13))
                setOnClickListener {
                    popOverlay()
                    action()
                }
            }
            card.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        addItem("Информация о приложении", Color.WHITE) {
            startActivitySafe(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}"))
            )
        }
        if (app.id in dockIds) {
            addItem("Убрать из дока", Color.WHITE) { removeFromDock(app) }
        } else {
            addItem("Добавить в док", Color.WHITE) { addToDock(app) }
        }
        if (!app.isSystem) {
            addItem("Удалить приложение", 0xFFFF453A.toInt()) {
                startActivitySafe(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
            }
        }

        card.measure(
            View.MeasureSpec.makeMeasureSpec(menuW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val menuH = card.measuredHeight
        val screen = resources.displayMetrics
        val x = (loc[0] + iconView.width / 2 - menuW / 2)
            .coerceIn(dp(12), screen.widthPixels - menuW - dp(12))
        var y = loc[1] + iconView.height + dp(14)
        if (y + menuH > screen.heightPixels - dp(24)) {
            y = loc[1] - menuH - dp(14)
        }
        ov.addView(card, FrameLayout.LayoutParams(menuW, WRAP).apply {
            leftMargin = x
            topMargin = max(y, dp(24))
        })
        card.alpha = 0f
        card.scaleX = 0.9f
        card.scaleY = 0.9f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
    }

    // ------------------------------------------------------------------ spotlight

    private fun showSpotlight() {
        if (overlays.isNotEmpty()) return
        val ov = pushOverlay(0x80000000.toInt())
        ov.setOnClickListener { popOverlay() }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16) + topInset, dp(16), 0)
        }
        val et = EditText(this).apply {
            hint = "Поиск"
            setHintTextColor(0x99FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 17f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = rounded(0x40FFFFFF, dpf(14f))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
        }
        col.addView(et, LinearLayout.LayoutParams(MATCH, WRAP))

        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(results)
        }
        col.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(12) })
        ov.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        var current: List<AppEntry> = emptyList()
        fun refresh(q: String) {
            results.removeAllViews()
            val query = q.trim()
            current = if (query.isEmpty()) allApps
            else allApps.filter { it.label.contains(query, ignoreCase = true) }
            current.take(40).forEach { results.addView(makeResultRow(it)) }
        }
        et.doAfterTextChanged { refresh(it?.toString().orEmpty()) }
        et.setOnEditorActionListener { _, _, _ ->
            current.firstOrNull()?.let { launch(it) }
            true
        }
        refresh("")

        et.requestFocus()
        et.post {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun makeResultRow(app: AppEntry): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val size = dp(44)
        val iv = ImageView(this)
        row.addView(iv, LinearLayout.LayoutParams(size, size).apply { rightMargin = dp(14) })
        IconLoader.load(this, app, size, iv)
        row.addView(TextView(this).apply {
            text = app.label
            textSize = 17f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.setOnClickListener { launch(app, iv) }
        row.setOnLongClickListener {
            it.haptic()
            showContextMenu(row, app)
            true
        }
        return row
    }

    // ------------------------------------------------------------------ adapter

    private class ViewsAdapter(private val views: List<View>) : PagerAdapter() {
        override fun getCount() = views.size
        override fun isViewFromObject(view: View, obj: Any) = view === obj
        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val v = views[position]
            container.addView(v)
            return v
        }

        override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
            container.removeView(obj as View)
        }
    }
}
