package pro.sabino.napstr

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import kotlin.math.roundToInt

/** The Media Player frame stays mounted. Pages own only the center viewport. */
class WaveWindow(
    private val ui:Style, root:LinearLayout, val content:LinearLayout,
    private val deck:RetroPlayer, navigate:(Int)->Unit, private val queue:()->Unit,
    private val options:()->Unit, stats:()->Unit
) {
    private val ctx=ui.ctx
    private val s=ui.s
    private val width=ctx.resources.configuration.screenWidthDp
    private val wide=width>=700
    private val labels=listOf("Now Playing","Media Guide","Media Library","Search","Queue")
    private val pages=listOf(3,0,2,1,4)
    private val buttons=mutableListOf<TextView>()
    private val pane=ui.col()
    private val now=ui.text("",14,true,s.fg)
    private val timer=ui.text("",12,false,s.accent,true)
    private val title=ui.text("",13,true,s.fg,true)
    private val art=ImageView(ctx)
    private val queueList=FrameLayout(ctx)
    private val panel=ui.row()
    private val transport=ui.col()
    private val rail=ui.col()
    private var currentPage=0
    private var queueKey=""
    private var keyboard=false
    private var previousWidth=-1

    init {
        root.put(panel,MATCH,0,1f)
        panel.setBackgroundColor(s.metal);panel.pad(3,1)
        rail.background=ui.grad(Color.WHITE,s.metal,across=true)
        val sidePanel=ScrollView(ctx).apply {isFillViewport=true;addView(rail)}
        panel.put(sidePanel,if(wide)s.rail else 77,MATCH)
        pages.forEachIndexed{i,page->
            val name=labels[i]
            val button=ui.text(if(wide)name else name.replace(' ','\n'),if(wide)14 else 12,true,s.ink).apply{
                pad(if(wide)13 else 7,3);maxLines=2
                contentDescription=name
                setOnClickListener{if(page==4)queue() else navigate(page)}
            }
            rail.put(button,MATCH,if(wide)48 else 68)
            rail.put(View(ctx).apply{setBackgroundColor(mix(s.metal,s.top,.42f))},MATCH,1)
            buttons.add(button)
        }
        rail.put(View(ctx),MATCH,0,1f)
        rail.put(ImageView(ctx).apply{setImageResource(R.drawable.napstr);pad(8)
            background=ui.grad(s.metal,s.top);contentDescription="Playback stats";setOnClickListener{stats()}
        },MATCH,48)
        panel.put(content,0,MATCH,1f)
        content.setBackgroundColor(s.bg)
        panel.put(pane,0,MATCH)
        pane.setBackgroundColor(s.panel)
        pane.put(ui.text("Playlist",13,true,s.fg,true).apply{
            setBackgroundColor(s.top);setOnClickListener{queue()}
        },MATCH,44)
        val artBox=pane.put(FrameLayout(ctx),MATCH,0,.45f)
        artBox.addView(art,FrameLayout.LayoutParams(ctx.dp(89),ctx.dp(89),Gravity.CENTER))
        artBox.addOnLayoutChangeListener{_,l,t,r,b,_,_,_,_->
            val size=minOf(r-l-ctx.dp(10),b-t-ctx.dp(5),ctx.dp(156)).coerceAtLeast(1)
            if(art.layoutParams.width!=size)art.layoutParams=art.layoutParams.apply{width=size;height=size}
        }

        art.setOnClickListener{options()}
        pane.put(title,MATCH,30)
        title.setOnClickListener{options()}
        pane.put(queueList,MATCH,0,.55f)
        panel.addOnLayoutChangeListener{_,l,_,r,_,_,_,_,_->
            if(previousWidth!=r-l){previousWidth=r-l;resizePane()}
        }
        val readout=root.put(ui.row().apply{setBackgroundColor(s.display);pad(5,0)},MATCH,39)
        readout.put(ui.icon(R.drawable.ic_ellipsis_vertical,"Track menu",s.fg){options()},44,39)
        readout.put(now,0,MATCH,1f)
        now.setOnClickListener{navigate(3)}
        readout.put(timer,if(wide)270 else 130,MATCH)
        timer.setOnClickListener{stats()}
        root.put(transport)
        deck.waveControls(transport,wide)
    }

    private fun resizePane(){
        val visible=!keyboard && (wide || currentPage==3)
        pane.visibility=if(visible)View.VISIBLE else View.GONE
        if(visible && panel.width>0){
            val railWidth=ctx.dp(if(wide)s.rail else 77)
            val available=panel.width-panel.paddingLeft-panel.paddingRight-railWidth
            val target=if(wide)(available*s.share/100f).roundToInt().coerceIn(ctx.dp(160),ctx.dp(390))
                else (available*.40f).roundToInt().coerceAtLeast(ctx.dp(86))
            if(pane.layoutParams.width!=target)pane.layoutParams=pane.layoutParams.apply{width=target}
        }
    }
    fun keyboard(open:Boolean){
        if(keyboard==open)return
        keyboard=open
        transport.visibility=if(open)View.GONE else View.VISIBLE
        resizePane()
    }
    fun page(page:Int){
        currentPage=page
        resizePane()
        buttons.forEachIndexed { i,b ->
            val selected=pages[i]==page
            b.isSelected=selected
            b.background=if(selected)ui.grad(mix(Color.WHITE,s.metal,.56f),s.metal,across=true)else null
            val marker=if(selected)GradientDrawable().apply{
                setColor(s.top);setSize(ctx.dp(4),ctx.dp(26))
            }else null
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,marker,null)
        }
        refreshQueue()
    }
    fun refreshQueue(){
        val items=Core.queue.ifEmpty{Core.library.ifEmpty{Core.trending}}
        val selected=Core.current
        val key="${Core.generation.get()}:${items.size}:${System.identityHashCode(items)}:${selected?.id}"
        if(key==queueKey)return
        queueKey=key
        val song=selected ?: items.firstOrNull()
        title.text=song?.title?:"Queue empty"
        title.pad(5,0)
        art.tag=song?.id
        art.background=ColorDrawable(mix(s.panel,s.display,.32f))
        art.setImageDrawable(Note())
        art.scaleType=ImageView.ScaleType.FIT_CENTER
        if(song!=null)Catalog.art(art,song)
        queueList.removeAllViews()
        val host=ui.col()
        queueList.addView(host)
        deck.trackRows(host,true)
    }
    fun stage(body:FrameLayout){
        val view=ui.col().apply{setBackgroundColor(s.display)}
        val song=Core.current
        view.put(ui.text(song?.title?:"Now Playing",if(wide)22 else 16,true,s.fg).apply{
            maxLines=2;pad(13,5);setOnClickListener{options()}
        },MATCH,55)
        view.put(MeterView(ctx,true),MATCH,0,1f)
        val meta=view.put(ui.row().apply{setBackgroundColor(mix(s.panel,s.display,.44f));pad(8,0)},MATCH,40)
        meta.put(ui.text(song?.artist?.ifBlank{"Visualization"}?:"Visualization",13,false,s.fg),0,MATCH,1f)
        if(wide)meta.put(ui.text(song?.format.orEmpty(),12,true,s.dim),WRAP,MATCH)
        body.addView(view)
    }
    fun update(pos:Long,length:Long,active:Boolean,status:String){
        val t=Core.current
        val message=if(t==null)"Choose a track" else (if(active)"▶  " else "")+status+"   ·   "+t.title
        if(now.text!=message)now.text=message
        now.setTextColor(s.accent)
        timer.text=clock(pos)+" / "+clock(length)
        deck.update(pos,length,active,status)
    }
}
