package xyz.haoduoyu.personal;

import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.TodoRemarks;

/** Read-only projection. A website note never replaces the separate native remark. */
final class TodoRemarkPresentation {
    private TodoRemarkPresentation() { }
    static String local(JSONObject state, String key, String date) {
        try {
            JSONObject features=state.optJSONObject(LocalFeatureRepository.NAMESPACE);
            if(features==null && state.has(LocalFeatureRepository.NAMESPACE))return "暂不可读取，原资料保留";
            return TodoRemarks.read(features==null?new JSONObject():features,key,date).getString("text");
        }catch(Exception invalid){return "暂不可读取，原资料保留";}
    }
    static String display(JSONObject state, String key, String date) {
        String website=website(state,key,date),local=local(state,key,date);
        return website+(website.isEmpty()||local.isEmpty()?"":"\n")+(local.isEmpty()?"":"本机备注："+local);
    }
    static String website(JSONObject state, String key, String date) {
        JSONObject entities=state==null?null:state.optJSONObject("entities"),entry=entities==null?null:entities.optJSONObject(key);
        JSONObject server=entry==null?null:entry.optJSONObject("server");
        if(server==null || !"todo".equals(server.optString("source")) || !key.equals(server.optString("entity_id"))
                || !date.equals(server.optString("date")) || !server.has("deleted_at") || !server.isNull("deleted_at") || !server.has("note"))return "";
        Object raw=server.opt("note");
        if(!(raw instanceof String) || !valid((String)raw))return "网页备注暂不可显示，原始记录保留";
        String note=(String)raw;
        return note.isEmpty()?"":"网页备注（上次读取）："+note;
    }
    private static boolean valid(String text) {
        if(text.length()>4000)return false;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(c<32 && c!='\t' && c!='\r' && c!='\n' || c==127)return false;
            if(Character.isHighSurrogate(c)){if(i+1>=text.length() || !Character.isLowSurrogate(text.charAt(++i)))return false;}
            else if(Character.isLowSurrogate(c))return false;
        }
        return true;
    }
}
