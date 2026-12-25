package app.xtrmeplayer.ui

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import app.xtrmeplayer.R
import app.xtrmeplayer.data.AppPrefs

/** The colour skins. The base theme is Midnight; the others are applied over it. */
object Skins {
    class Skin(val key: String, val label: String, val style: Int?)
    val all = listOf(
        Skin("midnight", "Midnight (blue)", null),
        Skin("black", "Black (for OLED screens)", R.style.Skin_Black),
        Skin("ocean", "Ocean (teal)", R.style.Skin_Ocean),
        Skin("amber", "Amber (warm)", R.style.Skin_Amber),
        Skin("violet", "Violet", R.style.Skin_Violet),
    )
    fun of(key: String) = all.firstOrNull { it.key == key } ?: all.first()
}

/** Every screen: applies the chosen colour skin before anything is drawn. */
open class ThemedActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        val scale = AppPrefs(newBase).textScale
        if (scale == 1.0f) { super.attachBaseContext(newBase); return }
        val config = android.content.res.Configuration(newBase.resources.configuration)
        config.fontScale = scale
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Skins.of(AppPrefs(this).skin).style?.let { theme.applyStyle(it, true) }
        super.onCreate(savedInstanceState)
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        withoutItemAnimations(window.decorView) // the screen's views exist by now
        // On a phone the status and navigation bars, a camera cut-out and the keyboard lie over the screen: stay clear of them. A TV has none.
        val content = findViewById<android.view.View>(android.R.id.content)
        if (!fullBleed) androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val types = androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout() or
                androidx.core.view.WindowInsetsCompat.Type.ime()
            val i = insets.getInsets(types)
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
    }

    /** True for a screen that draws under the system bars (the full-screen player). */
    protected open val fullBleed: Boolean get() = false

    /**
     * No add/remove animation on any list. The row highlight (see scaleOnFocus) animates the same row, and a focus change
     * landing while a row was being removed cancelled the list's own animation inside its end callback, which crashed
     * ("Cannot call removeViewIfHidden within removeViewIfHidden"). A TV list gains nothing from those animations.
     */
    private fun withoutItemAnimations(view: android.view.View) {
        if (view is androidx.recyclerview.widget.RecyclerView) view.itemAnimator = null
        else if (view is android.view.ViewGroup) for (i in 0 until view.childCount) withoutItemAnimations(view.getChildAt(i))
    }
}

/** Phones and tablets, as opposed to a TV with a remote. */
val Context.hasTouch: Boolean get() = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN) &&
    !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)

/** A colour of the current skin, e.g. context.themeColor(R.attr.xpAccent). */
fun Context.themeColor(@AttrRes attr: Int): Int {
    val value = TypedValue()
    theme.resolveAttribute(attr, value, true)
    return value.data
}
