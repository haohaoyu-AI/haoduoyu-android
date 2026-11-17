package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import java.time.YearMonth;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** Native monthly history for both note categories and legacy originals; this screen never edits. */
public final class NotesHistoryActivity extends NativeReadActivity {
    private String month=YearMonth.now(ZoneId.of("Asia/Shanghai")).toString(),category="",label="",query="",selectedDate="";
    private JSONObject payload;
    private boolean localNativeHistory;
    private Button monthButton,labelButton,previous,next,dayButton;
    private EditText search;
    private ListView list;
    private final List<Row> rows=new ArrayList<>();
    private final List<AlertDialog> dialogs=new ArrayList<>();
    private final Rows adapter=new Rows();

    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        localNativeHistory=saved==null?getIntent().getBooleanExtra("local_native_history",false):saved.getBoolean("history.local",false);
        if(saved!=null){month=saved.getString("history.month",month);category=saved.getString("history.category","");label=saved.getString("history.label","");query=saved.getString("history.query","");selectedDate=saved.getString("history.date","");}
        else if(getIntent().hasExtra("month")){try{month=NotesHistoryReader.month(getIntent().getStringExtra("month"));}catch(IllegalArgumentException ignored){}}
        createPage("记录历史");
        LinearLayout navigation=line();previous=control("上月",()->shift(-1));navigation.addView(previous,weight());
        monthButton=control(month,this::chooseMonth);navigation.addView(monthButton,new LinearLayout.LayoutParams(0,-2,2));
        next=control("下月",()->shift(1));navigation.addView(next,weight());navigation.addView(control("月历",this::calendar),weight());localControls.addView(navigation);
        LinearLayout categories=line();for(String value:new String[]{"","life","work"})categories.addView(control(categoryName(value),()->{category=value;render();}),weight());labelButton=control("标签",this::chooseLabel);categories.addView(labelButton,weight());localControls.addView(categories);
        LinearLayout searching=line();search=new EditText(this);search.setSingleLine(true);search.setHint("全文搜索本月原文");search.setText(query);searching.addView(search,new LinearLayout.LayoutParams(0,-2,1));searching.addView(control("搜索",this::applySearch));localControls.addView(searching);
        search.setOnEditorActionListener((v,action,event)->{applySearch();return true;});
        dayButton=control("",()->{selectedDate="";render();});localControls.addView(dayButton);
        list=new ListView(this);list.setDividerHeight(dp(1));list.setAdapter(adapter);list.setOnItemClickListener((parent,view,position,id)->{Row row=rows.get(position);if(row.item!=null)detail(row.date,row.item);});content.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        render();reload();
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putBoolean("history.local",localNativeHistory);out.putString("history.month",month);out.putString("history.category",category);out.putString("history.label",label);out.putString("history.query",search==null?query:search.getText().toString());out.putString("history.date",selectedDate);}
    @Override protected void reload(){
        String selected=month;
        if(localNativeHistory){
            android.content.Context context=getApplicationContext();
            requestLocal(()->LocalNotesHistoryReader.read(xyz.haoduoyu.personal.offline.OfflineRuntime.get(context).repository,selected),(data,cached,at)->{
                if(!selected.equals(month))return;
                try{payload=LocalNotesHistoryReader.validate(data.payload,selected);}catch(Exception invalid){throw new IllegalStateException("本机月历史无法完整核对",invalid);}render();
            });
        }else request("notes-month:"+selected,true,api->NotesHistoryReader.read(api,selected),(data,cached,fetchedAt)->{
            if(!selected.equals(month))return;
            try{payload=NotesHistoryReader.validate(data.payload,selected);}catch(Exception invalid){throw new IllegalStateException("月历史副本无法完整核对",invalid);}render();
        });
    }
    @Override protected void onReadAccessChanged(){dismissDialogs();payload=null;label="";selectedDate="";render();}
    @Override protected void onDestroy(){dismissDialogs();super.onDestroy();}
    private void dismissDialogs(){for(AlertDialog dialog:new ArrayList<>(dialogs))dialog.dismiss();dialogs.clear();}
    private AlertDialog.Builder dialog(){return new AlertDialog.Builder(this){@Override public AlertDialog create(){AlertDialog d=super.create();track(d);return d;}@Override public AlertDialog show(){AlertDialog d=super.show();track(d);return d;}};}
    private void track(AlertDialog dialog){if(!dialogs.contains(dialog))dialogs.add(dialog);dialog.setOnDismissListener(d->dialogs.remove(dialog));}
    private void applySearch(){query=search.getText().toString();render();}
    private void shift(int delta){YearMonth current=YearMonth.parse(month);YearMonth selected=current.plusMonths(delta);if(selected.getYear()<1||selected.getYear()>9999)return;selectMonth(selected.toString());}
    private void selectMonth(String selected){if(selected.equals(month))return;month=NotesHistoryReader.month(selected);selectedDate="";payload=null;render();reload();}
    private void chooseMonth(){EditText input=new EditText(this);input.setSingleLine(true);input.setHint("YYYY-MM");input.setText(month);
        AlertDialog picker=dialog().setTitle("选择月份").setMessage("按月完整读取生活、工作和旧版日记").setView(input).setNegativeButton("取消",null).setPositiveButton("读取",null).create();
        picker.setOnShowListener(d->picker.getButton(-1).setOnClickListener(v->{try{String selected=NotesHistoryReader.month(input.getText().toString().trim());picker.dismiss();selectMonth(selected);}catch(IllegalArgumentException bad){input.setError(bad.getMessage());}}));picker.show();}
    private void chooseLabel(){TreeSet<String> labels=new TreeSet<>();for(Item entry:allItems())for(int n=0;n<entry.item.optJSONArray("labels").length();n++)labels.add(entry.item.optJSONArray("labels").optString(n));
        List<String> choices=new ArrayList<>();choices.add("");choices.addAll(labels);String[] names=new String[choices.size()];names[0]="全部标签";for(int i=1;i<names.length;i++)names[i]=choices.get(i);
        dialog().setTitle("本月记录中的标签").setSingleChoiceItems(names,choices.indexOf(label),(d,index)->{label=choices.get(index);d.dismiss();render();}).setNegativeButton("取消",null).show();}
    private void calendar(){
        YearMonth selected=YearMonth.parse(month);Map<String,Integer> counts=new HashMap<>();for(Item entry:filtered(true))counts.put(entry.date,counts.getOrDefault(entry.date,0)+1);
        LinearLayout box=column();LinearLayout weekdays=line();for(String day:new String[]{"一","二","三","四","五","六","日"}){TextView view=note(day,14,MUTED);view.setGravity(Gravity.CENTER);weekdays.addView(view,weight());}box.addView(weekdays);
        AlertDialog calendar=dialog().setTitle(month+" · 选择日期").setView(box).setNegativeButton("关闭",null).create();
        int offset=selected.atDay(1).getDayOfWeek().getValue()-1,cells=((offset+selected.lengthOfMonth()+6)/7)*7;
        for(int start=0;start<cells;start+=7){LinearLayout week=line();for(int cell=start;cell<start+7;cell++){int number=cell-offset+1;if(number<1||number>selected.lengthOfMonth()){TextView blank=note("",15,INK);week.addView(blank,new LinearLayout.LayoutParams(0,dp(48),1));continue;}
                String date=selected.atDay(number).toString();int count=counts.getOrDefault(date,0);Button day=control(Integer.toString(number)+(count>0?"\n"+count+"条":""),()->{selectedDate=date;calendar.dismiss();render();});day.setTextSize(13);day.setMinWidth(0);day.setMinimumWidth(0);day.setPadding(0,0,0,0);day.setContentDescription(date+"，"+count+"条记录");if(date.equals(selectedDate))day.setTypeface(null,Typeface.BOLD);week.addView(day,new LinearLayout.LayoutParams(0,dp(52),1));}box.addView(week);}
        box.addView(note("条数按当前分类、标签和全文筛选计算。",12,MUTED));calendar.show();
    }
    private void render(){if(monthButton==null)return;monthButton.setText(month);YearMonth selected=YearMonth.parse(month);previous.setEnabled(selected.getYear()>1||selected.getMonthValue()>1);next.setEnabled(selected.getYear()<9999||selected.getMonthValue()<12);labelButton.setText(label.isEmpty()?"标签 · 全部":"标签 · "+preview(label,6));dayButton.setVisibility(selectedDate.isEmpty()?View.GONE:View.VISIBLE);dayButton.setText(selectedDate+" · 查看整月 ×");rows.clear();
        if(payload==null)rows.add(new Row("等待完整月份副本",localNativeHistory?"正在读取本机原文，包括尚未同步的记录。":"首次读取需要登录和联网。原有完整缓存不会被失败或部分结果覆盖。",null,""));
        else {
            List<Item> visible=filtered(false);rows.add(new Row(month+" · "+categoryName(category)+" · "+visible.size()+" 条",(label.isEmpty()?"全部标签":"标签："+label)+(query.trim().isEmpty()?"":" · 全文："+query.trim())+"\n按日期分组，组内按更新时间倒序；标签来自该月记录。",null,""));
            String date="";for(Item entry:visible){if(!date.equals(entry.date)){date=entry.date;rows.add(new Row(date+" · "+weekday(date),"",null,date));}
                JSONObject item=entry.item;String body=item.optString("text","");String description=categoryName(item.optString("category"))+" · "+("legacy_daily_note".equals(item.optString("source"))?"旧版日记":"独立记录")+" · 更新 "+displayTime(item.optString("updated_at"));
                JSONArray labels=item.optJSONArray("labels");StringBuilder names=new StringBuilder();for(int i=0;labels!=null&&i<labels.length();i++){if(i>0)names.append(" / ");names.append(labels.optString(i));}if(names.length()>0)description+="\n"+names;if(localNativeHistory&&!item.optBoolean("labels_known"))description+="\n标签尚未核实；未当作无标签";
                rows.add(new Row(body.isEmpty()?"空记录（原文为空）":preview(body,120),description,item,entry.date));
            }
            if(visible.isEmpty())rows.add(new Row("没有符合筛选的记录","可切换分类、标签、日期或全文搜索条件。",null,""));
        }
        adapter.notifyDataSetChanged();
    }
    private List<Item> allItems(){List<Item> result=new ArrayList<>();JSONArray days=payload==null?null:payload.optJSONArray("days");if(days!=null)for(int d=0;d<days.length();d++){JSONObject day=days.optJSONObject(d);JSONArray items=day.optJSONArray("items");for(int i=0;i<items.length();i++)result.add(new Item(day.optString("date"),items.optJSONObject(i)));}return result;}
    private List<Item> filtered(boolean ignoreDate){List<Item> result=new ArrayList<>();String needle=query.trim().toLowerCase(Locale.ROOT);for(Item entry:allItems()){JSONObject item=entry.item;if(!category.isEmpty()&&!category.equals(item.optString("category")))continue;if(!ignoreDate&&!selectedDate.isEmpty()&&!selectedDate.equals(entry.date))continue;if(!needle.isEmpty()&&!item.optString("text","").toLowerCase(Locale.ROOT).contains(needle))continue;
            if(!label.isEmpty()){JSONArray values=item.optJSONArray("labels");boolean found=false;for(int i=0;i<values.length();i++)if(label.equals(values.optString(i)))found=true;if(!found)continue;}result.add(entry);}
        result.sort(Comparator.comparing((Item r)->r.date).reversed().thenComparing(r->r.item.optString("updated_at"),Comparator.reverseOrder()).thenComparing(r->r.item.optString("entity_id")));return result;}
    private void detail(String date,JSONObject item){LinearLayout body=column();String original=item.optString("text","");body.addView(note(date+" · "+categoryName(item.optString("category"))+" · "+("legacy_daily_note".equals(item.optString("source"))?"旧版日记":"独立记录"),14,MUTED));
        body.addView(note("创建："+(item.isNull("created_at")?"旧版日记未记录创建时刻":displayTime(item.optString("created_at")))+"\n更新："+displayTime(item.optString("updated_at")),13,MUTED));TextView text=note(original.isEmpty()?"（原文为空）":original,16,INK);text.setTextIsSelectable(true);body.addView(text);body.addView(note("这是只读月份副本。查看该日会进入主记录，按当时的真实版本读取；旧版原文保留。",12,MUTED));ScrollView scroll=new ScrollView(this);scroll.addView(body);
        dialog().setTitle("历史原文").setView(scroll).setNegativeButton("关闭",null).setNeutralButton("复制原文",(d,w)->copy(original)).setPositiveButton("在主记录查看该日",(d,w)->{
            try{String sourceId=NotesHistoryReader.sourceId(item,date);startActivity(new Intent(this,NativeWorkbenchActivity.class).putExtra("open_note_date",date).putExtra("open_note_category",item.getString("category")).putExtra("open_note_source_id",sourceId));}catch(Exception invalid){state.setText("原始记录来源无法核对，未打开编辑入口");}
        }).show();
    }
    private static String categoryName(String value){return "life".equals(value)?"生活":"work".equals(value)?"工作":"全部";}
    private static String weekday(String value){return "星期"+new String[]{"一","二","三","四","五","六","日"}[LocalDate.parse(value).getDayOfWeek().getValue()-1];}
    private static String displayTime(String value){String display=ReviewMetrics.dateTime(value);return display.isEmpty()?value:display+"（上海时间）";}
    private static String preview(String value,int max){int length=value.codePointCount(0,value.length());return length>max?value.substring(0,value.offsetByCodePoints(0,max))+"…":value;}
    private LinearLayout line(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.HORIZONTAL);return view;}
    private LinearLayout column(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);view.setPadding(dp(14),dp(8),dp(14),dp(8));return view;}
    private LinearLayout.LayoutParams weight(){return new LinearLayout.LayoutParams(0,-2,1);}
    private Button control(String title,Runnable action){Button view=button(title);view.setOnClickListener(v->action.run());return view;}
    private TextView note(String value,int size,int color){TextView view=text(value,size,color);view.setPadding(0,dp(5),0,dp(7));view.setLineSpacing(dp(2),1);return view;}
    private static final class Item{final String date;final JSONObject item;Item(String date,JSONObject item){this.date=date;this.item=item;}}
    private static final class Row{final String title,subtitle,date;final JSONObject item;Row(String title,String subtitle,JSONObject item,String date){this.title=title;this.subtitle=subtitle;this.item=item;this.date=date;}}
    private final class Rows extends BaseAdapter{public int getCount(){return rows.size();}public Object getItem(int p){return rows.get(p);}public long getItemId(int p){return p;}public boolean isEnabled(int p){return rows.get(p).item!=null;}public View getView(int position,View recycled,ViewGroup parent){LinearLayout row;if(recycled instanceof LinearLayout)row=(LinearLayout)recycled;else{row=column();TextView title=note("",16,INK),subtitle=note("",13,MUTED);row.addView(title);row.addView(subtitle);}Row value=rows.get(position);TextView title=(TextView)row.getChildAt(0),subtitle=(TextView)row.getChildAt(1);title.setText(value.title);title.setTypeface(null,value.item==null?Typeface.BOLD:Typeface.NORMAL);subtitle.setText(value.subtitle);subtitle.setVisibility(value.subtitle.isEmpty()?View.GONE:View.VISIBLE);return row;}}
}
