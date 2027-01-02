package com.xbfhm.misakamusic.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.xbfhm.misakamusic.R

/**
 * 毛玻璃 / 通透质感弹窗工具。
 *
 * - Android 12+ 开启窗口背景模糊 (FLAG_BLUR_BEHIND + blurBehindRadius), 真正实时模糊后景;
 * - 所有版本使用 28dp 大圆角半透明深色面板 + 1dp 细腻高光描边, 拒绝生硬白底系统弹窗;
 * - 提供统一按钮、列表与信息弹窗入口, 播放器内所有弹窗风格一致。
 */
object GlassDialogs {

    fun dp(v: View, value: Float): Int = (value * v.resources.displayMetrics.density + 0.5f).toInt()

    fun panelBg(context: android.content.Context, radiusDp: Float = 28f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * context.resources.displayMetrics.density
            setColor(Color.parseColor("#EB1D1E26"))
            setStroke(
                maxOf(1, (context.resources.displayMetrics.density).toInt()),
                Color.parseColor("#2EFFFFFF")
            )
        }

    private fun enableBlur(window: android.view.Window?) {
        if (window == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching {
            val lp = window.attributes
            lp.blurBehindRadius = 24
            window.attributes = lp
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
    }

    fun create(activity: Activity, content: View, maxWidthDp: Int = 380): Dialog {
        val d = Dialog(activity, R.style.GlassDialogStyle)
        content.background = panelBg(activity)
        d.setContentView(content)
        d.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            enableBlur(w)
            val screenW = activity.resources.displayMetrics.widthPixels
            val target = minOf(screenW - dp(content, 40f), dp(content, maxWidthDp.toFloat()))
            w.setLayout(target.coerceAtLeast(dp(content, 260f)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return d
    }

    /** 给现有 MaterialAlertDialog 套上毛玻璃背景 (兼容 PlaylistPicker / TimerDialogs 等) */
    fun styleExisting(dialog: Dialog) {
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            enableBlur(w)
        }
        dialog.findViewById<View>(androidx.appcompat.R.id.parentPanel)?.let { pp ->
            pp.background = panelBg(dialog.context)
        }
    }

    /** 纯文字列表弹窗 */
    fun options(
        activity: Activity,
        title: String,
        items: List<String>,
        subtitle: String? = null,
        onSelect: (Int) -> Unit
    ): Dialog {
        val ctx = activity
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this, 20f), dp(this, 20f), dp(this, 20f), dp(this, 14f))
        }
        val tvTitle = TextView(ctx).apply {
            text = title
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        root.addView(tvTitle)
        if (!subtitle.isNullOrBlank()) {
            root.addView(TextView(ctx).apply {
                text = subtitle
                textSize = 12f
                setTextColor(Color.parseColor("#99FFFFFF"))
                setPadding(0, dp(this, 5f), 0, 0)
            })
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(this, 12f), 0, 0)
        }
        lateinit var dlg: Dialog
        items.forEachIndexed { idx, label ->
            val row = TextView(ctx).apply {
                text = label
                textSize = 15f
                setTextColor(Color.parseColor("#F2FFFFFF"))
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                minHeight = dp(this, 48f)
                setPadding(dp(this, 14f), 0, dp(this, 14f), 0)
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_glass_pill_clean)
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = dp(this, 6f)
                layoutParams = lp
                setOnClickListener {
                    dlg.dismiss()
                    onSelect(idx)
                }
            }
            box.addView(row)
        }
        root.addView(box)
        root.addView(TextView(ctx).apply {
            text = activity.getString(R.string.cancel)
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.parseColor("#B3FFFFFF"))
            setPadding(0, dp(this, 14f), 0, dp(this, 4f))
            setOnClickListener { dlg.dismiss() }
        })
        dlg = create(activity, root)
        dlg.show()
        return dlg
    }

    /** 信息展示弹窗 (如音质自检结果 / 歌曲详情) */
    fun info(
        activity: Activity,
        title: String,
        message: String,
        positiveText: String = "知道了",
        onPositive: (() -> Unit)? = null
    ): Dialog {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this, 22f), dp(this, 20f), dp(this, 22f), dp(this, 16f))
        }
        root.addView(TextView(activity).apply {
            text = title
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(activity).apply {
            text = message
            textSize = 14f
            setLineSpacing(dp(this, 4f).toFloat(), 1.0f)
            setTextColor(Color.parseColor("#D9FFFFFF"))
            setPadding(0, dp(this, 12f), 0, dp(this, 8f))
        })
        lateinit var dlg: Dialog
        root.addView(TextView(activity).apply {
            text = positiveText
            textSize = 15f
            gravity = android.view.Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(this, 11f), 0, dp(this, 11f))
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28f * activity.resources.displayMetrics.density
                setColor(Color.parseColor("#30FFFFFF"))
            }
            background = bg
            setOnClickListener {
                dlg.dismiss()
                onPositive?.invoke()
            }
        })
        dlg = create(activity, root)
        dlg.show()
        return dlg
    }
}