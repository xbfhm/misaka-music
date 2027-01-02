package com.xbfhm.misakamusic.ui

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.xbfhm.misakamusic.R
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executors

/**
 * 封面模糊背景工具 (统一全版本软件高斯模糊, 不再用 RenderEffect 拉大原图):
 *  - 先缩小位图再做堆栈高斯模糊, 得到柔和奶油毛玻璃, 且无 RenderEffect CLAMP 边缘亮边;
 *  - 不再显示拉伸的音符占位图标, 加载失败时保持干净深色背景;
 *  - 请求 token 存在独立的 WeakHashMap, 绝不写 view.tag (避免覆盖页面自身 tag 导致串图)
 *  - 使用 Glide.with(view) 绑定视图生命周期, 页面销毁自动取消请求
 */
object CoverBackdrop {

    private val io = Executors.newSingleThreadExecutor()
    private val requestedUrls = WeakHashMap<ImageView, String>()

    fun applyRealtimeBlur(view: ImageView, radius: Float = 40f) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        } else {
            view.setRenderEffect(null)
        }
    }

    fun loadBlurred(view: ImageView, url: String, radius: Float = 40f) {
        loadBlurredInternal(view, url, radius, 18, 480)
    }

    fun loadMiniBarBg(view: ImageView, url: String, radius: Float = 16f) {
        loadBlurredInternal(view, url, radius, 10, 300)
    }

    private fun loadBlurredInternal(
        view: ImageView,
        url: String,
        radius: Float,
        stackRadius: Int,
        sizePx: Int
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(null)
        }
        if (url.isBlank()) {
            synchronized(requestedUrls) { requestedUrls[view] = "" }
            view.setImageDrawable(null)
            return
        }
        // 不放大音符占位图标; 新图模糊计算完成后再替换, 减少闪烁
        val token = "${url}#${System.currentTimeMillis()}"
        synchronized(requestedUrls) { requestedUrls[view] = token }
        val viewRef = WeakReference(view)
        val target = object : CustomTarget<Bitmap>() {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                io.execute {
                    // 在缩小位图上做高斯模糊 -> 真正柔和奶油毛玻璃, 且无边缘 CLAMP 亮边
                    val scaled = runCatching {
                        val w = 96
                        val h = (w * resource.height / resource.width.toFloat()).coerceIn(48f, 240f).toInt()
                        android.graphics.Bitmap.createScaledBitmap(resource, w, h, true)
                    }.getOrDefault(resource)
                    val blurred = runCatching { BlurUtil.blur(scaled, stackRadius * 2) }.getOrElse { scaled }
                    viewRef.get()?.let { v ->
                        v.post {
                            val stillWanted = synchronized(requestedUrls) { requestedUrls[v] } == token
                            if (stillWanted) v.setImageBitmap(blurred)
                        }
                    }
                }
            }

            override fun onLoadCleared(placeholder: Drawable?) {}

            override fun onLoadFailed(errorDrawable: Drawable?) {
                viewRef.get()?.let { v ->
                    v.post {
                        if (synchronized(requestedUrls) { requestedUrls[v] } == token) {
                            v.setImageDrawable(null)
                        }
                    }
                }
            }
        }
        Glide.with(view)
            .asBitmap()
            .load(url)
            .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
            .override(sizePx, sizePx)
            .into(target)
    }
}
