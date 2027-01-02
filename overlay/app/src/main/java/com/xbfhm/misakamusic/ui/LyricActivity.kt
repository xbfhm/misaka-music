package com.xbfhm.misakamusic.ui

import android.content.Intent
import android.os.Bundle
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.player.PlayerEngine

/**
 * 旧入口兼容壳: 歌词已直接内嵌到新版毛玻璃播放器 [PlayerActivity] 中 (唱片/歌词双舞台切换),
 * 统一跳转过去并直接展开歌词舞台, 避免维护两套播放器 UI 与播放状态。
 */
class LyricActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PlayerEngine.hasQueue()) {
            val it = Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_OPEN_LYRIC, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            startActivity(it)
            overridePendingTransition(R.anim.slide_in_bottom, R.anim.slide_out_bottom)
        }
        finish()
    }
}
