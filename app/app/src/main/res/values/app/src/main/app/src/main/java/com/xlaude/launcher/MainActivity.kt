package com.xlaude.launcher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.min

data class AppInfo(
    val label: String,
    val pkg: String,
    val cn: ComponentName,
    val icon: Drawable
)

/** One home-screen page: lays children out on a fixed cols x rows grid. */
class PageLayout(ctx: Context, private val cols: Int, private val rows: Int) : ViewGroup(ctx) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        val cw = w / cols
        val ch = h / rows
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY)
            )
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = (r - l) / cols
        val ch = (b - t) / rows
        for (i in 0 until childCount) {
            val x = (i % cols) * cw
            val y = (i / cols) * ch
            getChildAt(i).layout(x, y, x + cw, y + ch)
        }
    }
}

/** Full-screen morph surface used for the iOS-style open/close zoom. */
class ZoomOverlay(ctx: Context, icon: Drawable) : FrameLayout(ctx) {
    var radius = 0f
    val img = ImageView(ctx)

    init {
        img.setImageDrawable(icon)
        img.scaleType = ImageView.ScaleType.FIT_CENTER
        addView(img, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
    }

    fun setProgress(t: Float) {
        val a = (min(1f, t * 2f) * 255).toInt()
        setBackgroundColor((a shl 24) or 0x1C1C1E)
        img.alpha = 1f - min(1f, t * 1.8f)
    }
}

class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var pager: ViewPager2
    private lateinit var dots: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var done: TextView

    private var apps: List<AppInfo> = emptyList()
    private var dockApps: List<AppInfo> = emptyList()
    private var editing = false
    private var paused = false
    private var overlay: ZoomOverlay? = null
    private var launchRect = Rect()
    private val wigglers = HashMap<View, ObjectAnimator>()
    private val handler = Handler(Looper.getMainLooper())

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
            rebuild()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun roundBg(color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = r.toFloat()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x33000000, 0x66000000)
            )
        }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        pager = ViewPager2(this).apply {
            offscreenPageLimit = 1
            setPageTransformer { page, pos ->
                val a = abs(pos).coerceAtMost(1f)
                page.alpha = 1f - a * 0.6f
                val s = 1f - a * 0.08f
                page.scaleX = s
                page.scaleY = s
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = updateDots(position)
            })
        }
        content.addView(pager, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
        content.addView(dots, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(24)))

        dock = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = roundBg(0x40FFFFFF, dp(34))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        content.addView(dock, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
            bottomMargin = dp(16)
        })

        root.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        done = TextView(this).apply {
            text = "Done"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(20), dp(9), dp(20), dp(9))
            background = roundBg(0x66000000, dp(20))
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { setEditing(false) }
        }
        root.addView(done, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply { topMargin = dp(24); marginEnd = dp(24) })

        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            content.setPadding(b.left + dp(32), b.top + dp(8), b.right + dp(32), b.bottom)
            (done.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = b.top + dp(12)
                marginEnd = b.right + dp(24)
            }
            done.requestLayout()
            ins
        }

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, f, ContextCompat.RECEIVER_EXPORTED)

        loadApps()
        pager.post { rebuild() }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(pkgReceiver)
    }

    // ---------- data ----------

    private fun loadApps() {
        val pm = packageManager
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = pm.queryIntentActivities(q, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map {
                AppInfo(
                    it.loadLabel(pm).toString(),
                    it.activityInfo.packageName,
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name),
                    it.loadIcon(pm)
                )
            }
            .sortedBy { it.label.lowercase() }

        val dockIntents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://")),
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        )
        dockApps = dockIntents
            .mapNotNull { pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }
            .distinct()
            .mapNotNull { p -> apps.firstOrNull { it.pkg == p } }
            .ifEmpty { apps.take(4) }
    }

    private fun rebuild() {
        val w = pager.width
        val h = pager.height
        if (w == 0 || h == 0) return
        wigglers.values.forEach { it.cancel() }
        wigglers.clear()

        val cols = (w / dp(130)).coerceIn(4, 9)
        val rows = (h / dp(130)).coerceIn(3, 7)
        val pages = apps.chunked(cols * rows)
        val cur = pager.currentItem
        pager.adapter = PageAdapter(pages, cols, rows)
        pager.setCurrentItem(cur.coerceAtMost((pages.size - 1).coerceAtLeast(0)), false)

        dots.removeAllViews()
        for (i in pages.indices) {
            dots.addView(View(this).apply {
                background = roundBg(0xFFFFFFFF.toInt(), dp(4))
                alpha = 0.35f
            }, LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginStart = dp(5); marginEnd = dp(5)
            })
        }
        updateDots(pager.currentItem)

        dock.removeAllViews()
        dockApps.forEach {
            dock.addView(iconCell(it, false), LinearLayout.LayoutParams(dp(92), dp(92)))
        }
        if (editing) forEachCell(content) { wiggle(it) }
    }

    private fun updateDots(pos: Int) {
        for (i in 0 until dots.childCount) {
            val d = dots.getChildAt(i)
            val on = i == pos
            d.animate().alpha(if (on) 1f else 0.35f)
                .scaleX(if (on) 1.25f else 1f).scaleY(if (on) 1.25f else 1f)
                .setDuration(200).start()
        }
    }

    // ---------- pages ----------

    private inner class PageAdapter(
        val pages: List<List<AppInfo>>, val cols: Int, val rows: Int
    ) : RecyclerView.Adapter<PageAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val page = PageLayout(parent.context, cols, rows)
            page.layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.MATCH_PARENT)
            return VH(page)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val page = holder.itemView as PageLayout
            for (i in 0 until page.childCount) unwiggle(page.getChildAt(i))
            page.removeAllViews()
            pages[position].forEach { app ->
                val cell = iconCell(app, true)
                page.addView(cell)
                if (editing) wiggle(cell)
            }
        }

        override fun getItemCount() = pages.size
    }

    // ---------- icon cell + press spring ----------

    private fun copyIcon(d: Drawable): Drawable =
        d.constantState?.newDrawable()?.mutate() ?: d

    private fun spring(v: View, to: Float) {
        listOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y).forEach { prop ->
            val a = SpringAnimation(v, prop, to)
            a.setSpring(
                SpringForce(to)
                    .setStiffness(SpringForce.STIFFNESS_MEDIUM)
                    .setDampingRatio(SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY)
            )
            a.start()
        }
    }

    private fun iconCell(app: AppInfo, showLabel: Boolean): View {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            tag = "cell"
            isClickable = true
        }
        val size = dp(if (showLabel) 68 else 72)
        val iv = ImageView(this).apply {
            setImageDrawable(copyIcon(app.icon))
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.225f)
                }
            }
        }
        cell.addView(iv, LinearLayout.LayoutParams(size, size))

        if (showLabel) {
            val tv = TextView(this).apply {
                text = app.label
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setShadowLayer(4f, 0f, 1f, 0x80000000.toInt())
                setPadding(dp(4), 0, dp(4), 0)
            }
            cell.addView(tv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }

        cell.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> spring(v, 0.86f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> spring(v, 1f)
            }
            false
        }
        cell.setOnClickListener {
            if (editing) {
                startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
            } else {
                launch(app, iv)
            }
        }
        cell.setOnLongClickListener {
            setEditing(true)
            true
        }
        return cell
    }

    // ---------- edit mode (wiggle) ----------

    private fun forEachCell(v: View, fn: (View) -> Unit) {
        if (v.tag == "cell") fn(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) forEachCell(v.getChildAt(i), fn)
    }

    private fun wiggle(v: View) {
        if (wigglers.containsKey(v)) return
        val a = ObjectAnimator.ofFloat(v, View.ROTATION, -2.2f, 2.2f).apply {
            duration = (120 + Math.random() * 40).toLong()
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
        wigglers[v] = a
    }

    private fun unwiggle(v: View) {
        wigglers.remove(v)?.cancel()
        v.rotation = 0f
    }

    private fun setEditing(on: Boolean) {
        editing = on
        forEachCell(content) { if (on) wiggle(it) else unwiggle(it) }
        if (on) {
            done.visibility = View.VISIBLE
            done.animate().alpha(1f).setDuration(200).start()
        } else {
            done.animate().alpha(0f).setDuration(200)
                .withEndAction { done.visibility = View.GONE }.start()
        }
    }
    // ---------- zoom open / close ----------

    private fun lerp(a: Int, b: Int, t: Float) = (a + (b - a) * t).toInt()

    private fun animateOverlay(ov: ZoomOverlay, from: Rect, expand: Boolean, end: () -> Unit) {
        val w = root.width
        val h = root.height
        val startRadius = from.width() * 0.225f
        val a = if (expand) ValueAnimator.ofFloat(0f, 1f) else ValueAnimator.ofFloat(1f, 0f)
        a.duration = if (expand) 340 else 320
        a.interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        a.addUpdateListener {
            val t = it.animatedValue as Float
            val l = lerp(from.left, 0, t)
            val tp = lerp(from.top, 0, t)
            val r = lerp(from.right, w, t)
            val b = lerp(from.bottom, h, t)
            val lp = ov.layoutParams as FrameLayout.LayoutParams
            lp.leftMargin = l
            lp.topMargin = tp
            lp.width = r - l
            lp.height = b - tp
            ov.layoutParams = lp
            ov.radius = startRadius * (1f - t)
            ov.invalidateOutline()
            ov.setProgress(t)
            content.scaleX = 1f + 0.08f * t
            content.scaleY = 1f + 0.08f * t
            content.alpha = 1f - 0.8f * t
        }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = end()
        })
        a.start()
    }

    private fun launch(app: AppInfo, iconView: View) {
        if (overlay != null) return
        val rl = IntArray(2)
        val il = IntArray(2)
        root.getLocationOnScreen(rl)
        iconView.getLocationOnScreen(il)
        val from = Rect(
            il[0] - rl[0], il[1] - rl[1],
            il[0] - rl[0] + iconView.width, il[1] - rl[1] + iconView.height
        )
        launchRect = from

        val ov = ZoomOverlay(this, copyIcon(app.icon))
        overlay = ov
        root.addView(ov, FrameLayout.LayoutParams(from.width(), from.height()).apply {
            leftMargin = from.left
            topMargin = from.top
        })

        animateOverlay(ov, from, true) {
            try {
                val i = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = app.cn
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
                startActivity(i, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
                // Safety net: if the app never took the foreground, collapse back.
                handler.postDelayed({
                    if (overlay != null && !paused) collapse()
                }, 1500)
            } catch (e: Exception) {
                collapse()
            }
        }
    }

    private fun collapse() {
        val ov = overlay ?: return
        overlay = null
        animateOverlay(ov, launchRect, false) {
            root.removeView(ov)
            content.scaleX = 1f
            content.scaleY = 1f
            content.alpha = 1f
        }
    }

    // ---------- lifecycle ----------

    override fun onPause() {
        super.onPause()
        paused = true
    }

    override fun onResume() {
        super.onResume()
        paused = false
        if (overlay != null) collapse()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            when {
                overlay != null -> collapse()
                editing -> setEditing(false)
                pager.currentItem != 0 -> pager.setCurrentItem(0, true)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing) setEditing(false)
        // A launcher never finishes itself.
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        content.post { rebuild() }
    }
}
