package pro.sabino.napstr

import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.view.*
import android.widget.*
import android.text.TextUtils
import kotlin.math.*

/** Transport, equalizer and queue use the same live service as the modern skin. */
class RetroPlayer(
    private val ui:Style, private val song:Song?, private val select:(Int)->Unit,
    private val menu:()->Unit,private val toggle:()->Unit,private val stats:()->Unit,
    private val openQueue:()->Unit, private val navigate:(Int)->Unit,
    private val download:()->Unit
) {
    private val ctx=ui.ctx
    private val s=ui.s
    private val service get()=MediaNotificationService.instance
    private val index get()=Core.index
    private val title get()=song?.title?:"Choose a song"
    private var dragging=false
    private lateinit var clockView:TextView
    private lateinit var state:TextView
    private lateinit var seek:SeekBar
    private lateinit var play:ImageButton
    private var pause:ImageButton?=null
    private var codec:TextView?=null
    private var radio:TextView?=null
    private var trackTime:TextView?=null
    private var wasPlaying:Boolean?=null
    private val faders=mutableListOf<Fader>()
    private val tracks get()=if(Core.queue.isEmpty())Core.library.ifEmpty{Core.trending} else Core.queue

    fun build(c:LinearLayout){
        c.pad(0)
        if(s.amp)amp(c) else wave(c)
    }

    // Measure the available viewport after window and navigation insets.
    // Only the playlist or visualization stretches, never the control targets.
    private fun fit(parent: LinearLayout, flexible: View, minimum: Int) {
        val viewport = parent.parent as ScrollView
        parent.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
            val fixed=(0 until parent.childCount).sumOf { parent.getChildAt(it).height }-flexible.height
            val height=(viewport.height-fixed).coerceAtLeast(ctx.dp(minimum))
            if (flexible.layoutParams.height!=height) {
                flexible.layoutParams=flexible.layoutParams.apply{this.height=height}
            }
        }
    }
    private fun LinearLayout.key(label:String,action:()->Unit)=ui.text(label,12,true,s.ink,true).apply{
        setOnClickListener{action()};background=ui.button()
    }

    private fun transportKey(symbol:Int,label:String,action:()->Unit):ImageButton=
        ui.icon(symbol,label,s.ink,false,action).apply {
            setImageDrawable(TransportGlyph(symbol,s.ink))
            pad(if(s.amp)9 else 12)
            background=StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_pressed),MetalKey(s,true,s.wave))
                addState(intArrayOf(),MetalKey(s,false,s.wave))
            }
        }

    private fun rail(volume:Boolean=false):SeekBar {
        val height=ctx.dp(if(volume)8 else 13)
        val fill=if(s.amp) {
            if(volume)ui.grad(color("e18020"),color("f1b24c")) else ui.grad(s.top,s.panel)
        } else ui.grad(color("91c68e"),color("b7dbab"))
        val bg=if(s.amp)ui.grad(color("101022"),s.panel) else ui.grad(color("828ca8"),Color.WHITE,radius=7)
        val thumb=if(s.amp)ui.grad(color("fff7bf"),color("a78c53"),s.trim,color("856735")) else
            ui.grad(color("f4faff"),s.metal,color("ffffff"),radius=3)
        thumb.setStroke(ctx.dp(2),if(s.amp)color("63502f")else color("40933f"))
        thumb.setSize(ctx.dp(if(volume)18 else 32),ctx.dp(21))
        val layers=LayerDrawable(arrayOf(bg,ClipDrawable(fill,Gravity.LEFT,ClipDrawable.HORIZONTAL)))
        layers.setId(0,android.R.id.background);layers.setId(1,android.R.id.progress)
        layers.setLayerHeight(0,height);layers.setLayerHeight(1,height)
        layers.setLayerGravity(0,Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
        layers.setLayerGravity(1,Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
        return SeekBar(ctx).apply {
            progressTintList=null;progressBackgroundTintList=null;thumbTintList=null
            progressDrawable=layers;this.thumb=thumb;splitTrack=false
            pad(if(volume)10 else 17,0)
            contentDescription=if(volume)"Volume" else "Playback position"
            max=if(volume)100 else 10000
            if(volume)progress=(Core.prefs.getFloat("gain",1f)*100).roundToInt()
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onStartTrackingTouch(v:SeekBar){if(!volume)dragging=true}
                override fun onStopTrackingTouch(v:SeekBar){
                    if(volume)Core.prefs.edit().putFloat("gain",v.progress/100f).apply()
                    else{service?.let{it.seek(it.length*v.progress/10000)};dragging=false}
                }
                override fun onProgressChanged(v:SeekBar,pos:Int,user:Boolean){
                    if(!user)return
                    if(volume)service?.gain=pos/100f
                    else service?.let{clockView.text=clock(it.length*pos/10000)}
                }
            })
        }
    }

    private fun titleBar(parent:LinearLayout,label:String) {
        val bar=parent.put(ui.row(),MATCH,26)
        bar.background=ui.grad(s.top,s.panel,s.top)
        bar.put(View(ctx).apply{background=Rails(s)},0,20,1f)
        bar.put(ui.text(label,13,true,s.fg,true).apply{letterSpacing=.09f;pad(9,0)},WRAP,26)
        bar.put(View(ctx).apply{background=Rails(s)},0,20,1f)
    }
    private fun led(label:String,on:Boolean,action:(Boolean)->Unit):TextView{
        var flag=on
        val led=GradientDrawable().apply{setSize(ctx.dp(9),ctx.dp(7));setStroke(ctx.dp(1),Color.BLACK)}
        fun update(){led.setColor(if(flag)s.accent else color("434a52"))}
        update()
        return ui.text(label,11,true,s.ink,true).apply{
            background=ui.button();pad(6,1);compoundDrawablePadding=ctx.dp(3)
            setCompoundDrawablesWithIntrinsicBounds(led,null,null,null)
            setOnClickListener{flag=!flag;isSelected=flag;update();action(flag)}
            isSelected=flag
        }
    }
    private fun amp(c:LinearLayout){
        val unit=c.put(ui.col().apply{background=ui.frame();pad(8,5)})
        val deck=unit.put(ui.row(),MATCH,87)
        val screen=deck.put(ui.col().apply{background=ui.frame(true,s.display);pad(6,4)},0,MATCH,.39f)
        clockView=screen.put(Counter(ctx,s).apply{text="0:00"},MATCH,42)
        screen.put(MeterView(ctx,false),MATCH,0,1f)
        deck.put(View(ctx),6,1)
        val right=deck.put(ui.col(),0,MATCH,.61f)
        val songName=if(song==null)title else "${index+1}. "+listOf(song.artist,title).filter{it.isNotBlank()}.joinToString(" - ")
        right.put(ui.text(songName,14,true,s.accent).apply{
            background=ui.frame(true,s.display);pad(6,0);isSingleLine=true;ellipsize=TextUtils.TruncateAt.MARQUEE
            isSelected=true;marqueeRepeatLimit=-1;setOnClickListener{menu()}
        },MATCH,39)
        val details=right.put(ui.row(),MATCH,0,1f)
        codec=details.put(ui.text(song?.format?:"—",11,true,s.accent,true).apply{background=ui.frame(true,s.display)},0,24,1f)
        radio=details.put(ui.text("",11,true,s.fg,true),0,30,1.1f)
        details.put(ui.icon(R.drawable.ic_ellipsis_vertical,"Track menu",s.ink,true){menu()},44,41)
        val settings=unit.put(ui.row(),MATCH,42)
        settings.put(ui.icon(R.drawable.ic_volume_2,"Mute",s.ink,true){
            service?.let{it.gain=if(it.gain==0f)Core.prefs.getFloat("gain",1f)else 0f}
        },43,38)
        settings.put(rail(true),0,42,1f)
        settings.put(led("SHUFFLE",Core.shuffle){Core.shuffle=it},90,36)
        settings.put(led("REPEAT",Core.repeat){Core.repeat=it;service?.control("repeat")},81,36)
        seek=unit.put(rail(),MATCH,41)
        val keys=unit.put(ui.row(),MATCH,47)
        keys.put(transportKey(R.drawable.ic_skip_back,"Previous"){step(-1)},0,45,1f)
        play=keys.put(transportKey(R.drawable.ic_play,"Play"){if(service?.isPlaying!=true)toggle()},0,45,1f)
        pause=keys.put(transportKey(R.drawable.ic_pause,"Pause"){service?.control("pause")},0,45,1f)
        keys.put(transportKey(R.drawable.ic_x,"Stop"){service?.finishPlayback()},0,45,1f)
        keys.put(transportKey(R.drawable.ic_skip_forward,"Next"){step(1)},0,45,1f)
        keys.put(View(ctx),6,1)
        keys.put(ui.icon(R.drawable.ic_list_music,"Queue",s.ink,true){openQueue()},0,44,1f)
        keys.put(ui.icon(R.drawable.ic_download,"Download",s.ink,true){download()},0,44,1f)
        state=unit.put(ui.text("",12,true,s.accent,true).apply{setBackgroundColor(s.display);setOnClickListener{stats()}},MATCH,33)

        val eq=c.put(ui.col().apply{background=ui.frame();pad(6,3)})
        titleBar(eq,"NAPSTR EQUALIZER")
        val modes=eq.put(ui.row(),MATCH,42)
        val enabled=modes.put(led("ON",Tone.enabled){Tone.enabled=it;Tone.save();faders.forEach{f->f.invalidate()}},58,38)
        modes.put(modes.key("FLAT"){setPreset("Flat")},62,38)
        modes.put(ui.text("±12 dB",12,true,s.trim,true),0,36,1f)
        modes.put(modes.key("PRESETS"){
            android.app.AlertDialog.Builder(ctx).setTitle("Equalizer presets")
                .setItems(Tone.presets.keys.toTypedArray()){_,i->
                    setPreset(Tone.presets.keys.elementAt(i))
                    if(!Tone.enabled)enabled.performClick()
                }.show()
        },91,38)
        val strips=eq.put(ui.row(),MATCH,130)
        Tone.labels.forEachIndexed{i,label->
            val col=strips.put(ui.col(),0,MATCH,1f)
            faders.add(col.put(Fader(ctx,i,s),MATCH,0,1f))
            col.put(ui.text(label,10,true,s.fg,true),MATCH,20)
            if(i==0)strips.put(View(ctx).apply{setBackgroundColor(s.top)},4,120)
        }
        val list=c.put(ui.col().apply{background=ui.frame();pad(7,4)})
        titleBar(list,"NAPSTR PLAYLIST")
        val rows=trackRows(list,false)
        fit(c,rows,56)
        val actions=list.put(ui.row(),MATCH,48)
        actions.put(actions.key("ADD"){navigate(1)},0,40,1f)
        actions.put(actions.key("LIBRARY"){navigate(2)},0,40,1.4f)
        actions.put(actions.key("INFO"){stats()},0,40,1f)
        actions.put(actions.key("LIST"){openQueue()},0,40,1f)
    }
    private fun setPreset(name:String){
        val values=Tone.presets.getValue(name)
        values.forEachIndexed{i,v->faders[i].progress=v+12}
        Tone.save()
    }
    private fun step(delta:Int){
        if(service!=null)service?.control(if(delta<0)"previous" else "next")
        else if(tracks.isNotEmpty())select((index+delta+tracks.size)%tracks.size)
    }
    private fun trackRows(parent:LinearLayout,wave:Boolean):ListView{
        val items=tracks
        val list=ListView(ctx).apply{
            divider=null;setBackgroundColor(if(wave)s.panel else s.display)
            isVerticalScrollBarEnabled=true;isScrollbarFadingEnabled=false
            adapter=object:BaseAdapter(){
                override fun getCount()=items.size
                override fun getItem(i:Int)=items[i]
                override fun getItemId(i:Int)=i.toLong()
                override fun getView(i:Int,old:View?,host:ViewGroup):View{
                    val t=items[i]
                    val label=old as? TextView ?: ui.text("",if(wave)12 else 15,true).apply{
                        pad(6,0);height=ctx.dp(44);if(wave)maxLines=2
                    }
                    val current=Core.current!=null && index==i
                    label.text=if(wave)t.title else "${i+1}. "+listOf(t.artist,t.title).filter{it.isNotBlank()}.joinToString(" - ")
                    label.setBackgroundColor(if(current&&wave)s.display else if(current)s.top else Color.TRANSPARENT)
                    label.setTextColor(if(wave&&!current)s.fg else s.accent)
                    return label
                }
            }
            setOnItemClickListener{_,_,i,_->select(i)}
            setSelection(index)
        }
        list.setOnTouchListener { v,event ->
            if(event.actionMasked==MotionEvent.ACTION_DOWN && (v.canScrollVertically(1)||v.canScrollVertically(-1)))v.parent.requestDisallowInterceptTouchEvent(true)
            false
        }
        if(wave)parent.put(list,MATCH,0,1f)
        else parent.put(list,MATCH,68)
        return list
    }
    private fun wave(c:LinearLayout){
        val wide=ctx.resources.configuration.screenWidthDp>=620
        val viewH=320
        val panel=c.put(ui.row().apply{background=ui.grad(s.metal,s.top,across=true);pad(4,2)},MATCH,viewH)
        fit(c,panel,320)
        val side=panel.put(ui.col().apply{background=ui.grad(Color.WHITE,s.metal,across=true)},if(wide)132 else 81,MATCH)
        val tools=listOf("Now\nPlaying" to {navigate(3)}, "Media\nGuide" to {navigate(0)}, "Media\nLibrary" to {navigate(2)}, "Search" to {navigate(1)}, "Queue" to openQueue,"Statistics" to stats)
        tools.forEachIndexed{i,(name,action)->
            side.put(ui.text(name,if(wide)15 else 12,true,s.ink).apply{
                maxLines=2;pad(7,0);background=if(i==0)ui.grad(color("d6eaff"),s.metal,across=true) else null
                setOnClickListener{action()}
            },MATCH,0,1f)
            side.put(View(ctx).apply{setBackgroundColor(mix(s.metal,s.top,.35f))},MATCH,1)
        }
        val stage=panel.put(ui.col().apply{setBackgroundColor(s.display)},0,MATCH,if(wide)2.1f else 1.45f)
        stage.put(ui.text(title,if(wide)23 else 17,true,Color.WHITE).apply{
            pad(8);maxLines=2;setOnClickListener{menu()}
        },MATCH,73)
        stage.put(MeterView(ctx,true),MATCH,0,1f)
        val pane=panel.put(ui.col().apply{setBackgroundColor(s.panel)},0,MATCH,1f)
        pane.put(ui.text("Playlist",12,true,s.fg,true).apply{setBackgroundColor(s.top);setOnClickListener{openQueue()}},MATCH,44)
        val size=if(wide)128 else 82
        val art=pane.put(ui.col().apply{gravity=Gravity.CENTER;pad(2,8)})
        val picture=if(song!=null)ui.cover(song,size) else ImageView(ctx)
        picture.background=ColorDrawable(color("282f4b"))
        picture.setImageDrawable(Note())
        picture.setOnClickListener{menu()}
        art.put(picture,size,size)
        art.put(ui.text(title,12,false,Color.WHITE,true),MATCH,26)
        trackRows(pane,true)
        val strip=c.put(ui.row().apply{setBackgroundColor(color("212741"));pad(6,0)},MATCH,44)
        strip.put(ui.icon(R.drawable.ic_ellipsis_vertical,"Track menu",Color.WHITE){menu()},41,44)
        strip.put(ui.text("Visualization",12,false,s.fg),0,44,1f)
        trackTime=strip.put(ui.text("",12,false,Color.WHITE),WRAP,44)
        val status=c.put(ui.row().apply{setBackgroundColor(s.display);setOnClickListener{stats()};pad(10,0)},MATCH,42)
        state=status.put(ui.text("",14,true,s.accent),0,MATCH,1f)
        clockView=status.put(ui.text("",15,true,s.accent,true),68,MATCH)
        val foot=c.put(ui.col().apply{background=WavePanel(s,false);pad(7,6)})
        seek=foot.put(rail(),MATCH,42)
        val keys=foot.put(ui.row(),MATCH,62)
        play=keys.put(transportKey(R.drawable.ic_play,"Play"){toggle()},59,59)
        keys.put(transportKey(R.drawable.ic_x,"Stop"){service?.finishPlayback()},0,45,1f)
        keys.put(transportKey(R.drawable.ic_skip_back,"Previous"){step(-1)},0,45,1f)
        keys.put(transportKey(R.drawable.ic_skip_forward,"Next"){step(1)},0,45,1f)
        keys.put(ui.icon(R.drawable.ic_volume_2,"Mute",s.ink,false){service?.let{it.gain=if(it.gain==0f)1f else 0f}},0,44,1f)
        keys.put(rail(true),0,46,2.1f)
        keys.put(ui.icon(R.drawable.ic_download,"Download",s.ink,false){download()},0,44,1f)
        val modes=foot.put(ui.row().apply{pad(4,1)},MATCH,53)
        modes.put(led("Shuffle",Core.shuffle){Core.shuffle=it},0,41,1f)
        modes.put(View(ctx),s.gap,1)
        modes.put(led("Repeat",Core.repeat){Core.repeat=it;service?.control("repeat")},0,41,1f)
        modes.put(View(ctx),s.gap,1)
        modes.put(modes.key("Queue"){openQueue()},0,41,1f)
    }

    fun update(pos:Long,total:Long,active:Boolean,feedback:String) {
        if(!dragging){
            clockView.text=clock(pos)
            seek.isEnabled=total>0
            seek.progress=if(total>0)(pos*10000/total).toInt() else 0
        }
        state.text=if(s.wave&&active)"▶   $feedback" else feedback
        trackTime?.text="Total Time: "+clock(total)
        val format=service?.format
        val kb=if(format!=null&&format.bitrate>0)"${format.bitrate/1000} kbps" else song?.format.orEmpty()
        codec?.text=kb
        radio?.text=if(format!=null&&format.sampleRate>0)"${format.sampleRate/1000} kHz" else ""
        if(wasPlaying!=active){
            if(s.wave){
                play.setImageDrawable(TransportGlyph(if(active)R.drawable.ic_pause else R.drawable.ic_play,s.ink))
                play.contentDescription=if(active)"Pause" else "Play"
            }
            pause?.isSelected=active
            wasPlaying=active
        }
    }
}

class Note:Surface(){
    override fun paint(c:Canvas){
        c.scale(w/100f,h/100f)
        val path=Path()
        path.moveTo(56f,5f);path.lineTo(56f,64f);path.lineTo(61f,64f);path.lineTo(61f,19f)
        path.cubicTo(72f,21f,77f,29f,73f,40f)
        path.cubicTo(91f,24f,73f,14f,61f,5f);path.close()
        p.shader=LinearGradient(56f,5f,80f,27f,color("b7c2ec"),color("343854"),Shader.TileMode.CLAMP)
        c.drawPath(path,p)
        c.rotate(-32f,42f,65f)
        p.shader=RadialGradient(39f,59f,22f,intArrayOf(color("c4cae5"),color("7e87a5"),color("373f61"),color("8e93b5")),null,Shader.TileMode.CLAMP)
        c.drawOval(22f,51f,62f,79f,p)
    }
}
