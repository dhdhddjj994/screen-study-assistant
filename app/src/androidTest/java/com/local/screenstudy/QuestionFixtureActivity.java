package com.local.screenstudy;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;

/** Standalone test-APK activity: only Android/Java APIs (instrumentation dependencies are not loaded). */
public class QuestionFixtureActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if(getIntent().getBooleanExtra("secure",false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(getIntent().getBooleanExtra("canvas",false)) {
            View drawing=new View(this) {
                @Override protected void onDraw(android.graphics.Canvas canvas) {
                    canvas.drawColor(Color.rgb(24,24,24));
                    android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    paint.setColor(Color.rgb(220,220,220));paint.setTextSize(dp(26));
                    canvas.drawText("自绘画布题",dp(24),dp(80),paint);
                    canvas.drawText("12 + 30 = ?",dp(24),dp(150),paint);
                }
            };
            drawing.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            setContentView(drawing);return;
        }
        if(getIntent().getBooleanExtra("web",false)) {
            android.webkit.WebView web=new android.webkit.WebView(this);
            web.loadDataWithBaseURL(null,"<html><meta name='viewport' content='width=device-width, initial-scale=1'><body style='font-size:30px;padding:24px'><h3>网页自造题</h3><p>18 + 24 = ?</p><input placeholder='填写答案'><p>提示：这是本地网页，无网络请求。</p></body></html>","text/html","UTF-8",null);
            setContentView(web);return;
        }
        if(getIntent().getBooleanExtra("surface",false)) {
            android.view.SurfaceView surface=new android.view.SurfaceView(this);
            surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            surface.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
                @Override public void surfaceCreated(android.view.SurfaceHolder holder) {draw(holder);}
                @Override public void surfaceChanged(android.view.SurfaceHolder holder,int format,int width,int height) {draw(holder);}
                @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) {}
                private void draw(android.view.SurfaceHolder holder) {
                    android.graphics.Canvas canvas=holder.lockCanvas();
                    if(canvas==null)return;
                    try {
                        canvas.drawColor(Color.WHITE);
                        android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                        paint.setColor(Color.BLACK);paint.setTextSize(dp(26));
                        canvas.drawText("独立绘图层测试",dp(24),dp(80),paint);
                        canvas.drawText("6 x 7 = ?",dp(24),dp(150),paint);
                    } finally {holder.unlockCanvasAndPost(canvas);}
                }
            });
            setContentView(surface);return;
        }
        LinearLayout box=column();
        box.addView(label("自造测试题",20));
        String question=getIntent().getStringExtra("question");
        box.addView(label(question==null?"8 × 9 = ?":question,38));
        EditText answer=new EditText(this);
        answer.setHint("在此粘贴答案");answer.setTextSize(24);answer.setTextColor(Color.BLACK);answer.setSingleLine(true);
        box.addView(answer);setContentView(box);
    }
    private int dp(int n) {return (int)(n*getResources().getDisplayMetrics().density);}
    private LinearLayout column() {
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(20),dp(36),dp(20),dp(28));box.setBackgroundColor(Color.WHITE);
        return box;
    }
    private TextView label(String text,int size) {
        TextView view=new TextView(this);view.setText(text);view.setTextSize(size);view.setTextColor(Color.BLACK);view.setPadding(0,dp(12),0,dp(12));
        return view;
    }
}
