package org.airanis.core.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.core.graphics.PathParser
import org.airanis.core.Airanis
import org.airanis.core.Auth
import org.airanis.core.MiniApp
import org.airanis.core.R
import org.airanis.core.StoreApi

/** The mini-apps this person may open: native ones registered by the app, filtered by the store's catalog when it
 *  has one, plus the catalog's own: web pages (config.url) and screens described without code (config.blocks or config.generate, see
 *  [PanelMiniAppActivity]). Blocking (network): call it off the main thread. */
object MiniApps {
    fun available(c: Context): List<MiniApp> {
        val auth = Auth(c)
        val catalog = if (auth.isSignedIn) runCatching { StoreApi.miniApps() }.getOrNull() else null
        val profile = auth.profile?.profile ?: "user"
        val native = Airanis.miniApps.filter { profile in it.profiles }
            .filter { app -> Airanis.config.local || catalog.isNullOrEmpty() || catalog.any { it.id == app.id } }
        val described = catalog.orEmpty().filter { native.none { n -> n.id == it.id } }.mapNotNull { w ->
            val icon = w.config.optString("iconPath")
            when {
                Airanis.config.local && w.config.optString("page").isNotBlank() -> MiniApp(w.id, w.label, R.drawable.airanis_ic_apps, iconPath = icon) { a ->
                    a.startActivity(android.content.Intent(a, ArtifactActivity::class.java).putExtra(ArtifactActivity.EXTRA_ID, w.config.optString("page")).putExtra(ArtifactActivity.EXTRA_APP, true))
                }
                w.config.optJSONArray("blocks") != null || w.config.optJSONObject("generate") != null -> MiniApp(w.id, w.label, R.drawable.airanis_ic_apps, iconPath = icon) { a ->
                    a.startActivity(PanelMiniAppActivity.intent(a, w))
                }
                w.url.isNotBlank() -> MiniApp(w.id, w.label, R.drawable.airanis_ic_apps, iconPath = icon) { a ->
                    a.startActivity(WebMiniAppActivity.intent(a, w.label, w.url, w.config.optJSONObject("chat"), w.id, icon))
                }
                else -> null
            }
        }
        return native + described
    }

    /** Who a chat was opened from ({"id", "label", "iconPath"}), kept as "app" in the chat's "miniapp" (ChatActivity). */
    fun origin(id: String, label: CharSequence, iconPath: String): org.json.JSONObject =
        org.json.JSONObject().put("id", id).put("label", label.toString()).put("iconPath", iconPath)

    /** The icon of such an origin, [sizeDp] square, tinted [color]: its own drawing, else the mini-apps' icon. */
    fun originIcon(c: Context, app: org.json.JSONObject, sizeDp: Int, color: Int): Drawable {
        val d = app.optString("iconPath").takeIf { it.isNotBlank() }?.let { runCatching { PathIcon(it) }.getOrNull() }
            ?: androidx.core.content.ContextCompat.getDrawable(c, R.drawable.airanis_ic_apps)!!.mutate()
        val size = Ui.dp(c, sizeDp)
        return d.apply { setBounds(0, 0, size, size); setTint(color) }
    }

    /** Opens the mini-app [id] (a native one at once, the catalog's after asking the store); false if unknown. */
    fun open(a: android.app.Activity, id: String, unknown: () -> Unit) {
        Airanis.miniApps.firstOrNull { it.id == id }?.let { it.open(a); return }
        Thread {
            val app = runCatching { available(a).firstOrNull { it.id == id } }.getOrNull()
            a.runOnUiThread { if (app != null) app.open(a) else unknown() }
        }.start()
    }

    /** Shows the mini-app's icon: its own drawing when it has one, else its resource. */
    fun icon(view: ImageView, app: MiniApp) {
        val own = app.iconPath.takeIf { it.isNotBlank() }?.let { runCatching { PathIcon(it) }.getOrNull() }
        if (own != null) view.setImageDrawable(own) else view.setImageResource(app.iconRes)
    }
}

/** An icon drawn from SVG path data on a 24×24 grid (filled, even-odd), tinted like the app's own icons. */
class PathIcon(data: String) : Drawable() {
    private val source: Path = PathParser.createPathFromPathData(data).apply { fillType = Path.FillType.EVEN_ODD }
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF000000.toInt() }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val scale = minOf(b.width(), b.height()) / 24f
        path.reset()
        source.transform(Matrix().apply { setScale(scale, scale); postTranslate(b.left.toFloat(), b.top.toFloat()) }, path)
        canvas.drawPath(path, paint)
    }

    override fun setTintList(tint: android.content.res.ColorStateList?) {
        paint.color = tint?.defaultColor ?: 0xFF000000.toInt(); invalidateSelf()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = -1
    override fun getIntrinsicHeight() = -1
}
