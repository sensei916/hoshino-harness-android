import android.app.Application;
import android.graphics.*;
import app.hoshino.harness.appearance.*;
import java.io.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = {36}, application=Application.class, manifest=Config.NONE)
public class GlassDirectionProof {
  final int W=600,H=244;
  void save(Bitmap b, String name) throws Exception {
    try(FileOutputStream f=new FileOutputStream(new File(System.getProperty("proof.out"),name+".png"))) {assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,f));}
  }
  Canvas canvas(Bitmap b,boolean gpu) throws Exception {
    if(!gpu) return new Canvas(b);
    Canvas c=new Canvas(b){ public boolean isHardwareAccelerated(){return true;} };
    Canvas.class.getMethod("setHwFeaturesInSwModeEnabled",boolean.class).invoke(c,true);
    return c;
  }
  Bitmap render(boolean dark, GlassAim aim, boolean realTrack,boolean gpu) throws Exception {
    Bitmap b=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888); Canvas c=canvas(b,gpu);
    int neutral=dark?Color.BLACK:Color.WHITE; c.drawColor(neutral);
    if(realTrack){
      RectF bounds=new RectF(188,60,408,180); Paint p=new Paint(1); p.setColor(0xff90949f); c.drawRoundRect(50f,103f,550f,137f,17f,17f,p);p.setColor(0xff006fe5);c.drawRoundRect(50f,103f,340f,137f,17f,17f,p);
      ActualLensTrack track=new ActualLensTrack(neutral,0xff90949f,0xff006fe5,50f,500f,50f,290f,120f,34f,.12f,false);
      assertTrue(ActualContentLens.INSTANCE.drawTrack(c,track,bounds,60f,1f,aim));
    }else{
      LiquidMaterial m=LiquidMaterial.Companion.create(dark?0xff27282b:0xfff9fafc,dark?0xff1c1d21:0xffe2e4e9,dark,dark,true,null);
      c.save();c.translate(100,62);
      LiquidLens.INSTANCE.draw(c,new LensGeometry(400f,120f,new LensCorners(60f,60f,60f,60f)),m,0f,aim);
      c.restore();
    }
    return b;
  }
  int delta(int a,int b){return Math.max(Math.max(Math.abs(Color.red(a)-Color.red(b)),Math.abs(Color.green(a)-Color.green(b))),Math.abs(Color.blue(a)-Color.blue(b)));}
  @Test public void pointerMovesOnlyTheRimAtFixedSizeAndTrackWithoutRebuildingTheBackdrop() throws Exception{
    for(boolean dark:new boolean[]{false,true}) for(boolean track:new boolean[]{false,true}){
      Bitmap rest=render(dark,GlassAim.Companion.getRest(),track,true),left=render(dark,new GlassAim(-1,0,1),track,true),right=render(dark,new GlassAim(1,0,1),track,true);
      int changed=0,meaningful=0,total=0,center=0,outer=0;int rGain=0,bGain=0;
      for(int y=0;y<H;++y) for(int x=0;x<W;++x){int a=left.getPixel(x,y),b=right.getPixel(x,y),d=delta(a,b); if(d==0)continue; ++changed;total+=d;if(d>=4)++meaningful;
        if(x>255&&x<338&&y>90&&y<143)++center;
        if(y<59||y>182||x<99||x>500)++outer;
        if(x>300){rGain+=Color.red(b)-Color.red(a);bGain+=Color.blue(b)-Color.blue(a);}
      }
      System.out.printf("%s %s moved edge: changed=%d substantial=%d center=%d outside=%d redGainRight=%d blueGainRight=%d totalDelta=%d%n",dark?"black":"white",track?"range":"button",changed,meaningful,center,outer,rGain,bGain,total);
      assertTrue(changed>100);assertTrue(meaningful>20); assertEquals(0,center); assertEquals(0,outer);
      assertTrue("right-facing rim should pick up the white key instead of blue bounce",rGain>bGain);
      String stem=(dark?"black":"white")+"-"+(track?"track":"button");save(rest,stem+"-rest");save(left,stem+"-west");save(right,stem+"-east");
      if(!track){Bitmap fallback=render(dark,GlassAim.Companion.getRest(),false,false);save(fallback,stem+"-fallback");
        assertEquals(left.getPixel(10,10),fallback.getPixel(10,10));
        assertTrue(delta(rest.getPixel(300,122),fallback.getPixel(300,122))<=2);
      }
    }
  }
  @Test public void releasedFieldConvergesExactlyAndIsIdleUntilThereIsInput(){
    float p=0; int rise=0,fade=0;while(p!=1&&rise<256){p=GlassAim.Companion.advance(p,true,1f/60);rise++;}
    assertEquals(1,p,0);while(p!=0&&fade<256){p=GlassAim.Companion.advance(p,false,1f/60);fade++;}
    assertEquals(0,p,0);assertEquals(0,GlassAim.Companion.advance(p,false,1f/60),0);
    assertEquals(GlassAim.Companion.getRest(),GlassAim.Companion.from(20,30,0));System.out.printf("stable exactly at 1 after %d frames, 0 after %d frames @60Hz%n",rise,fade);
  }
}
