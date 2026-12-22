package pro.sabino.napstr

import android.graphics.*
import android.graphics.drawable.Drawable
import android.content.Context
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.min

fun mix(a:Int,b:Int,f:Float)=ColorUtils.blendARGB(a,b,f)
abstract class Surface:Drawable(){
    protected val p=Paint(Paint.ANTI_ALIAS_FLAG)
    protected var w=0f
    protected var h=0f
    protected var d=1f
    override fun draw(canvas:Canvas) {
        w=bounds.width().toFloat();h=bounds.height().toFloat()
        if(w<1 || h<1)return
        d=android.content.res.Resources.getSystem().displayMetrics.density
        canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        paint(canvas)
        canvas.restore()
    }
    abstract fun paint(c:Canvas)
    fun rect(c:Canvas,x:Float,y:Float,right:Float,bottom:Float,ink:Int) {
        p.shader=null;p.color=ink;c.drawRect(x,y,right,bottom,p)
    }
    fun gradient(y:Float,end:Float,vararg colors:Int) {
        p.color=Color.WHITE
        p.shader=LinearGradient(0f,y,0f,end,colors,null,Shader.TileMode.CLAMP)
    }
    override fun setAlpha(alpha:Int){}
    override fun setColorFilter(filter:ColorFilter?){}
    @Deprecated("Deprecated by Android") override fun getOpacity()=PixelFormat.TRANSLUCENT
}

class AmpFrame(private val s:Skin):Surface(){
    override fun paint(c:Canvas){
        val light=mix(s.panel,Color.WHITE,.28f)
        rect(c,0f,0f,w,h,color("101018"))
        rect(c,d,d,w-d,h-d,light)
        rect(c,d*2,d*2,w-d,h-d,color("11111d"))
        gradient(0f,h,mix(s.panel,Color.BLACK,.34f),s.panel,s.panel,mix(s.panel,Color.BLACK,.24f))
        c.drawRect(3*d,3*d,w-3*d,h-3*d,p)
        rect(c,w-d*3,3*d,w-d*2,h-3*d,s.top)
    }
}

class Rails(private val s:Skin):Surface(){
    override fun paint(c:Canvas){
        val y=h/2
        rect(c,0f,y-4*d,w,y+4*d,color("151525"))
        gradient(y-3*d,y+3*d,color("886c3a"),mix(s.trim,Color.WHITE,.72f),s.trim,color("67532a"),s.trim)
        c.drawRect(d,y-3*d,w-d,y+3*d,p)
        rect(c,d,y-.55f*d,w-d,y+.55f*d,color("5a5668"))
    }
}

class MetalKey(private val s:Skin,private val pressed:Boolean=false,private val round:Boolean=false):Surface(){
    override fun paint(c:Canvas) {
        val face=if(pressed)mix(s.metal,s.ink,.34f)else s.metal
        val hi=mix(face,Color.WHITE,.82f)
        val lo=mix(face,s.ink,.55f)
        if(s.amp){
            val edge=if(pressed)lo else hi
            val shade=if(pressed)hi else lo
            rect(c,0f,0f,w,h,color("151623"))
            rect(c,d,d,w-d,h-d,shade)
            rect(c,d,d,w-3*d,h-3*d,edge)
            rect(c,2*d,2*d,w-4*d,h-4*d,mix(hi,face,.35f))
            gradient(0f,h,face,mix(face,Color.WHITE,.15f),mix(face,lo,.26f))
            c.drawRect(3*d,3*d,w-4*d,h-4*d,p)
            rect(c,4*d,h-4*d,w-4*d,h-3*d,mix(face,lo,.45f))
        }else{
            val radius=if(round)min(w,h)/2 else d*4
            val x=if(round)(w-min(w,h))/2+1.6f*d else d
            val y=if(round)(h-min(w,h))/2+1.6f*d else d
            gradient(0f,h,lo,Color.WHITE)
            c.drawRoundRect(x-d,y-d,w-x+d,h-y+d,radius+d,radius+d,p)
            gradient(0f,h,mix(lo,s.ink,.23f),lo,mix(lo,s.ink,.42f))
            c.drawRoundRect(x,y,w-x,h-y,radius,radius,p)
            gradient(y,h-y,hi,if(pressed)face else Color.WHITE,mix(hi,face,.34f),face)
            c.drawRoundRect(x+1.5f*d,y+1.5f*d,w-x-1.5f*d,h-y-1.5f*d,radius-d,radius-d,p)
            if(!pressed) {
                p.shader=null;p.color=0x56ffffff
                c.drawRoundRect(x+4*d,y+3*d,w-x-4*d,h*.49f,radius*.42f,radius*.42f,p)
            }
        }
    }
}

class WavePanel(private val s:Skin,private val header:Boolean):Surface(){
    override fun paint(c:Canvas){
        rect(c,0f,0f,w,h,s.trim)
        val path=Path()
        if(header){
            path.moveTo(0f,h)
            path.lineTo(0f,20*d)
            path.quadTo(0f,8*d,15*d,8*d)
            path.lineTo(w*.56f,8*d)
            path.cubicTo(w*.64f,8*d,w*.63f,0f,w*.71f,0f)
            path.lineTo(w-12*d,0f)
            path.quadTo(w,0f,w,12*d)
            path.lineTo(w,h)
            gradient(0f,h,Color.WHITE,s.metal,mix(s.metal,s.top,.27f))
            c.drawPath(path,p)
            val stripe=Path()
            stripe.moveTo(0f,h)
            stripe.lineTo(0f,22*d)
            stripe.quadTo(0f,9*d,16*d,9*d)
            stripe.lineTo(w*.57f,9*d)
            stripe.cubicTo(w*.63f,9*d,w*.63f,6*d,w*.65f,5*d)
            stripe.cubicTo(w*.57f,h*.9f,w*.52f,h*.86f,w*.4f,h*.86f)
            stripe.lineTo(w*.14f,h*.86f)
            stripe.lineTo(w*.1f,h)
            gradient(8*d,h,s.metal,s.top,mix(s.top,s.bg,.25f))
            c.drawPath(stripe,p)
        }else{
            path.moveTo(0f,0f);path.lineTo(w,0f);path.lineTo(w,h-14*d)
            path.quadTo(w,h-10*d,w-10*d,h-10*d)
            path.lineTo(w*.58f,h-10*d)
            path.cubicTo(w*.52f,h-10*d,w*.53f,h,w*.44f,h)
            path.lineTo(18*d,h);path.quadTo(0f,h,0f,h-18*d)
            gradient(0f,h,color("a3afcf"),Color.WHITE,s.metal,mix(s.metal,Color.WHITE,.72f),s.metal)
            c.drawPath(path,p)
        }
    }
}

class TransportGlyph(private val glyph:Int,private val tint:Int):Surface(){
    override fun paint(c:Canvas) {
        val scale=min(w,h)/24f
        c.translate((w-24*scale)/2,(h-24*scale)/2);c.scale(scale,scale)
        for(layer in 0..1){
            c.save()
            val ink=if(layer==0)Color.WHITE else tint
            if(layer==0)c.translate(.9f,.9f)
            fun tri(a:Float,b:Float){
                val path=Path();path.moveTo(a,4f);path.lineTo(b,12f);path.lineTo(a,20f);path.close()
                p.shader=null;p.color=ink;c.drawPath(path,p)
            }
            when(glyph){
                R.drawable.ic_play->tri(5f,20f)
                R.drawable.ic_pause->{rect(c,5f,4f,10f,20f,ink);rect(c,14f,4f,19f,20f,ink)}
                R.drawable.ic_skip_back->{rect(c,3f,4f,6f,20f,ink);tri(20f,6f)}
                R.drawable.ic_skip_forward->{tri(4f,18f);rect(c,18f,4f,21f,20f,ink)}
                else->rect(c,5f,5f,19f,19f,ink)
            }
            c.restore()
        }
    }
    override fun getIntrinsicHeight()=48
    override fun getIntrinsicWidth()=48
}

class Counter(ctx:Context,private val skin:Skin):TextView(ctx){
    private val brush=Paint()
    private val segments=intArrayOf(119,36,93,109,46,107,123,37,127,111)
    override fun onDraw(canvas:Canvas) {
        val value=text.toString().padStart(5,'0')
        val factor=min(width/(value.length*15f),height/25f)
        canvas.save()
        canvas.translate((width-value.length*15f*factor)/2,(height-24f*factor)/2)
        canvas.scale(factor,factor)
        for(char in value){
            if(char==':'){
                brush.color=skin.accent
                canvas.drawRect(6f,7f,8f,9f,brush);canvas.drawRect(6f,15f,8f,17f,brush)
            }else if(char.isDigit()){
                val mask=segments[char-'0']
                for(k in 0..6){
                    brush.color=if(mask and (1 shl k)!=0)skin.accent else mix(skin.display,skin.accent,.1f)
                    if(k%3==0){val y=k/3*11f;canvas.drawRect(2f,y,11f,y+1.25f,brush)}
                    else{val x=if(k%3==1)1f else 11f;val y=if(k<3)1f else 12f
                        canvas.drawRect(x,y,x+1.25f,y+10f,brush)}
                }
            }
            canvas.translate(15f,0f)
        }
        canvas.restore()
    }
}
