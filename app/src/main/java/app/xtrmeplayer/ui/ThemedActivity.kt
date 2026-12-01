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
    override fun onCreate(savedInstanceState: Bundle?) {
        Skins.of(AppPrefs(this).skin).style?.let { theme.applyStyle(it, true) }
        super.onCreate(savedInstanceState)
    }
}

/** A colour of the current skin, e.g. context.themeColor(R.attr.xpAccent). */
fun Context.themeColor(@AttrRes attr: Int): Int {
    val value = TypedValue()
    theme.resolveAttribute(attr, value, true)
    return value.data
}
