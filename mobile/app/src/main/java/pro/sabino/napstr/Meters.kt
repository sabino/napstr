package pro.sabino.napstr

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioRenderers(context:Context):DefaultRenderersFactory(context) {
    override fun buildAudioSink(context:Context, enableFloatOutput:Boolean, enableAudioTrackPlaybackParams:Boolean):AudioSink =
        DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(ToneProcessor(), TeeAudioProcessor(Levels)))
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .build()
}

// Sample decoded PCM in memory. No microphone, capture permission or recordings.
// Fixed work per frame and no analysis while the meter is off screen.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object Levels:TeeAudioProcessor.AudioBufferSink {
    @Volatile var visible=false
    @Volatile var last=0L
    @Volatile var values=FloatArray(22)
    private var stride=0
    private val coeff=DoubleArray(22)
    override fun flush(sampleRateHz:Int,channelCount:Int,encoding:Int){
        stride=if(encoding==C.ENCODING_PCM_16BIT)2*channelCount else 0
        for(i in coeff.indices){
            val hz=min(sampleRateHz*0.46,70.0*1.27.pow(i))
            coeff[i]=2*cos(2*PI*hz/sampleRateHz.coerceAtLeast(1))
        }
    }
    override fun handleBuffer(buffer:ByteBuffer){
        val now=SystemClock.elapsedRealtime()
        if (!visible || stride<=0 || now-last<50) return
        val n=min(512,buffer.remaining()/stride)
        if(n<64)return
        val pcm=buffer.order(ByteOrder.nativeOrder())
        val bars=FloatArray(coeff.size)
        for(i in coeff.indices) {
            var a=0.0; var b=0.0
            val c=coeff[i]
            for(j in 0 until n){
                val next=pcm.getShort(pcm.position()+j*stride)/32768.0+c*a-b
                b=a;a=next
            }
            val power=max(0.0,a*a+b*b-c*a*b)/(n*n)
            bars[i]=(1+log10(power+1e-10)/8).coerceIn(0.0,1.0).toFloat()
        }
        values=bars
        last=now
    }
}

class MeterView(context:Context,private val wave:Boolean):View(context){
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG)
    private val path=Path()
    private val bars=FloatArray(22)
    override fun onVisibilityAggregated(isVisible:Boolean) {
        super.onVisibilityAggregated(isVisible)
        Levels.visible=isVisible
        if(isVisible)invalidate()
    }
    override fun onDetachedFromWindow(){Levels.visible=false;super.onDetachedFromWindow()}
    override fun onDraw(canvas:Canvas){
        val v=Levels.values
        val step=width.toFloat()/bars.size
        val fresh=SystemClock.elapsedRealtime()-Levels.last<250
        for(i in bars.indices)bars[i]=max(if(fresh)v[i] else 0f,bars[i]*.86f)
        if(wave){
            brush.style=Paint.Style.STROKE
            for(line in 0..15){
                path.rewind()
                for(i in bars.indices){
                    val x=i*step
                    val y=height*(.48f+.21f*sin(i*.32f+line*.14f)+.013f*line-.53f*bars[i])
                    if(i==0)path.moveTo(x,y) else path.quadTo(x-step*.48f,y,x,y)
                }
                brush.color=Color.argb(50+line*10,40+line*12,165+line*5,255)
                brush.strokeWidth=1.7f
                canvas.drawPath(path,brush)
            }
        }else{
            val unit=height/14f
            for(i in bars.indices)for(j in 0 until 14){
                brush.color=when{
                    j>bars[i]*14->0xff102017.toInt()
                    j>10->0xfffa4933.toInt()
                    j>6->0xffffc62f.toInt()
                    else->0xff65fb4b.toInt()
                }
                canvas.drawRect(i*step,height-(j+1)*unit,(i+.78f)*step,height-(j+.2f)*unit,brush)
            }
        }
        if(isShown && Levels.visible)postInvalidateDelayed(65)
    }
}

class Vinyl(private val tint:Int):android.graphics.drawable.Drawable(){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc=RectF()
    override fun draw(c:Canvas){
        val r=min(bounds.width(),bounds.height())*.45f
        val x=bounds.exactCenterX();val y=bounds.exactCenterY()
        paint.style=Paint.Style.FILL;paint.color=0xff111119.toInt()
        c.drawCircle(x,y,r,paint)
        paint.style=Paint.Style.STROKE;paint.strokeWidth=r*.009f
        for(i in 1..19){
            val rad=r*(1-i*.028f)
            paint.color=0xff30303c.toInt()
            c.drawCircle(x,y,rad,paint)
            arc.set(x-rad,y-rad,x+rad,y+rad)
            paint.color=0xff686575.toInt()
            c.drawArc(arc,-68f,35f,false,paint)
            c.drawArc(arc,112f,35f,false,paint)
        }
        paint.style=Paint.Style.FILL;paint.color=tint
        c.drawCircle(x,y,r*.41f,paint)
        paint.color=Color.WHITE;c.drawCircle(x,y,r*.072f,paint)
        paint.color=Color.BLACK;c.drawCircle(x,y,r*.052f,paint)
    }
    override fun setAlpha(alpha:Int){paint.alpha=alpha}
    override fun setColorFilter(filter:ColorFilter?){paint.colorFilter=filter}
    @Deprecated("Deprecated by Android") override fun getOpacity()=PixelFormat.TRANSLUCENT
}
