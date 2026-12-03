package io.legado.app.ui.video.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultRenderersFactory.ExtensionRendererMode
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import io.legado.app.help.exoplayer.ExoPlayerHelper
import io.legado.app.model.VideoPlay
import tv.danmaku.ijk.media.exo2.IjkExo2MediaPlayer
import tv.danmaku.ijk.media.exo2.demo.EventLogger

class Exo2MediaPlayer(context: Context) : IjkExo2MediaPlayer(context) {
    companion object {
        private const val TAG = "GSYExo2MediaPlayer"
        private const val MAX_POSITION_FOR_SEEK_TO_PREVIOUS: Long = 3000
    }
    private val window = Timeline.Window()
    private var storedLeftVolume = 1f
    private var storedRightVolume = 1f

    /** 直播源是否已纠正到直播边缘：只在每次 setUp 后做一次，避免 READY↔seek 循环 */
    private var liveEdgeCorrected = false

    /**
     * 自己构建 MediaSource：库默认用 DefaultDataSource，不会读 ExoPlayer 缓存，
     * 这里改为读 setUp 传入的缓存目录（视频书是书级缓存目录），
     * 已离线缓存的章节即可直接本地播放，未缓存的章节边播边缓存
     *
     * 目前播放都走 cacheWithPlay=false + 本重写，GCacheManager 分支不会被触发；
     * 本地文件（FileDescriptor）用库默认数据源即可，无需缓存
     */
    override fun setDataSource(context: Context?, uri: Uri?) {
        val targetUri = uri ?: return
        val dataSource = targetUri.toString()
        liveEdgeCorrected = false
        when (targetUri.scheme?.lowercase()) {
            // RTSP 交给库内的 DefaultMediaSourceFactory 反射加载 RtspMediaSource（APK 已含该类）
            "rtsp", "rtsps" -> {
                super.setDataSource(context, targetUri)
                return
            }
            // RTMP 不能走 DefaultDataSource：media3 不会按 rtmp scheme 路由，必须显式用 RtmpDataSource
            // （APK 已含 RtmpDataSource 与 librtmp-jni.so，原生能力是齐的）
            "rtmp" -> {
                mDataSource = dataSource
                mMediaSource = ProgressiveMediaSource.Factory(RtmpDataSource.Factory())
                    .createMediaSource(MediaItem.fromUri(targetUri))
                return
            }
        }
        mDataSource = dataSource
        mMediaSource = ExoPlayerHelper.createVideoMediaSource(
            context ?: mAppContext,
            dataSource,
            mHeaders ?: emptyMap(),
            mCacheDir,
            ExoPlayerHelper.mimeTypeOfExtension(overrideExtension),
            //关闭边播放边缓存时只读缓存：已离线缓存的章节照常本地播，播放过程不再写新数据
            writable = VideoPlay.playCacheEnabled
        )
    }

    override fun setDataSource(context: Context?, uri: Uri?, headers: MutableMap<String, String>?) {
        if (headers != null) {
            mHeaders.clear()
            mHeaders.putAll(headers)
        }
        setDataSource(context, uri)
    }

    override fun setDataSource(dataSource: String?) {
        val url = dataSource ?: return
        setDataSource(mAppContext, url.toUri())
    }

    override fun setVolume(left: Float, right: Float) {
        storedLeftVolume = left
        storedRightVolume = right
        super.setVolume(left, right)
    }

    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
        super.onPlayerError(error)
        // 直播"放不了"需要可定位：记录错误码与去掉鉴权串的地址（避免把 token 写进日志）
        val hostUrl = mDataSource?.substringBefore('?')
        io.legado.app.constant.AppLog.put("视频播放失败[${error.errorCodeName}] $hostUrl：${error.message}")
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)
        if (playbackState == Player.STATE_READY) {
            mInternalPlayer?.setVolume((storedLeftVolume + storedRightVolume) / 2f)
            correctLiveEdgeOnce()
        }
    }

    /**
     * 直播/动态窗口：忽略上次保存的播放位置，直接回到直播边缘。
     *
     * 直播源（m3u8 无限流）没有"进度"概念；沿用 [setUp] 传入的 seekOnStart 会 seek 到早已滚出窗口的位置，
     * 表现为起播慢、画面卡住反复重缓冲。动态且不可 seek 的窗口在首次 READY 时纠正一次即可。
     */
    private fun correctLiveEdgeOnce() {
        if (liveEdgeCorrected) return
        val player = mInternalPlayer ?: return
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return
        liveEdgeCorrected = true
        timeline.getWindow(player.currentMediaItemIndex, window)
        if (window.isDynamic && !window.isSeekable) {
            player.seekToDefaultPosition()
        }
    }

    /**
     * 上一集
     */
    fun previous() {
        if (mInternalPlayer == null) {
            return
        }
        val timeline: Timeline = mInternalPlayer.currentTimeline
        if (timeline.isEmpty) {
            return
        }
        val windowIndex: Int = mInternalPlayer.currentMediaItemIndex
        timeline.getWindow(windowIndex, window)
        val previousWindowIndex: Int = mInternalPlayer.previousMediaItemIndex
        if (previousWindowIndex != C.INDEX_UNSET
            && (mInternalPlayer.currentPosition <= MAX_POSITION_FOR_SEEK_TO_PREVIOUS
                    || (window.isDynamic && !window.isSeekable))
        ) {
            mInternalPlayer.seekTo(previousWindowIndex, C.TIME_UNSET)
        } else {
            mInternalPlayer.seekTo(0)
        }
    }

    @OptIn(UnstableApi::class)
    override fun prepareAsyncInternal() {
        Handler(Looper.myLooper()!!).post {
            if (mTrackSelector == null) {
                mTrackSelector = DefaultTrackSelector(mAppContext)
            }
            mEventLogger = EventLogger(mTrackSelector)
            val preferExtensionDecoders = true
            val useExtensionRenderers = true //是否开启扩展
            val extensionRendererMode: @ExtensionRendererMode Int =
                if (useExtensionRenderers) (if (preferExtensionDecoders) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON) else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
            if (mRendererFactory == null) {
                mRendererFactory = DefaultRenderersFactory(mAppContext)
                mRendererFactory.setExtensionRendererMode(extensionRendererMode)
            }
            if (mLoadControl == null) {
                // 直播/弱网友好：默认 DefaultLoadControl 的「重缓冲后等 5s」会让每次小卡顿都变成 5 秒停顿，
                // 这里把起播门槛降到 1s、重缓冲降到 2s，并显式给出 15s/30s 的缓冲窗口
                mLoadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 15_000,
                        /* maxBufferMs = */ 30_000,
                        /* bufferForPlaybackMs = */ 1_000,
                        /* bufferForPlaybackAfterRebufferMs = */ 2_000,
                    )
                    .build()
            }
            mInternalPlayer =
                ExoPlayer.Builder(mAppContext, mRendererFactory).setLooper(Looper.myLooper()!!)
                    .setTrackSelector(mTrackSelector).setLoadControl(mLoadControl)
                    .setMediaSourceFactory(
                        DefaultMediaSourceFactory(
                            ResolvingDataSource.Factory(ExoPlayerHelper.cacheDataSourceFactory){ it }
                        )
                        // 不强制 5s 直播偏移：HLS 默认按 3 个 targetDuration 取直播边缘，
                        // IPTV 常见 6–10s 切片时固定 5s 会让缓冲反复贴边、频繁重缓冲
                    )
                    .build()
            mInternalPlayer.addListener(this@Exo2MediaPlayer)
            mInternalPlayer.setVolume((storedLeftVolume + storedRightVolume) / 2f)
            mInternalPlayer.addAnalyticsListener(this@Exo2MediaPlayer)
            mInternalPlayer.addListener(mEventLogger)
            if (mSpeedPlaybackParameters != null) {
                mInternalPlayer.playbackParameters = mSpeedPlaybackParameters
            }
            if (isLooping) {
                mInternalPlayer.repeatMode = Player.REPEAT_MODE_ALL
            }
            if (mSurface != null) mInternalPlayer.setVideoSurface(mSurface)
            mInternalPlayer.setMediaSource(mMediaSource)
            mInternalPlayer.prepare()
            mInternalPlayer.playWhenReady = false
        }
    }

    /**
     * 下一集
     */
    fun next() {
        if (mInternalPlayer == null) {
            return
        }
        val timeline: Timeline = mInternalPlayer.currentTimeline
        if (timeline.isEmpty) {
            return
        }
        val windowIndex: Int = mInternalPlayer.currentMediaItemIndex
        val nextWindowIndex: Int = mInternalPlayer.nextMediaItemIndex
        if (nextWindowIndex != C.INDEX_UNSET) {
            mInternalPlayer.seekTo(nextWindowIndex, C.TIME_UNSET)
        } else if (timeline.getWindow(windowIndex, window).isDynamic) {
            mInternalPlayer.seekTo(windowIndex, C.TIME_UNSET)
        }
    }

    val currentWindowIndex: Int
        get() {
            if (mInternalPlayer == null) {
                return 0
            }
            return mInternalPlayer.currentMediaItemIndex
        }


}
