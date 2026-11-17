package xyz.haoduoyu.personal.modules;

import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;

/** A completed collection or an explicitly partial read; never an invented server result. */
public final class ModuleData {
    public final JSONObject payload;
    public final boolean complete;
    public final String note;

    public ModuleData(JSONObject payload, boolean complete, String note) {
        if (payload == null) throw new IllegalArgumentException("Module payload is required");
        this.payload = JsonUtil.copy(payload);
        this.complete = complete;
        this.note = note == null ? "" : note;
    }

    public static ModuleData complete(JSONObject payload) { return new ModuleData(payload, true, ""); }
}
