package com.local.screenstudy;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;

/** Standalone test-APK activity: only Android/Java APIs (instrumentation dependencies are not loaded). */
public class QuestionFixtureActivity extends Activity {
    private int page=0, passed=0, swipes=0, errors=0;
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if(getIntent().getBooleanExtra("secure",false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(getIntent().getBooleanExtra("repeat",false)) {repeatedQuiz();return;}
        if(getIntent().getBooleanExtra("auto",false)) {quiz();return;}
        if(getIntent().getBooleanExtra("gestures",false)) {gestures();return;}
        if(getIntent().getBooleanExtra("stuck",false)) {stuck();return;}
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
    private Button button(String text,Runnable run) {
        Button view=new Button(this);view.setText(text);view.setOnClickListener(v->run.run());return view;
    }
    private void quiz() {
        LinearLayout box=column();
        ScrollView scroll=new ScrollView(this);scroll.addView(box);
        box.addView(label("自造题 · 自动操作验收",18));
        TextView error=label("",18);
        switch(page) {
            case 0: {
                box.addView(label("第 1 / 3 题 · 单选\n2 + 3 = ?",22));
                RadioGroup group=new RadioGroup(this);
                String[] values={"A. 4","B. 5","C. 6"};
                for(int i=0;i<values.length;i++) {
                    RadioButton radio=new RadioButton(this);radio.setId(100+i);radio.setText(values[i]);radio.setTextSize(23);
                    radio.setTextColor(Color.BLACK);radio.setMinHeight(dp(52));group.addView(radio);
                }
                box.addView(group);
                box.addView(button("提交并下一题",()->{
                    if(group.getCheckedRadioButtonId()==101){passed++;page++;quiz();}
                    else {errors++;error.setText("答案不正确，请重新选择");}
                }));
                break;
            }
            case 1: {
                box.addView(label("第 2 / 3 题 · 多选\n选出所有质数。",22));
                String[] values={"A. 2","B. 3","C. 4"};
                CheckBox[] choices=new CheckBox[3];
                for(int i=0;i<3;i++) {
                    choices[i]=new CheckBox(this);choices[i].setText(values[i]);choices[i].setTextSize(23);
                    choices[i].setTextColor(Color.BLACK);choices[i].setMinHeight(dp(52));box.addView(choices[i]);
                }
                box.addView(label("选好后向下滚动，找到提交按钮。",17));
                box.addView(new View(this),new LinearLayout.LayoutParams(1,dp(520)));
                box.addView(button("提交多选答案",()->{
                    if(choices[0].isChecked() && choices[1].isChecked() && !choices[2].isChecked()){passed++;page++;quiz();}
                    else {errors++;error.setText("多选答案不正确，请向上滚动修改");}
                }));
                break;
            }
            case 2: {
                box.addView(label("第 3 / 3 题 · 填空\n6 × 7 = ?",22));
                EditText answer=new EditText(this);answer.setHint("填写答案");answer.setTextSize(24);answer.setTextColor(Color.BLACK);answer.setSingleLine(true);
                box.addView(answer);
                box.addView(button("提交填空答案",()->{
                    if(answer.getText().toString().trim().equals("42")){passed++;page++;quiz();}
                    else {errors++;error.setText("答案不正确，请修改");}
                }));
                break;
            }
            case 3: {
                box.addView(label("三道题已作答\n向左滑动页面查看成绩",28));
                box.addView(label("请向右翻页查看最终结果。",18));
                onSwipe(scroll,(dx,dy)->{if(dx < -dp(70) && Math.abs(dx)>Math.abs(dy)){swipes++;page++;quiz();}});
                break;
            }
            default: box.addView(label("全部完成\n正确："+passed+" / 3\n错误提交："+errors+"\n向右翻页："+swipes+"\n没有更多题目。",26));
        }
        box.addView(error);setContentView(scroll);
    }
    private interface Swipe {void perform(float dx,float dy);}
    private void onSwipe(View view,Swipe action) {
        float[] start=new float[2];
        view.setOnTouchListener((v,event)->{
            switch(event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: start[0]=event.getX();start[1]=event.getY();return true;
                case MotionEvent.ACTION_UP: action.perform(event.getX()-start[0],event.getY()-start[1]);return true;
                default:return true;
            }
        });
    }
    private void gestures() {
        String[] directions={"向下查看内容（手指向上滑）","向上查看内容（手指向下滑）","向右翻页（手指向左滑）","向左翻页（手指向右滑）"};
        LinearLayout box=column();box.addView(label("自造滑动任务",18));
        box.addView(label(page<4?"还有题目在下一屏。请"+directions[page]+"。":"全部完成\n上下左右滑动 4 / 4\n没有更多题目。",26));
        onSwipe(box,(dx,dy)->{
            boolean valid=page==0?dy < -dp(70):page==1?dy > dp(70):page==2?dx < -dp(70):page==3 && dx > dp(70);
            if(valid){page++;gestures();}
        });
        setContentView(box);
    }
    private void stuck() {
        LinearLayout box=column();box.addView(label("自造题 · 故障反馈验证",18));box.addView(label("单选：9 × 9 = ?",22));
        box.addView(button("A. 81",()->{}));box.addView(button("B. 18",()->{}));
        box.addView(label("选择正确答案后自动进入下一题。",18));setContentView(box);
    }
    /** Repeated structure, different answers and shuffled option positions; no production test hooks. */
    private void repeatedQuiz() {
        LinearLayout box=column();
        box.addView(label("自造题 · 流程复用验收",18));
        if(page>=6) {
            box.addView(label("全部完成\n正确："+passed+" / 6\n错误提交："+errors+"\n没有更多题目。",26));
            setContentView(box);return;
        }
        int left=3+page*2,right=4+page,answer=left+right;
        box.addView(label("第 "+(page+1)+" / 6 题 · 单选\n"+left+" + "+right+" = ?",22));
        if(getIntent().getBooleanExtra("changes",false) && page==2) box.addView(label("此题重新布局，必须重新确认选项。",17));
        RadioGroup group=new RadioGroup(this);
        int correct=page%3;
        for(int i=0;i<3;i++) {
            RadioButton choice=new RadioButton(this);choice.setId(200+i);
            choice.setText((char)('A'+i)+". "+(i==correct?answer:answer+i+1));
            choice.setTextSize(23);choice.setTextColor(Color.BLACK);choice.setMinHeight(dp(52));group.addView(choice);
        }
        box.addView(group);
        TextView error=label("",18);
        box.addView(button("提交并下一题",()->{
            if(getIntent().getBooleanExtra("stall",false)) return;
            if(group.getCheckedRadioButtonId()==200+correct){passed++;page++;repeatedQuiz();}
            else {errors++;error.setText("答案不正确，请重新选择");}
        }));
        box.addView(error);setContentView(box);
    }
}
