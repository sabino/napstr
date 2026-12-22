package pro.sabino.napstr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.json.JSONObject

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaNotificationService : Service() {
  companion object {
    private const val CHANNEL = "napstrfy_playback"
    private const val NOTIFICATION = 7302
    var instance: MediaNotificationService? = null
      private set
  }
  private lateinit var session: MediaSessionCompat
  private lateinit var player: ExoPlayer
  private val handler = Handler(Looper.getMainLooper())
  private var id = 0L
  private var title = "Napstr"
  private var artist = ""
  private var waiting = false
  private var hasNext = false
  private var hasPrevious = false
  private var failed = false
  private var notificationKey = ""
  private var metadataKey = ""
  private val sleep = Runnable {
    if (waiting) finishPlayback() else player.pause()
    sleepUntil=0L
  }
  private val expire = Runnable { if ((!player.playWhenReady || player.playbackState==Player.STATE_ENDED) && !waiting) finishPlayback() }
  private val progress = object : Runnable {
    override fun run() {
      if (instance !== this@MediaNotificationService) return
      publish()
      handler.postDelayed(this, 1000)
    }
  }

  override fun onCreate() {
    super.onCreate()
    if (Build.VERSION.SDK_INT >= 26) {
      getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL, "Napstr", NotificationManager.IMPORTANCE_LOW))
    }
    session = MediaSessionCompat(this, "Napstr").apply {
      setCallback(object : MediaSessionCompat.Callback() {
        override fun onPlay() = control("play")
        override fun onPause() = control("pause")
        override fun onStop() = finishPlayback()
        override fun onSkipToNext() = control("next")
        override fun onSkipToPrevious() = control("previous")
        override fun onRewind() = control("rewind")
        override fun onFastForward() = control("forward")
        override fun onSeekTo(pos: Long) = seek(pos)
      })
      isActive = true
    }
    val http = DefaultHttpDataSource.Factory().setReadTimeoutMs(125000)
    Tone.load()
    player = ExoPlayer.Builder(this,AudioRenderers(this))
      .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this,http)))
      .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(8000,25000,700,1800).build())
      .setAudioAttributes(AudioAttributes.DEFAULT, true)
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_LOCAL)
      .build()
    gain=Core.prefs.getFloat("gain",1f)
    player.addListener(object : Player.Listener {
      override fun onEvents(player: Player, events: Player.Events) {
        if (instance !== this@MediaNotificationService) return
        publish()
        handler.removeCallbacks(expire)
        if (!player.playWhenReady && !waiting) handler.postDelayed(expire, 300000)
      }
      override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED) {
          val endedId=id
          handler.post {
            if (instance===this@MediaNotificationService && id==endedId) {
              if (Core.queue.size>1) select(nextIndex()) else handler.postDelayed(expire,300000)
            }
          }
        }
      }
      override fun onPlayerError(error: PlaybackException) {
        fail(error.errorCodeName)
      }
    })
    instance = this
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val op=intent?.action
    if (op=="select" && Core.current!=null) select(Core.index)
    else if(op!=null && id!=0L) control(op)
    else finishPlayback()
    return START_NOT_STICKY
  }

  val isPlaying get()=player.isPlaying
  val elapsed get()=player.currentPosition.coerceAtLeast(0)
  val length get()=player.duration.coerceAtLeast(0)
  val buffer get()=(player.bufferedPosition-elapsed).coerceAtLeast(0)
  val format get()=player.audioFormat
  val busy get()=waiting || player.playbackState==Player.STATE_BUFFERING
  var sleepUntil=0L
    private set
  fun timer(minutes:Int) {
    handler.removeCallbacks(sleep)
    sleepUntil=if(minutes>0) System.currentTimeMillis()+minutes*60000L else 0L
    if (minutes>0) handler.postDelayed(sleep,minutes*60000L)
  }

  fun select(index:Int) {
    val t=Core.queue.getOrNull(index)?:return
    Core.index=index
    val version=Core.generation.incrementAndGet().toLong()
    id=version
    val start=android.os.SystemClock.elapsedRealtime()
    title=t.title.take(250)
    artist=t.artist.take(250)
    failed=false
    waiting=true
    Core.lastError=""
    Core.network=JSONObject()
    Core.rate=0L
    Core.startup=0L
    Core.stage="Preparing"
    startTime=start
    handler.removeCallbacks(expire)
    player.stop()
    player.clearMediaItems()
    handler.removeCallbacks(progress)
    progress.run()
    Core.onChange?.invoke()
    Core.media.execute {
      if (Core.generation.get().toLong()!=version) return@execute
      val result=runCatching {
        if(t.podcast.isNotEmpty()) {
          require(t.podcast.startsWith("https://"))
          Uri.parse(t.podcast)
        } else {
          val data=Core.request(t.request("stream")).getJSONObject("data")
          if(data.has("file")) Uri.fromFile(java.io.File(data.getString("file")))
          else Uri.parse(data.getString("url"))
        }
      }
      handler.post {
        if(instance!==this || id!=version) return@post
        waiting=false
        result.onSuccess { uri ->
          try {
            player.repeatMode=if(Core.repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.play()
          } catch (e:RuntimeException){fail(e.message?:"Cannot open audio")}
        }.onFailure { fail(it.message?:"Could not load track") }
      }
    }
  }

  private var startTime=0L
  private fun fail(reason:String) {
    waiting=false
    failed=true
    Core.lastError=reason.take(200)
    Core.stage="Playback failed"
    Core.onFrame?.invoke()
    finishPlayback()
  }

  fun control(op:String) {
    when(op) {
      "play" -> if(!waiting) {
        if(player.playbackState==Player.STATE_ENDED)player.seekTo(0)
        player.play()
      }
      "pause" -> if(waiting)finishPlayback() else player.pause()
      "next" -> if(Core.queue.size>1) select(nextIndex())
      "previous" -> if(elapsed>3000) seek(0) else if(Core.queue.size>1)select((Core.index+Core.queue.size-1)%Core.queue.size)
      "forward" -> seek(elapsed+15000)
      "rewind" -> seek(elapsed-15000)
      "repeat" -> player.repeatMode=if(Core.repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }
  }
  var gain: Float
    get() = player.volume
    set(value) { player.volume = value.coerceIn(0f,1f) }
  private fun nextIndex() = (Core.index + if(Core.shuffle && Core.queue.size>1) (1 until Core.queue.size).random() else 1)%Core.queue.size
  fun seek(position:Long) {
    if (player.isCurrentMediaItemSeekable) player.seekTo(position.coerceIn(0,player.duration.coerceAtLeast(0)))
  }
  private fun button(op:String, index:Int): PendingIntent =
    PendingIntent.getService(this,index,Intent(this,javaClass).setAction(op),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  private fun publish() {
    if (instance !== this || failed) return
    val buffering = waiting || player.playbackState == Player.STATE_BUFFERING
    val active = player.isPlaying
    val duration = player.duration.coerceAtLeast(0)
    val pos = player.currentPosition.coerceAtLeast(0)
    val state = when {
      buffering -> PlaybackStateCompat.STATE_BUFFERING
      active -> PlaybackStateCompat.STATE_PLAYING
      else -> PlaybackStateCompat.STATE_PAUSED
    }
    hasNext = Core.queue.size>1
    hasPrevious = hasNext
    val key = "$id/$state/$duration/$hasNext/$hasPrevious"
    if (metadataKey != "$id/$duration") {
      session.setMetadata(MediaMetadataCompat.Builder()
        .putString(MediaMetadataCompat.METADATA_KEY_TITLE,title)
        .putString(MediaMetadataCompat.METADATA_KEY_ARTIST,artist)
        .putLong(MediaMetadataCompat.METADATA_KEY_DURATION,duration).build())
      metadataKey = "$id/$duration"
    }
    var actions = PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE
    if (player.isCurrentMediaItemSeekable) actions = actions or PlaybackStateCompat.ACTION_SEEK_TO or
      PlaybackStateCompat.ACTION_REWIND or PlaybackStateCompat.ACTION_FAST_FORWARD
    if (hasPrevious) actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
    if (hasNext) actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_NEXT
    session.setPlaybackState(PlaybackStateCompat.Builder().setActions(actions)
      .setState(state,pos,if (active) 1f else 0f).build())
    if (notificationKey != key) {
      val launch = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this,0,it,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      }
      val pause = active || buffering
      val notification = NotificationCompat.Builder(this,CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_napstrfy).setContentTitle(title).setContentText(artist)
        .setCategory(NotificationCompat.CATEGORY_TRANSPORT).setContentIntent(launch)
        .setOnlyAlertOnce(true).setSilent(true).setOngoing(pause)
        .addAction(android.R.drawable.ic_media_previous,"Previous",if(hasPrevious) button("previous",1) else null)
        .addAction(if(pause) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
          if(pause) "Pause" else "Play",button(if(pause) "pause" else "play",2))
        .addAction(android.R.drawable.ic_media_next,"Next",if(hasNext) button("next",3) else null)
        .setStyle(MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0,1,2)).build()
      try {
        if (notificationKey.isEmpty()) startForeground(NOTIFICATION,notification)
        else getSystemService(NotificationManager::class.java).notify(NOTIFICATION,notification)
        notificationKey = key
      } catch (_: RuntimeException) {
        fail("Android could not start playback")
        return
      }
    }
    if (active && Core.startup==0L) {
      Core.startup = android.os.SystemClock.elapsedRealtime()-startTime
      Core.current?.let(Core::remember)
    }
    Core.stage=when {
      waiting -> "Preparing"
      buffering -> "Buffering"
      active -> "Playing"
      player.playbackState==Player.STATE_ENDED -> "Finished"
      else -> "Paused"
    }
    Core.onFrame?.invoke()
  }

  fun finishPlayback() {
    handler.removeCallbacksAndMessages(null)
    if (instance === this) {
      instance = null
      if (!failed) Core.stage="Stopped"
      Core.onFrame?.invoke()
    }
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }
  override fun onTaskRemoved(rootIntent: Intent?) {
    finishPlayback()
    super.onTaskRemoved(rootIntent)
  }
  override fun onDestroy() {
    if (instance === this) instance = null
    handler.removeCallbacksAndMessages(null)
    player.release()
    session.release()
    super.onDestroy()
  }
  override fun onBind(intent: Intent?): IBinder? = null
}
