package pro.sabino.napstr

import android.graphics.*
import android.graphics.drawable.*
import android.content.res.ColorStateList
import android.view.*
import android.widget.*
import android.content.Context
import kotlin.math.roundToInt

fun color(s:String)=Color.parseColor("#"+s)
fun Context.dp(n:Int)=(resources.displayMetrics.density*n).roundToInt()
fun View.pad(h:Int,v:Int=h){setPadding(context.dp(h),context.dp(v),context.dp(h),context.dp(v))}
const val MATCH=ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP=ViewGroup.LayoutParams.WRAP_CONTENT
fun <T:View> LinearLayout.put(v:T,w:Int=MATCH,h:Int=WRAP,weight:Float=0f):T {
    addView(v,LinearLayout.LayoutParams(if(w<0)w else context.dp(w),if(h<0)h else context.dp(h),weight))
    return v
}
enum class Skin(val label:String,background:String,face:String,text:String,sub:String,highlight:String,base:String){
    MODERN("Napstr","101014","292735","ffffff","bdbbc9","bcadff","302550"),
    CLASSIC("Napstr 98","c0c0c0","c0c0c0","101010","353535","000080","008080"),
    AMP("Winamp","171723","383848","f5f5ff","bdbccd","a7ff2c","262638"),
    WAVE("Windows Media Player","061431","143a70","ffffff","c2dfff","7de6ff","125893");
    val bg=color(background)
    val panel=color(face)
    val fg=color(text)
    val dim=color(sub)
    val accent=color(highlight)
    val top=color(base)
    val classic get()=this==CLASSIC
    val amp get()=this==AMP
    val wave get()=this==WAVE
    val modern get()=this==MODERN
}

private class Bevel(val skin:Skin,val inset:Boolean,val base:Int,val scale:Float):Drawable(){
    private val paint=Paint()
    override fun draw(c:Canvas){
        val r=bounds
        val d=scale.roundToInt().coerceAtLeast(1)
        paint.color=base
        c.drawRect(r,paint)
        val colors=if(skin.classic)intArrayOf(Color.WHITE,color("dfdfdf"),color("404040"),color("808080"))
            else intArrayOf(color("9999ae"),color("59596d"),color("08080f"),color("222233"))
        for(i in 0..1){
            val left=r.left+i*d;val top=r.top+i*d;val right=r.right-i*d;val bottom=r.bottom-i*d
            paint.color=colors[i+if(inset)2 else 0]
            c.drawRect(left.toFloat(),top.toFloat(),right.toFloat(),(top+d).toFloat(),paint)
            c.drawRect(left.toFloat(),top.toFloat(),(left+d).toFloat(),bottom.toFloat(),paint)
            paint.color=colors[i+if(inset)0 else 2]
            c.drawRect(left.toFloat(),(bottom-d).toFloat(),right.toFloat(),bottom.toFloat(),paint)
            c.drawRect((right-d).toFloat(),top.toFloat(),right.toFloat(),bottom.toFloat(),paint)
        }
    }
    override fun setAlpha(value:Int){paint.alpha=value}
    override fun setColorFilter(value:ColorFilter?){paint.colorFilter=value}
    @Deprecated("Deprecated by Android") override fun getOpacity()=PixelFormat.OPAQUE
}
class Style(val ctx:Context,val s:Skin) {
    fun grad(vararg colors:Int,radius:Int=0,across:Boolean=false):GradientDrawable =
        GradientDrawable(if(across)GradientDrawable.Orientation.LEFT_RIGHT else GradientDrawable.Orientation.TOP_BOTTOM,colors)
            .apply{cornerRadius=ctx.dp(radius).toFloat()}
    fun frame(inset:Boolean=false,base:Int=s.panel,radius:Int=8):Drawable=when{
        s.modern->grad(base,base,radius=radius)
        s.wave->grad(color("579ade"),color("27568d"),base,color("0a224e"),radius=radius).apply{setStroke(ctx.dp(1),color("649cd5"))}
        else->Bevel(s,inset,base,ctx.resources.displayMetrics.density)
    }
    fun button(selected:Boolean=false):Drawable=StateListDrawable().apply{
        val fill=when{selected&&s.classic->color("dedede");selected&&s.amp->color("151722");selected&&s.modern->s.accent;else->s.panel}
        addState(intArrayOf(android.R.attr.state_pressed),frame(true,if(s.classic)color("d0d0d0")else s.top,21))
        addState(intArrayOf(),frame(selected,fill,21))
    }
    fun row()=LinearLayout(ctx).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    fun col()=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
    fun text(label:String,size:Int=15,bold:Boolean=false,ink:Int=s.fg,center:Boolean=false)=TextView(ctx).apply{
        text=label;textSize=size.toFloat();setTextColor(ink)
        gravity=if(center)Gravity.CENTER else Gravity.CENTER_VERTICAL
        typeface=Typeface.create(if(s.amp)"monospace" else "sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
        maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;includeFontPadding=false
    }
    fun key(label:String,selected:Boolean=false,action:()->Unit)=text(label,14,true,
        if(selected&&s.modern)s.bg else if(selected&&!s.classic)s.accent else s.fg,true).apply {
        background=button(selected);pad(14,10);minHeight=ctx.dp(46);setOnClickListener{action()}
    }
    fun icon(image:Int,label:String,tint:Int=s.fg,boxed:Boolean=false,action:()->Unit)=ImageButton(ctx).apply{
        background=if(boxed)button() else null;setImageResource(image);setColorFilter(tint)
        scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription=label;pad(11)
        setOnClickListener{action()}
    }
    fun cover(t:Song,size:Int):ImageView=ImageView(ctx).apply{
        scaleType=ImageView.ScaleType.CENTER_CROP
        layoutParams=LinearLayout.LayoutParams(ctx.dp(size),ctx.dp(size))
        bindArt(t)
    }
    fun ImageView.bindArt(t:Song) {
        tag=t.id
        val hue=(t.id.hashCode().toLong() and 0xffffffffL)%360
        background=grad(Color.HSVToColor(floatArrayOf(hue.toFloat(),.6f,.74f)),
            Color.HSVToColor(floatArrayOf((hue+60f)%360,.81f,.32f)),radius=if(s.modern)5 else 0)
        scaleType=ImageView.ScaleType.FIT_CENTER
        setImageDrawable(Vinyl(Color.HSVToColor(floatArrayOf((hue+15f)%360,.75f,.9f))))
        Catalog.art(this,t)
    }
}
