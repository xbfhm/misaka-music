package com.xbfhm.misakamusic.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.net.Session
import com.xbfhm.misakamusic.player.PlayerEngine
import com.xbfhm.misakamusic.theme.ThemeManager

/**
 * 音质选择 (毛玻璃 / 通透质感弹窗)。
 *
 * - 切换档位后立刻用新档位重新解析当前歌曲, 并从当前位置无缝续播 (保持原播放/暂停状态);
 * - 界面同时展示「请求的档位」与「服务器实际下发的档位/码率」, 被版权/VIP降级时如实说明。
 */
object QualityDialogs {

    val LEVELS = arrayOf("standard", "higher", "exhigh", "lossless", "hires")

    fun label(ctx: android.content.Context, level: String): String = when (level) {
        "standard" -> ctx.getString(R.string.quality_standard)
        "higher" -> ctx.getString(R.string.quality_higher)
        "exhigh" -> ctx.getString(R.string.quality_exhigh)
        "lossless" -> ctx.getString(R.string.quality_lossless)
        "hires" -> ctx.getString(R.string.quality_hires)
        else -> ctx.getString(R.string.quality_exhigh)
    }

    fun shortLabel(level: String): String = when (level) {
        "standard" -> "标准"
        "higher" -> "较高"
        "exhigh" -> "极高"
        "lossless" -> "无损"
        "hires" -> "Hi-Res"
        else -> "极高"
    }

    fun desc(level: String): String = when (level) {
        "standard" -> "128kbps · 省流优先"
        "higher" -> "192kbps · 均衡清晰"
        "exhigh" -> "320kbps · 高音质 MP3"
        "lossless" -> "FLAC 无损 · 保留录音细节"
        "hires" -> "96kHz 母带级 · 更高解析力"
        else -> ""
    }

    /** 播放页音质小胶囊文字: 简洁干净, 不堆砌 emoji */
    fun nowPlayingText(ctx: android.content.Context): String {
        val info = PlayerEngine.currentPlayInfo
        val req = Session.quality
        if (info == null) return shortLabel(req) + " · 解析中…"
        val song = PlayerEngine.currentSong()
        val br = info.actualBr(song?.duration ?: 0L)
        val actual = if (info.level.isNotBlank()) shortLabel(info.level) else shortLabel(req)
        return if (br > 0) "$actual · ${br}kbps" else actual
    }

    fun show(activity: Activity, onChanged: (() -> Unit)? = null) {
        val ctx = activity
        fun dp(v: Float) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
        val accent = ThemeManager.primary
        val current = Session.quality

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(20f), dp(22f), dp(16f))
        }
        root.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.quality_title)
            textSize = 18f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.WHITE)
        })
        val song = PlayerEngine.currentSong()
        root.addView(TextView(ctx).apply {
            text = if (song != null) "当前播放：${song.name}" else "切换后按新音质重新解析并续播"
            textSize = 12f
            setTextColor(Color.parseColor("#A6FFFFFF"))
            setPadding(0, dp(5f), 0, dp(12f))
        })

        lateinit var dialog: android.app.Dialog
        LEVELS.forEach { lv ->
            val selected = lv == current
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = dp(6f)
                layoutParams = lp
                setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 16f * ctx.resources.displayMetrics.density
                    setColor(Color.parseColor(if (selected) "#2BFFFFFF" else "#14FFFFFF"))
                    setStroke(
                        if (selected) dp(1.4f) else dp(1f),
                        if (selected) accent else Color.parseColor("#1FFFFFFF")
                    )
                }
            }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply {
                text = label(ctx, lv)
                textSize = 15f
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(Color.WHITE)
            })
            col.addView(TextView(ctx).apply {
                text = desc(lv)
                textSize = 11f
                setTextColor(Color.parseColor("#B3FFFFFF"))
                setPadding(0, dp(3f), 0, 0)
            })
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            // 右侧圆点单选指示
            row.addView(View(ctx).apply {
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (selected) {
                        setColor(accent)
                    } else {
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(1.5f), Color.parseColor("#66FFFFFF"))
                    }
                }
                background = bg
            }, LinearLayout.LayoutParams(dp(18f), dp(18f)))

            row.setOnClickListener {
                dialog.dismiss()
                apply(activity, lv, onChanged)
            }
            root.addView(row)
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, dp(2f))
        }
        btnRow.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.quality_verify)
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor("#FFE3E8"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 100f * ctx.resources.displayMetrics.density
                setColor(Color.parseColor("#2AFF6B8B"))
                setStroke(dp(1f), Color.parseColor("#44FF6B8B"))
            }
            setOnClickListener {
                dialog.dismiss()
                verify(activity)
            }
        }, LinearLayout.LayoutParams(0, dp(42f), 1f))
        btnRow.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.cancel)
            textSize = 14f
            setTextColor(Color.parseColor("#CCFFFFFF"))
            gravity = Gravity.CENTER
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, dp(42f), 1f))
        root.addView(btnRow)

        dialog = GlassDialogs.create(activity, root)
        dialog.show()
    }

    fun apply(activity: Activity, level: String, onChanged: (() -> Unit)? = null) {
        val changed = Session.quality != level
        Session.quality = level
        PlayerEngine.clearResolved()
        if (PlayerEngine.hasQueue()) {
            PlayerEngine.reloadCurrentQuality()
        }
        onChanged?.invoke()
        val tip = if (changed) R.string.quality_saved else R.string.quality_same
        Toast.makeText(activity, activity.getString(tip) + "：" + label(activity, level), Toast.LENGTH_SHORT).show()
    }

    /** 音质自检: 展示服务器真实下发的音质参数 (毛玻璃弹窗) */
    fun verify(activity: Activity) {
        val song = PlayerEngine.currentSong()
        if (song == null) {
            Toast.makeText(activity, activity.getString(R.string.quality_verify_need_song), Toast.LENGTH_SHORT).show()
            return
        }
        val info = PlayerEngine.currentPlayInfo
        if (info == null) {
            Toast.makeText(activity, activity.getString(R.string.quality_verify_wait), Toast.LENGTH_SHORT).show()
            PlayerEngine.reloadCurrentQuality()
            return
        }
        val br = info.actualBr(song.duration)
        val sb = StringBuilder()
        sb.append("歌曲：").append(song.name).append('\n')
        sb.append("请求档位：").append(label(activity, Session.quality)).append('\n')
        sb.append("实际档位：").append(if (info.level.isBlank()) "未知" else label(activity, info.level)).append('\n')
        sb.append("实际码率：").append(if (br > 0) "${br} kbps" else "未知").append('\n')
        if (info.size > 0) {
            sb.append("文件大小：").append(String.format("%.2f MB", info.size / 1024.0 / 1024.0)).append('\n')
        }
        sb.append("播放源：").append(com.xbfhm.misakamusic.net.FreeMusicResolver.channelLabel(info.source)).append("\n\n")
        sb.append(
            if (info.downgraded())
                "服务器只提供了「${shortLabel(info.level)}」音质（常见于 VIP 曲或版权限制），已自动回退到当前可播放的最高音质。"
            else "与当前选择的音质档位一致，设置已真实生效。"
        )
        GlassDialogs.info(activity, activity.getString(R.string.quality_verify_title), sb.toString())
    }
}
