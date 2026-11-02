package com.local.screenstudy;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.media.*;
import android.opengl.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.UUID;

/** Self-generated protected-buffer experiment. Ships only in the test APK. */
public class DrmBoundaryActivity extends Activity {
    private final StringBuilder report=new StringBuilder();
    private TextView status;
    private volatile boolean running=true;
    private String mode;
    private SurfaceView surface;
    private synchronized void note(String value) {
        report.append(value).append('\n');
        try(FileOutputStream out=new FileOutputStream(new File(getExternalFilesDir(null),mode+".txt"))) {
            out.write(report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch(Exception ignored) {}
        runOnUiThread(()->status.setText(report.toString()));
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        mode=getIntent().getStringExtra("mode");if(mode==null)mode="capability";
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setBackgroundColor(Color.WHITE);
        status=new TextView(this);status.setTextColor(Color.BLACK);status.setTextSize(13);
        box.addView(status,new LinearLayout.LayoutParams(-1,400));
        surface=new SurfaceView(this);surface.setSecure(!mode.equals("gpu_plain"));
        box.addView(surface,new LinearLayout.LayoutParams(-1,1000));
        TextView legend=new TextView(this);legend.setText("自造图案：左红、右绿、下部蓝。黑色不是预期图案。\n实验不读取第三方视频或密钥。");legend.setTextColor(Color.BLACK);legend.setTextSize(20);box.addView(legend);
        setContentView(box);note("mode="+mode+" uid="+android.os.Process.myUid());
        if(mode.equals("capability")) {new Thread(this::capability,"drm-capability").start();return;}
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder h) {new Thread(()->draw(h),"protected-gpu-probe").start();}
            public void surfaceChanged(SurfaceHolder h,int f,int w,int height) {}
            public void surfaceDestroyed(SurfaceHolder h) {running=false;}
        });
    }
    private void capability() {
        UUID uuid=UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed");
        try(MediaDrm drm=new MediaDrm(uuid)) {
            for(String key:new String[]{"vendor","version","securityLevel","systemId","hdcpLevel","maxHdcpLevel"})
                try {note(key+"="+drm.getPropertyString(key));}catch(Exception e){note(key+" error="+e.getClass().getSimpleName());}
            for(int level:new int[]{MediaDrm.SECURITY_LEVEL_HW_SECURE_ALL,MediaDrm.SECURITY_LEVEL_SW_SECURE_CRYPTO}) {
                try {byte[] session=drm.openSession(level);try {
                    note("session requested="+level+" actual="+drm.getSecurityLevel(session));
                    MediaCrypto crypto=new MediaCrypto(uuid,session);
                    try {note("secure AVC decoder required="+crypto.requiresSecureDecoderComponent("video/avc"));}finally {crypto.release();}
                }finally {drm.closeSession(session);}}catch(Exception e){note("session requested="+level+" error="+e.getClass().getSimpleName()+":"+e.getMessage());}
            }
        }catch(Exception e){note("DRM error="+e);}
        for(MediaCodecInfo codec:new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) if(!codec.isEncoder())
            for(String type:codec.getSupportedTypes()) if(type.equals("video/avc")) note("codec="+codec.getName()+" secure="+codec.getCapabilitiesForType(type).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback));
        note("CAPABILITY_DONE");
    }
    private void draw(SurfaceHolder holder) {
        EGLDisplay display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        EGLContext ctx=EGL14.EGL_NO_CONTEXT;EGLSurface target=EGL14.EGL_NO_SURFACE;
        boolean protect=mode.equals("gpu_protected");
        try {
            int[] v=new int[2];check(EGL14.eglInitialize(display,v,0,v,1),"initialize");
            String ext=EGL14.eglQueryString(display,EGL14.EGL_EXTENSIONS);note("protected extension="+ext.contains("EGL_EXT_protected_content"));
            EGLConfig[] configs=new EGLConfig[1];int[] count=new int[1];
            check(EGL14.eglChooseConfig(display,new int[]{EGL14.EGL_RENDERABLE_TYPE,4,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_NONE},0,configs,0,1,count,0)&&count[0]>0,"config");
            int[] ca=protect?new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,0x32C0,1,EGL14.EGL_NONE}:new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE};
            ctx=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,ca,0);check(ctx!=EGL14.EGL_NO_CONTEXT,"context");
            target=EGL14.eglCreateWindowSurface(display,configs[0],holder.getSurface(),protect?new int[]{0x32C0,1,EGL14.EGL_NONE}:new int[]{EGL14.EGL_NONE},0);check(target!=EGL14.EGL_NO_SURFACE,"surface");
            check(EGL14.eglMakeCurrent(display,target,target,ctx),"current");
            int[] value=new int[1];check(EGL14.eglQueryContext(display,ctx,0x32C0,value,0),"queryContext");note("contextProtected="+value[0]);
            check(EGL14.eglQuerySurface(display,target,0x32C0,value,0),"querySurface");note("surfaceProtected="+value[0]);
            int w=holder.getSurfaceFrame().width(),h=holder.getSurfaceFrame().height();
            runOnUiThread(()->{int[] xy=new int[2];surface.getLocationOnScreen(xy);note("rect="+xy[0]+","+xy[1]+","+surface.getWidth()+","+surface.getHeight());});
            for(int frame=0;running;frame++) {
                GLES20.glViewport(0,0,w,h);GLES20.glDisable(GLES20.GL_SCISSOR_TEST);GLES20.glClearColor(1,0,0,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST);GLES20.glScissor(w/2,0,w-w/2,h);GLES20.glClearColor(0,1,0,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glScissor(0,0,w,h/4);GLES20.glClearColor(0,0,1,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                int error=GLES20.glGetError();if(error!=0)throw new IllegalStateException("GL error="+error);
                check(EGL14.eglSwapBuffers(display,target),"swap");
                if(frame==10)note("RENDER_OK frames=11 GL_NO_ERROR EGL_SWAP_OK");
                Thread.sleep(150);
            }
        }catch(Exception e){note("GPU_ERROR="+e);}
        finally {EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);if(target!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,target);if(ctx!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,ctx);EGL14.eglTerminate(display);}
    }
    private void check(boolean ok,String stage){if(!ok)throw new IllegalStateException(stage+" EGL=0x"+Integer.toHexString(EGL14.eglGetError()));}
    @Override protected void onDestroy(){running=false;super.onDestroy();}
}
