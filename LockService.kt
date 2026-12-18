package com.ibrahim.focus

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.text.TextUtils
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class LockService : AccessibilityService() {
    private val h = Handler(Looper.getMainLooper())
    private var ov: LinearLayout? = null
    private var ovKey = ""      // "package|site" للشاشة المعروضة حالياً
    private var shownSite = ""  // الموقع المحظور المعروض حالياً (فارغ لو تطبيق)
    private var lastRun = 0L
    private var isl: FrameLayout? = null
    private var islLp: WindowManager.LayoutParams? = null
    private var islKey = ""
    private var islExp = false
    private var islT1: TextView? = null
    private var islT2: TextView? = null
    private var islAnim: ValueAnimator? = null
    private val loop = object : Runnable {
        override fun run() { check(); h.postDelayed(this, 1000) }
    }

    override fun onServiceConnected() { h.post(loop) }
    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val n = System.currentTimeMillis()
        if (n - lastRun >= 200) { lastRun = n; check() }
    }
    override fun onInterrupt() {}
    override fun onDestroy() { h.removeCallbacks(loop); hide(); hideIsland(); super.onDestroy() }

    // null = مسموح، "A" = تطبيق مقفل، "S:domain" = موقع محظور داخل متصفح
    private fun verdict(root: AccessibilityNodeInfo, p: String): String? {
        if (!Lk.allowed(this, p)) return "A"
        if (SiteGuard.isBrowser(p)) {
            val host = SiteGuard.host(root, p)
            if (host != null) {
                val m = SiteGuard.match(this, host)
                if (m != null && !SiteGuard.unlockedNow(this, host, m)) return "S:$m"
            } else if (shownSite.isNotEmpty() && ovKey == "$p|$shownSite") {
                // شريط العنوان اختفى (تمرير الصفحة) والشاشة ظاهرة: أبقِ الحظر
                return "S:$shownSite"
            }
        }
        return null
    }

    // Looks at ALL visible windows (fullscreen, floating, split-screen, picture-in-picture)
    private fun check() {
        var bad = ""
        var site = ""
        val r = Rect()
        try {
            for (w in windows) {
                val root = w.root ?: continue
                val p = root.packageName?.toString() ?: ""
                if (p.isEmpty() || p == packageName) continue
                val v = verdict(root, p)
                if (v != null) {
                    bad = p
                    site = if (v.startsWith("S:")) v.substring(2) else ""
                    w.getBoundsInScreen(r)
                    break
                }
            }
            if (bad.isEmpty()) {
                val root = rootInActiveWindow
                val p = root?.packageName?.toString() ?: ""
                if (root != null && p.isNotEmpty() && p != packageName) {
                    val v = verdict(root, p)
                    if (v != null) {
                        bad = p
                        site = if (v.startsWith("S:")) v.substring(2) else ""
                        r.set(0, 0, 0, 0)
                    }
                }
            }
        } catch (e: Exception) {}
        if (bad.isEmpty()) hide() else show(bad, r, site)
        var front = false
        try { front = rootInActiveWindow?.packageName?.toString() == packageName } catch (e: Exception) {}
        updateIsland(front)
    }

    // ===== Dynamic Island خارج التطبيق =====
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun wm(): WindowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private fun two(n: Long): String = String.format(java.util.Locale.US, "%02d", n)
    private fun fmt(sec: Long): String { val s = if (sec < 0) 0L else sec; return two(s / 60) + ":" + two(s % 60) }
    private fun islTxt(st: Island.State): String {
        val now = if (st.p > 0L) st.p else System.currentTimeMillis()
        return if (st.e > 0L) fmt((st.e - now + 999) / 1000) else fmt((now - st.t) / 1000)
    }

    private fun hideIsland() {
        islAnim?.cancel()
        isl?.let { try { wm().removeView(it) } catch (e: Exception) {} }
        isl = null; islLp = null; islKey = ""; islT1 = null; islT2 = null
    }

    private fun updateIsland(front: Boolean) {
        val st = if (front) null else Island.get(this)
        if (st == null) { if (isl != null) hideIsland(); islExp = false; return }
        val key = st.k + "|" + (if (st.p > 0L) "p" else "r") + "|" + islExp + "|" + st.n
        if (isl == null || islKey != key) buildIsland(st, key)
        val t = islTxt(st)
        islT1?.text = t
        islT2?.text = t
    }

    private fun circleBtn(txt: String, bg: Int, fg: Int, onClick: () -> Unit): TextView {
        val b = TextView(this)
        b.text = txt; b.setTextColor(fg); b.textSize = 17f; b.gravity = Gravity.CENTER; b.typeface = Typeface.DEFAULT_BOLD
        val g = GradientDrawable(); g.shape = GradientDrawable.OVAL; g.setColor(bg); b.background = g
        val lp = LinearLayout.LayoutParams(dp(48), dp(48)); lp.leftMargin = dp(12)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    private fun islCmd(a: String) { Island.push(this, a); updateIsland(false) }

    private fun buildIsland(st: Island.State, key: String) {
        val dm = resources.displayMetrics
        val tw = if (islExp) Math.min(dm.widthPixels - dp(24), dp(400)) else dp(132)
        val th = if (islExp) dp(126) else dp(38)
        val paused = st.p > 0L
        val dotColor = if (paused) 0x66FFFFFF else (if (st.k == "ses") 0xFFFF8A00.toInt() else 0xFF22C55E.toInt())
        fun dot(): View {
            val v = View(this)
            val g = GradientDrawable(); g.shape = GradientDrawable.OVAL; g.setColor(dotColor); v.background = g
            v.layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
            return v
        }
        val root = FrameLayout(this)
        val bgd = GradientDrawable(); bgd.setColor(Color.BLACK); bgd.cornerRadius = dp(if (islExp) 34 else 20).toFloat()
        root.background = bgd
        root.clipChildren = true
        if (!islExp) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER; row.layoutDirection = View.LAYOUT_DIRECTION_LTR
            val tm = TextView(this)
            tm.setTextColor(Color.WHITE); tm.textSize = 15f; tm.typeface = Typeface.DEFAULT_BOLD; tm.setPadding(dp(8), 0, 0, 0)
            islT1 = tm; islT2 = null
            row.addView(dot()); row.addView(tm)
            root.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL; col.layoutDirection = View.LAYOUT_DIRECTION_LTR
            col.setPadding(dp(20), dp(14), dp(20), dp(12))
            val top = LinearLayout(this)
            top.orientation = LinearLayout.HORIZONTAL; top.gravity = Gravity.CENTER_VERTICAL
            val ttl = TextView(this)
            ttl.text = "  " + st.n; ttl.setTextColor(0xFFE8ECFA.toInt()); ttl.textSize = 14f; ttl.maxLines = 1; ttl.ellipsize = TextUtils.TruncateAt.END
            val tm = TextView(this)
            tm.setTextColor(Color.WHITE); tm.textSize = 17f; tm.typeface = Typeface.DEFAULT_BOLD
            islT2 = tm; islT1 = null
            top.addView(dot()); top.addView(ttl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); top.addView(tm)
            val bot = LinearLayout(this)
            bot.orientation = LinearLayout.HORIZONTAL; bot.gravity = Gravity.CENTER_VERTICAL
            val openTv = TextView(this)
            openTv.text = "فتح التطبيق ↗"; openTv.setTextColor(0xFF9AA4C4.toInt()); openTv.textSize = 13f
            openTv.setOnClickListener {
                startActivity(Intent(this@LockService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            bot.addView(openTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            bot.addView(circleBtn(if (paused) "▶" else "❚❚", Color.WHITE, Color.BLACK) { islCmd(if (paused) "resume" else "pause") })
            if (st.k == "ses") bot.addView(circleBtn("■", 0xFFE5342F.toInt(), Color.WHITE) { islCmd("stop") })
            col.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
            col.addView(bot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.setOnClickListener { islExp = !islExp; updateIsland(false) }
        val prevW = islLp?.width ?: tw
        val prevH = islLp?.height ?: th
        val lp = WindowManager.LayoutParams(
            prevW, prevH, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(6)
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        islAnim?.cancel()
        isl?.let { try { wm().removeView(it) } catch (e: Exception) {} }
        try { wm().addView(root, lp) } catch (e: Exception) { isl = null; islLp = null; islKey = ""; return }
        isl = root; islLp = lp; islKey = key
        if (prevW != tw || prevH != th) {
            val a = ValueAnimator.ofFloat(0f, 1f)
            a.duration = 380
            a.interpolator = OvershootInterpolator(1.0f)
            a.addUpdateListener {
                val f = it.animatedValue as Float
                lp.width = (prevW + (tw - prevW) * f).toInt()
                lp.height = (prevH + (th - prevH) * f).toInt()
                try { wm().updateViewLayout(root, lp) } catch (e: Exception) {}
            }
            islAnim = a
            a.start()
        }
    }

    private fun show(pkg: String, r: Rect, site: String) {
        pause()
        val dm = resources.displayMetrics
        val full = r.width() <= 0 || (r.width() >= dm.widthPixels * 0.9 && r.height() >= dm.heightPixels * 0.85)
        val top = if (full) 0 else r.top + (56 * dm.density).toInt()
        val lp = WindowManager.LayoutParams(
            if (full) WindowManager.LayoutParams.MATCH_PARENT else r.width(),
            if (full) WindowManager.LayoutParams.MATCH_PARENT else (r.bottom - top).coerceAtLeast(120),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = if (full) 0 else r.left
        lp.y = top
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val key = "$pkg|$site"
        if (ov != null && ovKey == key) { try { wm.updateViewLayout(ov, lp) } catch (e: Exception) {}; return }
        hide()
        ovKey = key
        shownSite = site
        val v = build(pkg, site)
        try { wm.addView(v, lp); ov = v } catch (e: Exception) { ovKey = ""; shownSite = "" }
    }

    private fun hide() {
        ov?.let { try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) } catch (e: Exception) {} }
        ov = null; ovKey = ""; shownSite = ""
    }

    // stops a playing video / audio of the locked app
    private fun pause() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (e: Exception) {}
    }

    private fun goHome(pkg: String) {
        performGlobalAction(GLOBAL_ACTION_HOME)
        h.postDelayed({
            try { (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).killBackgroundProcesses(pkg) } catch (e: Exception) {}
        }, 700)
    }

    private fun build(pkg: String, site: String): LinearLayout {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
            setBackgroundColor(0xFF012253.toInt())
        }
        fun tv(t: String, s: Float) = TextView(this).apply { text = t; textSize = s; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        if (site.isNotEmpty()) {
            l.addView(tv("🚫", 44f))
            l.addView(tv("هذا الموقع محظور\n$site\nاذهب للمذاكرة أو افتحه بكلمة السر", 16f))
        } else {
            l.addView(tv("🔒", 44f))
            l.addView(tv("هذا التطبيق مقفل\nاشترِ وقتًا من المتجر أو أدخل كلمة السر", 16f))
        }
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "كلمة السر"; setTextColor(Color.WHITE); setHintTextColor(0x99FFFFFF.toInt()); gravity = Gravity.CENTER
        }
        l.addView(et)
        l.addView(Button(this).apply {
            text = if (site.isNotEmpty()) "فتح الموقع لمدة 10 دقائق" else "فتح لمدة 10 دقائق"
            setOnClickListener {
                if (Lk.hash(et.text.toString()) == Lk.cfg(this@LockService).optString("h")) {
                    if (site.isNotEmpty()) SiteGuard.unlockFor(this@LockService, site, 600000L)
                    else Lk.p(this@LockService).edit().putLong("pw_$pkg", System.currentTimeMillis() + 600000L).apply()
                    hide()
                } else et.error = "كلمة السر غلط"
            }
        })
        l.addView(Button(this).apply {
            text = "📚 فتح تطبيق المذاكرة"
            setOnClickListener {
                goHome(pkg)
                startActivity(Intent(this@LockService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
        l.addView(Button(this).apply { text = "🏠 الرئيسية"; setOnClickListener { goHome(pkg) } })
        return l
    }
}
