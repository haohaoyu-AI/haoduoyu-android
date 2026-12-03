package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.*;
import java.time.LocalDate;
import java.util.*;
import org.json.*;
import xyz.haoduoyu.personal.offline.ApiClient;

/** The server supplies no version lock for daily metrics. This view only reads dated rows. */
final class DailyMetricsSheet {
    static void open(Activity activity,String day){
        LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);
        TextView text=new TextView(activity);text.setTextSize(16);text.setPadding(24,16,24,16);text.setText("正在读取 "+day+" 的每日指标…");
        ScrollView scroll=new ScrollView(activity);scroll.addView(text);box.addView(scroll);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("每日指标 · "+day).setView(box).setNegativeButton("关闭",null)
                .setNeutralButton("选择日期",(d,w)->{LocalDate old=LocalDate.parse(day);new android.app.DatePickerDialog(activity,(p,y,m,n)->open(activity,LocalDate.of(y,m+1,n).toString()),old.getYear(),old.getMonthValue()-1,old.getDayOfMonth()).show();})
                .setPositiveButton("重新读取",null).create();
        final java.util.concurrent.Future<?>[] pending=new java.util.concurrent.Future<?>[1];
        Runnable load=()->{
            dialog.getButton(-1).setEnabled(false);
            pending[0]=ModuleRuntime.get(activity).load("daily-metrics:"+day,false,api->{
                JSONArray rows=api.array(ApiClient.PREFIX+"/daily-metrics?from="+day+"&to="+day);
                for(int i=0;i<rows.length();i++)if(!day.equals(rows.getJSONObject(i).optString("date"))||rows.getJSONObject(i).optJSONObject("metrics")==null)
                    throw new IllegalStateException("指标日期或字段不完整");
                return ModuleData.complete(new JSONObject().put("items",rows));
            },new ModuleRuntime.Callback(){
                public void cached(ModuleCache.Entry entry){if(dialog.isShowing())text.setText("上次读取的副本 · 正在刷新\n"+format(entry.data));}
                public void loaded(ModuleData data,long at,boolean saved){if(dialog.isShowing()){text.setText(format(data));dialog.getButton(-1).setEnabled(true);}}
                public void scopeChanged(){if(dialog.isShowing())text.setText("正在核对当前网站身份…");}
                public void failed(Exception problem,boolean cached){if(dialog.isShowing()){text.setText((cached?text.getText()+"\n":"")+"读取失败，可以重试");dialog.getButton(-1).setEnabled(true);}}
            });
        };
        dialog.setOnShowListener(x->{dialog.getButton(-1).setOnClickListener(v->load.run());load.run();});
        dialog.setOnDismissListener(x->{if(pending[0]!=null)pending[0].cancel(true);});dialog.show();
    }
    static String format(ModuleData data){List<String> lines=new ArrayList<>();JSONArray rows=data.payload.optJSONArray("items");
        for(int i=0;rows!=null&&i<rows.length();i++){JSONObject row=rows.optJSONObject(i);if(row==null)continue;
            lines.add("账号 "+row.optString("account_id")+(row.isNull("article_id")?"":" · 文章 "+row.optString("article_id")));
            JSONObject metrics=row.optJSONObject("metrics");if(metrics!=null)for(Iterator<String> keys=metrics.keys();keys.hasNext();){String key=keys.next();lines.add(key+"　"+(metrics.isNull(key)?"—":metrics.optString(key)));}}
        return lines.isEmpty()?"当天没有每日指标":String.join("\n",lines);
    }
}
