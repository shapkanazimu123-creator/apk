package com.example.skyline

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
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
import android.graphics.Bitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.drawToBitmap
import androidx.core.widget.doAfterTextChanged
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class LauncherActivity : Activity() {

    // ------------------------------------------------------------------ типы

    private enum class Mode { HOME, DOCK, FOLDER }

    private class Action(val title: String, val color: Int = Color.WHITE, val onClick: () -> Unit)

    private class Container(
        val list: MutableList<Item>,
        val grid: GridPage,
        val view: View,
        val cap: Int,
        val isDock: Boolean
    )

    private class Hit(val index: Int, val center: Boolean)

    private class DragState(
        val item: Item,
        val src: Container,
        val srcIndex: Int,
        val cell: View,
        val bmp: Bitmap?,
        val cellLeft: Int,
        val cellTop: Int,
        val w: Int,
        val h: Int,
        val startX: Float,
        val startY: Float
    ) {
        var lifted = false
        var floating: ImageView? = null
        lateinit var container: Container
        var ins = -1
        var pendingDisp = -2
        var candidate: Item? = null
        var active: Item? = null
        var activeView: View? = null
    }

    private class ViewsAdapter(val views: MutableList<View>) : PagerAdapter() {
        override fun getCount() = views.size
        override fun isViewFromObject(view: View, obj: Any) = view === obj
        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val v = views[position]
            (v.parent as? ViewGroup)?.removeView(v)
            container.addView(v)
            return v
        }

        override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
            container.removeView(obj as View)
        }

        override fun getItemPosition(obj: Any): Int {
            val i = views.indexOf(obj as View)
            return if (i >= 0) i else POSITION_NONE
        }
    }

    // ------------------------------------------------------------------ состояние

    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var pager: ViewPager
    private lateinit var dots: PageDots
    private lateinit var dockBar: FrameLayout
    private lateinit var overlayLayer: FrameLayout
    private lateinit var dragLayer: FrameLayout
    private lateinit var doneBtn: TextView
    private lateinit var adapter: ViewsAdapter

    private val cols = 4
    private var rows = 5
    private var allApps: List<AppEntry> = emptyList()
    private var appMap: Map<String, AppEntry> = emptyMap()
    private var hidden: MutableSet<String> = HashSet()
    private var secret: MutableSet<String> = HashSet()
    private val visibleApps: List<AppEntry> get() = allApps.filter { it.id !in secret }
    private var layout = HomeLayout(mutableListOf<MutableList<Item>>(mutableListOf()), mutableListOf())

    private val pageContainers = ArrayList<Container>()
    private var dockContainer: Container? = null
    private val pageViews = ArrayList<View>()

    private var topInset = 0
    private var editMode = false
    private var drag: DragState? = null
    private var needCancel = false
    private var pageSwitching = false
    private var lastX = 0f
    private var lastY = 0f
    private var edgeDir = 0
    private var jiggle: ValueAnimator? = null
    private var folderTimer: Runnable? = null
    private var reorderTimer: Runnable? = null

    private val overlays = ArrayList<FrameLayout>()
    private val mainHandler = Handler(Looper.getMainLooper())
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

    private val edgeRun = Runnable { switchPage(edgeDir) }

    private val gestures by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
            ): Boolean {
                val last = (pager.adapter?.count ?: 1) - 1
                if (e1 != null && overlays.isEmpty() && !editMode && drag == null &&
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

    // ------------------------------------------------------------------ жизненный цикл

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
        stopJiggle()
        bg.shutdown()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            hideKeyboard()
            closeAllOverlays()
            if (editMode) exitEditMode()
            if (::pager.isInitialized) pager.setCurrentItem(0, true)
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            overlays.isNotEmpty() -> popOverlay()
            editMode -> exitEditMode()
            pager.currentItem != 0 -> pager.setCurrentItem(0, true)
            else -> Unit
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastX = ev.rawX
        lastY = ev.rawY
        val d = drag
        if (d != null) {
            if (needCancel) {
                needCancel = false
                val c = MotionEvent.obtain(ev)
                c.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(c)
                c.recycle()
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!d.lifted &&
                        hypot(ev.rawX - d.startX, ev.rawY - d.startY) > dp(10)
                    ) {
                        lift()
                    }
                    if (d.lifted) onDragMove(ev.rawX, ev.rawY)
                }
                MotionEvent.ACTION_UP -> endDrag(ev.rawX, ev.rawY, false)
                MotionEvent.ACTION_CANCEL -> endDrag(ev.rawX, ev.rawY, true)
            }
            return true
        }
        gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------ каркас

    private fun buildSkeleton() {
        root = FrameLayout(this)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        pager = ViewPager(this)
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                dots.selected = position
            }

            // Во время прокрутки страницы кэшируются как текстуры — листание плавнее
            override fun onPageScrollStateChanged(state: Int) {
                val type = if (state == ViewPager.SCROLL_STATE_IDLE) View.LAYER_TYPE_NONE
                else View.LAYER_TYPE_HARDWARE
                for (i in 0 until pager.childCount) pager.getChildAt(i).setLayerType(type, null)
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
            setOnClickListener { if (!editMode) showSpotlight() }
            pressScale()
        }
        content.addView(pill, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(2)
            bottomMargin = dp(10)
        })

        dockBar = FrameLayout(this).apply {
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

        doneBtn = TextView(this).apply {
            text = "Готово"
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = rounded(0x66000000, dpf(18f))
            visibility = View.GONE
            setOnClickListener { exitEditMode() }
        }
        root.addView(doneBtn, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(40)
            rightMargin = dp(16)
        })

        dragLayer = FrameLayout(this)
        root.addView(dragLayer, FrameLayout.LayoutParams(MATCH, MATCH))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInset = bars.top
            content.setPadding(0, bars.top, 0, bars.bottom)
            overlayLayer.setPadding(0, 0, 0, ime.bottom)
            (doneBtn.layoutParams as FrameLayout.LayoutParams).topMargin = bars.top + dp(8)
            doneBtn.requestLayout()
            insets
        }

        setContentView(root)
    }

    // ------------------------------------------------------------------ данные

    private fun reload() {
        bg.execute {
            val apps = AppRepository.load(this)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (drag != null) return@runOnUiThread
                allApps = apps
                appMap = apps.associateBy { it.id }
                hidden = HashSet(prefs.getStringSet("hidden", emptySet()) ?: emptySet())
                secret = HashSet(prefs.getStringSet("secret", emptySet()) ?: emptySet())
                IconLoader.preload(this, apps, dp(60))
                layout = LayoutStore.load(prefs) ?: HomeLayout(
                    mutableListOf<MutableList<Item>>(mutableListOf()),
                    AppRepository.defaultDock(this, apps).map<String, Item> { AppItem(it) }
                        .toMutableList()
                )
                pager.doOnLayout { buildPages() }
            }
        }
    }

    private fun saveLayout() = LayoutStore.save(prefs, layout)

    private fun saveHidden() {
        prefs.edit().putStringSet("hidden", HashSet(hidden)).apply()
    }

    private fun saveSecret() {
        prefs.edit().putStringSet("secret", HashSet(secret)).apply()
    }

    private fun capOf(pageIndex: Int) = cols * (if (pageIndex == 0) rows - 1 else rows)

    /** Приводит раскладку в соответствие с установленными приложениями. */
    private fun reconcile() {
        fun clean(list: MutableList<Item>) {
            val iter = list.listIterator()
            while (iter.hasNext()) {
                val item = iter.next()
                when (item) {
                    is AppItem ->
                        if (item.appId !in appMap || item.appId in hidden ||
                            item.appId in secret
                        ) iter.remove()
                    is FolderItem -> {
                        item.apps.removeAll { id -> id !in appMap || id in secret }
                        when (item.apps.size) {
                            0 -> iter.remove()
                            1 -> iter.set(AppItem(item.apps[0]))
                        }
                    }
                }
            }
        }
        layout.pages.forEach { clean(it) }
        clean(layout.dock)
        if (layout.pages.isEmpty()) layout.pages.add(mutableListOf())

        while (layout.dock.size > 4) {
            layout.pages[0].add(layout.dock.removeAt(layout.dock.size - 1))
        }

        val used = HashSet<String>()
        fun collect(list: List<Item>) {
            list.forEach {
                when (it) {
                    is AppItem -> used.add(it.appId)
                    is FolderItem -> used.addAll(it.apps)
                }
            }
        }
        layout.pages.forEach { collect(it) }
        collect(layout.dock)

        for (app in allApps) {
            if (app.id in used || app.id in hidden || app.id in secret) continue
            val lastIdx = layout.pages.size - 1
            if (layout.pages[lastIdx].size >= capOf(lastIdx)) layout.pages.add(mutableListOf())
            layout.pages.last().add(AppItem(app.id))
        }
        normalizeLayout(true)
    }

    /** Переносит переполнение на следующие страницы; при желании убирает пустые страницы. */
    private fun normalizeLayout(removeEmpty: Boolean) {
        var i = 0
        while (i < layout.pages.size) {
            val p = layout.pages[i]
            val cap = capOf(i)
            while (p.size > cap) {
                if (i + 1 >= layout.pages.size) layout.pages.add(mutableListOf())
                layout.pages[i + 1].add(0, p.removeAt(p.size - 1))
            }
            i++
        }
        if (removeEmpty) {
            layout.pages.removeAll { it.isEmpty() }
            if (layout.pages.isEmpty()) layout.pages.add(mutableListOf())
        }
    }

    // ------------------------------------------------------------------ страницы

    private fun buildPages() {
        val h = pager.height
        if (h <= 0) {
            pager.postDelayed({ buildPages() }, 100)
            return
        }
        rows = max(3, h / dp(98))
        reconcile()

        pageContainers.clear()
        pageViews.clear()
        layout.pages.forEachIndexed { i, list ->
            val c = makePageContainer(i, list)
            pageContainers.add(c)
            pageViews.add(c.view)
        }
        pageViews.add(buildLibraryPage())

        val keep = if (pager.adapter != null) pager.currentItem else 0
        adapter = ViewsAdapter(pageViews)
        pager.adapter = adapter
        pager.offscreenPageLimit = 2
        pager.setCurrentItem(min(keep, pageViews.size - 1), false)

        buildDock()
        saveLayout()
        updateDots()
    }

    private fun updateDots() {
        dots.count = pageViews.size
        dots.selected = pager.currentItem
    }

    private fun makePageContainer(index: Int, list: MutableList<Item>): Container {
        val r = if (index == 0) rows - 1 else rows
        val grid = GridPage(this, cols, r)
        val view: View
        if (index == 0) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(buildClockWidget(), LinearLayout.LayoutParams(MATCH, pager.height / rows))
            col.addView(grid, LinearLayout.LayoutParams(MATCH, 0, 1f))
            view = col
        } else {
            view = grid
        }
        val c = Container(list, grid, view, cols * r, false)
        refill(c, -1, false)
        return c
    }

    private fun addEmptyPage() {
        val list = mutableListOf<Item>()
        layout.pages.add(list)
        val c = makePageContainer(layout.pages.size - 1, list)
        pageContainers.add(c)
        pageViews.add(pageViews.size - 1, c.view)
        adapter.notifyDataSetChanged()
        updateDots()
    }

    private fun buildDock() {
        dockBar.removeAllViews()
        val grid = GridPage(this, 4, 1)
        dockBar.addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
        val c = Container(layout.dock, grid, grid, 4, true)
        dockContainer = c
        refill(c, -1, false)
    }

    private fun gapFor(c: Container): Int {
        val d = drag
        return if (d != null && d.lifted && d.container === c) d.ins else -1
    }

    private fun refillAll(animate: Boolean) {
        pageContainers.forEach { refill(it, gapFor(it), animate) }
        dockContainer?.let { refill(it, gapFor(it), animate) }
    }

    /** Перерисовывает сетку; при animate плавно сдвигает ячейки на новые места. */
    private fun refill(c: Container, gapAt: Int, animate: Boolean) {
        val old = HashMap<Any, IntArray>()
        if (animate) {
            for (i in 0 until c.grid.childCount) {
                val v = c.grid.getChildAt(i)
                val tg = v.tag
                if (tg != null) old[tg] = intArrayOf(v.left, v.top)
            }
        }
        c.grid.removeAllViews()
        val mode = if (c.isDock) Mode.DOCK else Mode.HOME
        val n = c.list.size
        for (i in 0..n) {
            if (i == gapAt) c.grid.addView(View(this).apply { tag = "gap" })
            if (i < n) c.grid.addView(makeCell(c.list[i], mode))
        }
        if (animate && old.isNotEmpty()) {
            c.grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    c.grid.viewTreeObserver.removeOnPreDrawListener(this)
                    for (i in 0 until c.grid.childCount) {
                        val v = c.grid.getChildAt(i)
                        val o = v.tag?.let { old[it] } ?: continue
                        val dx = o[0] - v.left
                        val dy = o[1] - v.top
                        if (dx != 0 || dy != 0) {
                            v.translationX = dx.toFloat()
                            v.translationY = dy.toFloat()
                            v.animate().translationX(0f).translationY(0f).setDuration(200).start()
                        }
                    }
                    return true
                }
            })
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

    // ------------------------------------------------------------------ ячейка иконки

    private fun iconOf(cell: View): View {
        val content = (cell as ViewGroup).getChildAt(0) as ViewGroup
        val holder = content.getChildAt(0) as ViewGroup
        return holder.getChildAt(0)
    }

    private fun makeCell(item: Item, mode: Mode, extra: List<Action> = emptyList()): View {
        val wrap = FrameLayout(this)
        wrap.tag = item

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val size = dp(60)
        val holder = FrameLayout(this).apply { clipChildren = false }

        val iconView: View
        val label: String
        when (item) {
            is AppItem -> {
                val app = appMap[item.appId]
                val iv = ImageView(this)
                if (app != null) IconLoader.load(this, app, size, iv)
                iconView = iv
                label = app?.label ?: ""
            }
            is FolderItem -> {
                iconView = FolderIconView(this, item.apps.mapNotNull { appMap[it] })
                label = item.name
            }
        }
        holder.addView(iconView, FrameLayout.LayoutParams(size, size))
        if (editMode && mode != Mode.FOLDER) {
            holder.addView(
                makeBadge(item),
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.START).apply {
                    leftMargin = -dp(7)
                    topMargin = -dp(7)
                }
            )
        }
        content.addView(holder, LinearLayout.LayoutParams(size, size))

        if (mode != Mode.DOCK) {
            val tv = TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setShadowLayer(dpf(2f), 0f, dpf(1f), 0x99000000.toInt())
                setPadding(dp(4), dp(6), dp(4), 0)
            }
            content.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        wrap.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        if (mode == Mode.FOLDER) {
            val app = (item as? AppItem)?.let { appMap[it.appId] }
            wrap.setOnClickListener { app?.let { a -> launch(a, iconView) } }
            wrap.setOnLongClickListener { v ->
                v.haptic()
                app?.let { a -> showMenu(iconView, extra + appActions(a)) }
                true
            }
            wrap.pressScale()
        } else {
            wrap.setOnClickListener { onCellClick(item, iconView) }
            wrap.setOnLongClickListener { v ->
                beginDrag(v, item, false)
                true
            }
            attachEditTouch(wrap, item)
        }
        return wrap
    }

    private fun makeBadge(item: Item): View = TextView(this).apply {
        text = "−"
        setTextColor(Color.WHITE)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xE6707075.toInt())
        }
        setOnClickListener { confirmRemove(item) }
    }

    private fun onCellClick(item: Item, iconView: View) {
        when (item) {
            is AppItem -> if (!editMode) appMap[item.appId]?.let { launch(it, iconView) }
            is FolderItem -> openFolder(item)
        }
    }

    /** Эффект нажатия + в режиме правки перетаскивание после короткого удержания. */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachEditTouch(v: View, item: Item) {
        var sx = 0f
        var sy = 0f
        val start = Runnable { if (editMode && drag == null) beginDrag(v, item, true) }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX
                    sy = e.rawY
                    view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(100).start()
                    if (editMode) view.postDelayed(start, 140)
                }
                MotionEvent.ACTION_MOVE ->
                    if (abs(e.rawX - sx) > dp(8) || abs(e.rawY - sy) > dp(8)) {
                        view.removeCallbacks(start)
                    }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(start)
                    view.animate().scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(OvershootInterpolator(2.5f)).start()
                }
            }
            false
        }
    }

    // ------------------------------------------------------------------ режим правки

    private fun enterEditMode() {
        if (editMode) return
        editMode = true
        doneBtn.visibility = View.VISIBLE
        startJiggle()
        refillAll(false)
    }

    private fun exitEditMode() {
        if (!editMode) return
        editMode = false
        doneBtn.visibility = View.GONE
        stopJiggle()
        buildPages()
    }

    private fun startJiggle() {
        if (jiggle != null) return
        jiggle = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
            duration = 260
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                pageContainers.forEach { jiggleContainer(it, t) }
                dockContainer?.let { jiggleContainer(it, t) }
            }
            start()
        }
    }

    private fun jiggleContainer(c: Container, t: Float) {
        for (i in 0 until c.grid.childCount) {
            val v = c.grid.getChildAt(i)
            val tag = v.tag ?: continue
            if (tag == "gap") continue
            val phase = (System.identityHashCode(tag) % 7) * 0.9f
            v.rotation = 1.7f * sin(t + phase)
        }
    }

    private fun stopJiggle() {
        jiggle?.cancel()
        jiggle = null
        pageContainers.forEach { c ->
            for (i in 0 until c.grid.childCount) c.grid.getChildAt(i).rotation = 0f
        }
        dockContainer?.let { c ->
            for (i in 0 until c.grid.childCount) c.grid.getChildAt(i).rotation = 0f
        }
    }

    private fun confirmRemove(item: Item) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        val title: String
        when (item) {
            is AppItem -> {
                val app = appMap[item.appId] ?: return
                title = app.label
                opts.add("Убрать с экрана «Домой»" to { hideApp(item) })
                opts.add("Скрыть приложение" to { secretApp(app) })
                if (!app.isSystem) opts.add("Удалить приложение" to { uninstall(app) })
            }
            is FolderItem -> {
                title = item.name
                opts.add("Удалить папку (приложения останутся)" to { dissolveFolder(item) })
            }
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(opts.map { it.first }.toTypedArray()) { _, which -> opts[which].second() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun findContainer(item: Item): Container? {
        for (c in pageContainers) if (c.list.contains(item)) return c
        val d = dockContainer
        if (d != null && d.list.contains(item)) return d
        return null
    }

    private fun hideApp(item: AppItem) {
        findContainer(item)?.list?.remove(item)
        hidden.add(item.appId)
        saveHidden()
        saveLayout()
        refillAll(true)
    }

    private fun unhideApp(app: AppEntry) {
        hidden.remove(app.id)
        saveHidden()
        buildPages()
    }

    /** Полностью скрывает приложение: с экрана, из Библиотеки и из поиска. */
    private fun secretApp(app: AppEntry) {
        secret.add(app.id)
        saveSecret()
        closeAllOverlays()
        buildPages()
        Toast.makeText(
            this,
            "Приложение скрыто. Найти его можно внизу Библиотеки в разделе «Скрытые приложения».",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun unsecretApp(app: AppEntry) {
        secret.remove(app.id)
        saveSecret()
        closeAllOverlays()
        buildPages()
    }

    /** Системные приложения без root удаляются только с компьютера через ADB. */
    private fun copyAdbCommand(app: AppEntry) {
        val cmd = "adb shell pm uninstall -k --user 0 ${app.pkg}"
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("adb", cmd))
        Toast.makeText(
            this,
            "Команда скопирована. Вставьте её в терминал на компьютере (нужна отладка по USB).",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun dissolveFolder(folder: FolderItem) {
        val c = findContainer(folder) ?: return
        val idx = c.list.indexOf(folder)
        c.list.removeAt(idx)
        if (c.isDock) {
            folder.apps.forEach { layout.pages[0].add(AppItem(it)) }
        } else {
            c.list.addAll(idx, folder.apps.map { AppItem(it) })
        }
        saveLayout()
        buildPages()
    }

    private fun removeFromFolder(folder: FolderItem, appId: String) {
        val c = findContainer(folder) ?: return
        folder.apps.remove(appId)
        if (c.isDock) {
            layout.pages[0].add(AppItem(appId))
        } else {
            c.list.add(c.list.indexOf(folder) + 1, AppItem(appId))
        }
        closeAllOverlays()
        saveLayout()
        buildPages()
    }

    // ------------------------------------------------------------------ перетаскивание

    private fun beginDrag(cell: View, item: Item, immediate: Boolean) {
        if (drag != null) return
        val src = findContainer(item) ?: return
        val idx = src.list.indexOf(item)
        if (idx < 0) return
        val loc = IntArray(2)
        cell.getLocationOnScreen(loc)
        val bmp = try {
            if (cell.width > 0 && cell.height > 0) cell.drawToBitmap() else null
        } catch (e: Exception) {
            null
        }
        drag = DragState(
            item, src, idx, cell, bmp, loc[0], loc[1], cell.width, cell.height, lastX, lastY
        )
        needCancel = true
        cell.parent?.requestDisallowInterceptTouchEvent(true)
        cell.haptic()
        if (immediate) lift()
    }

    /** Иконка «поднимается» из сетки и начинает следовать за пальцем. */
    private fun lift() {
        val d = drag ?: return
        if (d.lifted) return
        d.lifted = true
        editMode = true
        doneBtn.visibility = View.VISIBLE
        startJiggle()

        val fv = ImageView(this)
        d.bmp?.let { fv.setImageBitmap(it) }
        fv.scaleX = 1.12f
        fv.scaleY = 1.12f
        fv.alpha = 0.92f
        dragLayer.addView(fv, FrameLayout.LayoutParams(d.w, d.h))
        d.floating = fv

        d.container = d.src
        d.src.list.removeAt(d.srcIndex)
        d.ins = d.srcIndex
        positionFloating(d, lastX, lastY)
        refillAll(false)
    }

    private fun positionFloating(d: DragState, x: Float, y: Float) {
        val fv = d.floating ?: return
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        fv.translationX = x - (d.startX - d.cellLeft) - rl[0]
        fv.translationY = y - (d.startY - d.cellTop) - rl[1]
    }

    private fun rect(v: View): Rect {
        val l = IntArray(2)
        v.getLocationOnScreen(l)
        return Rect(l[0], l[1], l[0] + v.width, l[1] + v.height)
    }

    private fun containerAt(x: Float, y: Float, d: DragState): Container? {
        val dock = dockContainer
        if (dock != null && rect(dockBar).contains(x.toInt(), y.toInt())) {
            return if (dock.list.size >= 4 && d.src !== dock) null else dock
        }
        val c = pageContainers.getOrNull(pager.currentItem) ?: return null
        val pr = rect(pager)
        val gr = rect(c.grid)
        if (x >= gr.left && x <= gr.right && y >= pr.top && y <= gr.bottom + dp(10)) return c
        return null
    }

    private fun hitTest(c: Container, x: Float, y: Float): Hit {
        val r = rect(c.grid)
        val cw = r.width().toFloat() / c.grid.cols
        val ch = r.height().toFloat() / c.grid.rows
        val col = ((x - r.left) / cw).toInt().coerceIn(0, c.grid.cols - 1)
        val row = ((y - r.top) / ch).toInt().coerceIn(0, c.grid.rows - 1)
        val cx = r.left + col * cw + cw / 2f
        val cy = r.top + row * ch + ch / 2f - dp(if (c.isDock) 0 else 8)
        val center = abs(x - cx) < cw * 0.27f && abs(y - cy) < ch * 0.27f
        return Hit(row * c.grid.cols + col, center)
    }

    /** Какому элементу списка соответствует отображаемая ячейка при пропуске (gap) на позиции gap. */
    private fun itemIndexAt(disp: Int, gap: Int): Int = when {
        gap < 0 -> disp
        disp == gap -> -1
        disp < gap -> disp
        else -> disp - 1
    }

    private fun cancelFolderTimer() {
        folderTimer?.let { mainHandler.removeCallbacks(it) }
        folderTimer = null
    }

    private fun cancelReorderTimer() {
        reorderTimer?.let { mainHandler.removeCallbacks(it) }
        reorderTimer = null
    }

    private fun clearFolderHighlight(d: DragState) {
        d.activeView?.let {
            it.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            it.background = null
        }
        d.activeView = null
        d.active = null
    }

    private fun findCell(c: Container, item: Item): View? {
        for (i in 0 until c.grid.childCount) {
            val v = c.grid.getChildAt(i)
            if (v.tag === item) return v
        }
        return null
    }

    private fun onDragMove(x: Float, y: Float) {
        val d = drag ?: return
        positionFloating(d, x, y)
        handleEdge(x)
        if (pageSwitching) return

        val c = containerAt(x, y, d)
        if (c == null) {
            cancelFolderTimer()
            d.candidate = null
            clearFolderHighlight(d)
            return
        }
        if (c !== d.container) {
            val old = d.container
            d.container = c
            d.ins = -1
            d.pendingDisp = -2
            cancelFolderTimer()
            cancelReorderTimer()
            d.candidate = null
            clearFolderHighlight(d)
            refill(old, -1, true)
        }

        val hit = hitTest(c, x, y)
        val disp = min(hit.index, c.list.size)
        val target = c.list.getOrNull(itemIndexAt(disp, d.ins))

        if (hit.center && target != null && d.item is AppItem && target !== d.item) {
            // палец над центром другой иконки: через паузу получится папка
            cancelReorderTimer()
            d.pendingDisp = -2
            if (d.candidate !== target) {
                cancelFolderTimer()
                clearFolderHighlight(d)
                d.candidate = target
                val r = Runnable {
                    if (drag === d && d.candidate === target) {
                        d.active = target
                        val v = findCell(c, target)
                        d.activeView = v
                        v?.let {
                            it.animate().scaleX(1.18f).scaleY(1.18f).setDuration(150).start()
                            it.background = rounded(0x40FFFFFF, dpf(18f))
                        }
                    }
                }
                folderTimer = r
                mainHandler.postDelayed(r, 420)
            }
        } else {
            cancelFolderTimer()
            d.candidate = null
            clearFolderHighlight(d)
            if (disp == d.ins) {
                cancelReorderTimer()
                d.pendingDisp = -2
            } else if (d.pendingDisp != disp) {
                d.pendingDisp = disp
                cancelReorderTimer()
                val r = Runnable {
                    if (drag === d && d.container === c && d.pendingDisp == disp) {
                        d.ins = disp
                        d.pendingDisp = -2
                        refill(c, disp, true)
                    }
                }
                reorderTimer = r
                mainHandler.postDelayed(r, 130)
            }
        }
    }

    private fun handleEdge(x: Float) {
        val w = resources.displayMetrics.widthPixels
        val dir = when {
            x < dp(34) -> -1
            x > w - dp(34) -> 1
            else -> 0
        }
        if (dir == edgeDir) return
        edgeDir = dir
        mainHandler.removeCallbacks(edgeRun)
        if (dir != 0) mainHandler.postDelayed(edgeRun, 550)
    }

    private fun switchPage(dir: Int) {
        val d = drag ?: return
        if (!d.lifted || dir == 0) return
        val target = pager.currentItem + dir
        if (target < 0) return
        if (target >= pageContainers.size) {
            if (target == pageContainers.size && layout.pages.last().isNotEmpty()) {
                addEmptyPage()
            } else {
                return
            }
        }
        val old = d.container
        d.container = pageContainers[target]
        d.ins = -1
        d.pendingDisp = -2
        cancelFolderTimer()
        cancelReorderTimer()
        d.candidate = null
        clearFolderHighlight(d)
        refill(old, -1, true)

        pageSwitching = true
        pager.setCurrentItem(target, true)
        mainHandler.postDelayed({
            pageSwitching = false
            edgeDir = 0
            if (drag != null) onDragMove(lastX, lastY)
        }, 450)
    }

    private fun defaultFolderName(a: AppItem, b: AppItem): String {
        val ca = appMap[a.appId]?.category
        val cb = appMap[b.appId]?.category
        return if (ca != null && ca == cb && ca != "Другое" && ca != "Утилиты") ca else "Папка"
    }

    private fun endDrag(x: Float, y: Float, cancelled: Boolean) {
        val d = drag ?: return
        drag = null
        mainHandler.removeCallbacks(edgeRun)
        edgeDir = 0
        cancelFolderTimer()
        cancelReorderTimer()
        d.floating?.let { dragLayer.removeView(it) }

        if (!d.lifted) {
            // долгое нажатие без движения — контекстное меню
            if (!cancelled) showItemMenu(d.cell, d.item)
            return
        }

        val c = d.container
        val folderTarget = if (cancelled) null else d.active
        val dragged = d.item
        if (folderTarget != null && dragged is AppItem && c.list.contains(folderTarget)) {
            when (folderTarget) {
                is FolderItem -> folderTarget.apps.add(dragged.appId)
                is AppItem -> {
                    val idx = c.list.indexOf(folderTarget)
                    c.list[idx] = FolderItem(
                        defaultFolderName(folderTarget, dragged),
                        mutableListOf(folderTarget.appId, dragged.appId)
                    )
                }
            }
        } else {
            var ins = if (d.ins < 0) c.list.size else min(d.ins, c.list.size)
            if (!cancelled && containerAt(x, y, d) === c) {
                ins = min(hitTest(c, x, y).index, c.list.size)
            }
            c.list.add(ins, dragged)
        }

        normalizeLayout(false)
        saveLayout()
        if (layout.pages.size != pageContainers.size) buildPages() else refillAll(true)
    }

    // ------------------------------------------------------------------ запуск и действия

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

    private fun uninstall(app: AppEntry) {
        startActivitySafe(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun appActions(app: AppEntry): List<Action> {
        val l = ArrayList<Action>()
        if (app.id in secret) {
            l.add(Action("Показать приложение") { unsecretApp(app) })
        } else {
            if (app.id in hidden) l.add(Action("Добавить на экран «Домой»") { unhideApp(app) })
            l.add(Action("Скрыть приложение") { secretApp(app) })
        }
        val infoTitle = if (app.isSystem) "Информация и отключение" else "Информация о приложении"
        l.add(Action(infoTitle) {
            startActivitySafe(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}"))
            )
        })
        if (app.isSystem) {
            l.add(Action("Скопировать команду удаления (ADB)") { copyAdbCommand(app) })
        } else {
            l.add(Action("Удалить приложение", 0xFFFF453A.toInt()) { uninstall(app) })
        }
        return l
    }

    private fun showItemMenu(cell: View, item: Item) {
        val actions = ArrayList<Action>()
        when (item) {
            is AppItem -> {
                actions.add(Action("Править экран «Домой»") { enterEditMode() })
                appMap[item.appId]?.let { actions.addAll(appActions(it)) }
            }
            is FolderItem -> {
                actions.add(Action("Переименовать") { renameFolder(item, null) })
                actions.add(Action("Править экран «Домой»") { enterEditMode() })
            }
        }
        showMenu(iconOf(cell), actions)
    }

    private fun renameFolder(folder: FolderItem, titleView: TextView?) {
        val et = EditText(this).apply {
            setText(folder.name)
            setSelection(text.length)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Название папки")
            .setView(et)
            .setPositiveButton("OK") { _, _ ->
                val n = et.text.toString().trim()
                if (n.isNotEmpty()) {
                    folder.name = n
                    titleView?.text = n
                    saveLayout()
                    refillAll(false)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ------------------------------------------------------------------ оверлеи

    private fun pushOverlay(dim: Int, blur: Boolean): FrameLayout {
        val ov = FrameLayout(this)
        ov.setBackgroundColor(dim)
        ov.isClickable = true
        ov.alpha = 0f
        if (blur) ov.contentDescription = "blur"
        overlayLayer.addView(ov, FrameLayout.LayoutParams(MATCH, MATCH))
        ov.animate().alpha(1f).setDuration(180).start()
        overlays.add(ov)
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
        val need = overlays.any { it.contentDescription == "blur" }
        content.setRenderEffect(
            if (need) RenderEffect.createBlurEffect(24f, 24f, Shader.TileMode.CLAMP) else null
        )
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    // ------------------------------------------------------------------ папка

    private fun openFolder(folder: FolderItem) {
        showFolderOverlay(folder.name, folder.apps.mapNotNull { appMap[it] }, folder)
    }

    private fun showFolderOverlay(title: String, apps: List<AppEntry>, folder: FolderItem?) {
        val ov = pushOverlay(0x66000000, true)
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
        val titleView = TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        if (folder != null) titleView.setOnClickListener { renameFolder(folder, titleView) }
        panel.addView(titleView, LinearLayout.LayoutParams(MATCH, WRAP))

        val grid = GridLayout(this).apply { columnCount = 4 }
        apps.forEach { app ->
            val extra = if (folder != null) {
                listOf(Action("Убрать из папки") { removeFromFolder(folder, app.id) })
            } else {
                emptyList<Action>()
            }
            val lp = GridLayout.LayoutParams().apply {
                width = cellW
                height = cellH
            }
            grid.addView(makeCell(AppItem(app.id), Mode.FOLDER, extra), lp)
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

    // ------------------------------------------------------------------ контекстное меню

    private fun showMenu(iconView: View, actions: List<Action>) {
        if (actions.isEmpty()) return
        val ov = pushOverlay(0x55000000, false)
        ov.setOnClickListener { popOverlay() }

        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        val loc = IntArray(2)
        iconView.getLocationOnScreen(loc)
        val left = loc[0] - rl[0]
        val top = loc[1] - rl[1]

        if (iconView.width > 0 && iconView.height > 0) {
            val copy = ImageView(this)
            try {
                copy.setImageBitmap(iconView.drawToBitmap())
            } catch (_: Exception) {
            }
            ov.addView(copy, FrameLayout.LayoutParams(iconView.width, iconView.height).apply {
                leftMargin = left
                topMargin = top
            })
            copy.animate().scaleX(1.12f).scaleY(1.12f).setDuration(180).start()
        }

        val menuW = dp(240)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xF0262628.toInt(), dpf(14f))
            isClickable = true
        }
        actions.forEachIndexed { i, a ->
            if (i > 0) {
                card.addView(
                    View(this).apply { setBackgroundColor(0x33FFFFFF) },
                    LinearLayout.LayoutParams(MATCH, 1)
                )
            }
            val tv = TextView(this).apply {
                text = a.title
                setTextColor(a.color)
                textSize = 16f
                setPadding(dp(16), dp(13), dp(16), dp(13))
                setOnClickListener {
                    popOverlay()
                    a.onClick()
                }
            }
            card.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        card.measure(
            View.MeasureSpec.makeMeasureSpec(menuW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val menuH = card.measuredHeight
        val screen = resources.displayMetrics
        val x = (left + iconView.width / 2 - menuW / 2)
            .coerceIn(dp(12), screen.widthPixels - menuW - dp(12))
        var y = top + iconView.height + dp(14)
        if (y + menuH > screen.heightPixels - dp(24)) y = top - menuH - dp(14)
        ov.addView(card, FrameLayout.LayoutParams(menuW, WRAP).apply {
            leftMargin = x
            topMargin = max(y, dp(24))
        })
        card.alpha = 0f
        card.scaleX = 0.9f
        card.scaleY = 0.9f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
    }

    // ------------------------------------------------------------------ Spotlight

    private fun showSpotlight() {
        if (overlays.isNotEmpty()) return
        val ov = pushOverlay(0x80000000.toInt(), true)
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
            current = if (query.isEmpty()) visibleApps
            else visibleApps.filter { it.label.contains(query, ignoreCase = true) }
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
            showMenu(iv, appActions(app))
            true
        }
        return row
    }

    // ------------------------------------------------------------------ библиотека приложений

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
        val groups = visibleApps.groupBy { it.category }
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

        val secretApps = allApps.filter { it.id in secret }
        if (secretApps.isNotEmpty()) {
            page.addView(TextView(this).apply {
                text = "Скрытые приложения (${secretApps.size})"
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = rounded(0x40000000, dpf(16f))
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setOnClickListener { showFolderOverlay("Скрытые приложения", secretApps, null) }
                pressScale()
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                leftMargin = dp(24)
                rightMargin = dp(24)
                bottomMargin = dp(8)
            })
        }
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
            setOnClickListener { showFolderOverlay(cat, list, null) }
            pressScale()
        }
        list.take(4).forEach { app ->
            val fl = FrameLayout(this)
            val iv = ImageView(this)
            fl.addView(iv, FrameLayout.LayoutParams(icon, icon, Gravity.CENTER))
            IconLoader.load(this, app, icon, iv)
            fl.setOnClickListener { launch(app, iv) }
            fl.setOnLongClickListener {
                it.haptic()
                showMenu(iv, appActions(app))
                true
            }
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
}
