package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;

/** Read-only, first-party API. Paths include /api/v1; the returned data is unwrapped. */
public interface ModuleApi {
    JSONObject object(String path) throws Exception;
    default JSONObject object(String path, JSONObject protocolHeaders) throws Exception {
        if(protocolHeaders==null||protocolHeaders.length()==0)return object(path);
        throw new java.io.IOException("当前读取连接不支持完整标签协议");
    }
    JSONArray array(String path) throws Exception;
}
