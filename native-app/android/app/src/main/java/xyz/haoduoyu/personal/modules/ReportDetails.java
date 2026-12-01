package xyz.haoduoyu.personal.modules;

import org.json.*;
import java.util.*;

final class ReportDetails {
    private ReportDetails() {}
    // The same section boundaries drive both the checklist and the collapsed reminder text.
    private static int[] decisionRange(String[] lines) {
        int start = -1;
        for (int i = 0; i < lines.length; i++) {
            String line=lines[i].trim(),plain=line.replaceAll("^[\\s#>*_]+|[\\s*_:：]+$","").trim();
            boolean heading=line.matches("^#{1,6}\\s.*|^\\*\\*[^*]+\\*\\*[:：]?$|^[^\\s\\d-].{0,12}[:：]$");
            if (start < 0) {
                if (plain.contains("待你拍板") && (heading || plain.length() <= 12)) start = i;
            } else if (heading || plain.startsWith("已按你的决定执行") || plain.startsWith("已执行")) {
                return new int[]{start, i};
            }
        }
        return new int[]{start, lines.length};
    }

    static String withoutDecisionSection(String summary) {
        String[] lines = summary.split("\\r?\\n", -1);
        int[] range = decisionRange(lines);
        if (range[0] < 0) return summary;
        List<String> remainder = new ArrayList<>(Arrays.asList(lines));
        remainder.subList(range[0], range[1]).clear();
        return String.join("\n", remainder).trim();
    }

    static List<String> decisions(String summary){
        List<String> result=new ArrayList<>();
        String[] lines = summary.split("\\r?\\n");
        int[] range = decisionRange(lines);
        if (range[0] < 0) return result;
        for (int i = range[0] + 1; i < range[1]; i++) {
            String line = lines[i].trim();
            String item=line.replaceFirst("^(?:\\d{1,2}[.、)]|[-*•])\\s+","");
            if(item.isEmpty()||item.matches("(?:今天|今日|目前|暂时|这次)?[，, ]*(?:没有|无|暂无)(?:需要|要)?你?(?:拍板|决定)(?:的事|的事情|事项)?[。.！!]*"))continue;
            if(!line.equals(item)||result.isEmpty())result.add(item);
            else result.set(result.size()-1,result.get(result.size()-1)+item);
        }
        result.removeIf(item->item.matches(".*(?:[【（(\\[](已采纳|已否决|待定)[】）)\\]]|[—→:：-]\\s*(已采纳|已否决|待定)[。. ]*$).*"));
        return result;
    }
    static Object parsed(Object value){
        if(value instanceof String)try{return new JSONTokener((String)value).nextValue();}catch(JSONException ignored){}
        return value;
    }
    private static double number(Object value){
        if(value==null||value==JSONObject.NULL)return Double.NaN;
        try{double n=Double.parseDouble(value.toString());return Double.isFinite(n)&&n>=0?n:Double.NaN;}catch(NumberFormatException bad){return Double.NaN;}
    }
    private static Object field(JSONObject row,String... names){
        for(String name:names)if(!row.isNull(name))return row.opt(name);
        return null;
    }
    static final class Share {
        final String label; final double at,value;
        Share(String label,double at,double value){this.label=label;this.at=at;this.value=value;}
    }
    static List<String> percentages(Object encoded,boolean curve){
        List<String> lines=new ArrayList<>();
        for(Share p:shares(encoded,curve))lines.add(curve?String.format(Locale.CHINA,"读到 %.1f%%　剩余 %.1f%%",p.at,p.value)
                :String.format(Locale.CHINA,"%s　%.1f%%",p.label,p.value));
        return lines;
    }
    static List<Share> shares(Object encoded,boolean curve){
        Object data=parsed(encoded);List<double[]> pairs=new ArrayList<>();List<String> names=new ArrayList<>();
        if(!curve && data instanceof JSONObject){
            JSONObject map=(JSONObject)data;for(Iterator<String> it=map.keys();it.hasNext();){String k=it.next(); names.add(k);pairs.add(new double[]{0,number(map.opt(k))});}
        }else if(data instanceof JSONArray){
            JSONArray rows=(JSONArray)data;
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);JSONArray pair=rows.optJSONArray(i);
                if(!curve&&row!=null){names.add(row.optString("name"));pairs.add(new double[]{0,number(field(row,"rate","value"))});}
                if(curve&&(pair!=null||row!=null)){names.add("");pairs.add(new double[]{number(pair==null?field(row,"at","read_rate","x"):pair.opt(0)),number(pair==null?field(row,"remain","jump_rate","y"):pair.opt(1))});}
            }
        }
        double xScale=pairs.stream().anyMatch(p->p[0]>1)?1:100,yScale=pairs.stream().anyMatch(p->p[1]>1)?1:100;
        List<Integer> ids=new ArrayList<>();
        for(int i=0;i<pairs.size();i++){double[] p=pairs.get(i);if(p[0]*xScale<=100&&p[1]*yScale<=100 && (curve||!names.get(i).trim().isEmpty()))ids.add(i);}
        ids.sort(Comparator.comparingDouble(i->curve?pairs.get(i)[0]:-pairs.get(i)[1]));
        List<Share> result=new ArrayList<>();if(curve&&ids.size()<2)return result;
        for(int i:ids){double[] p=pairs.get(i);result.add(new Share(names.get(i),p[0]*xScale,p[1]*yScale));}
        return result;
    }
    static List<String> remarks(JSONArray notes,String id){
        List<JSONObject> matches=new ArrayList<>();
        for(int i=0;notes!=null&&i<notes.length();i++){
            JSONObject n=notes.optJSONObject(i);if(n==null||!"article_note".equals(n.optString("kind"))||!n.isNull("deleted_at"))continue;
            Object ids=parsed(n.opt("related_article_ids"));if(!(ids instanceof JSONArray))continue;
            JSONArray links=(JSONArray)ids;for(int j=0;j<links.length();j++)if(id.equals(links.optString(j))){matches.add(n);break;}
        }
        matches.sort(Comparator.comparing((JSONObject n)->n.optString("note_date")).reversed());
        List<String> lines=new ArrayList<>();for(JSONObject n:matches)lines.add(n.optString("note_date")+"　"+n.optString("title")+"\n"+n.optString("body_md"));return lines;
    }
}
