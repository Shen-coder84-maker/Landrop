package org.json;

import java.util.LinkedHashMap;
import java.util.Map;

/** JVM 测试用极简 JSONObject（仅覆盖工程里用到的方法） */
public class JSONObject {
    private final Map<String, Object> map = new LinkedHashMap<String, Object>();

    public JSONObject() {
    }

    /** 只支持扁平对象：{"k":"v","n":1} */
    public JSONObject(String json) {
        int i = json.indexOf('{');
        int end = json.lastIndexOf('}');
        if (i < 0 || end <= i) return;
        String body = json.substring(i + 1, end);
        int p = 0;
        while (p < body.length()) {
            int k1 = body.indexOf('"', p);
            if (k1 < 0) break;
            int k2 = body.indexOf('"', k1 + 1);
            if (k2 < 0) break;
            String key = body.substring(k1 + 1, k2);
            int colon = body.indexOf(':', k2);
            if (colon < 0) break;
            int v = colon + 1;
            while (v < body.length() && body.charAt(v) == ' ') v++;
            if (v < body.length() && body.charAt(v) == '"') {
                int q2 = v + 1;
                StringBuilder sb = new StringBuilder();
                while (q2 < body.length() && body.charAt(q2) != '"') {
                    if (body.charAt(q2) == '\\' && q2 + 1 < body.length()) q2++;
                    sb.append(body.charAt(q2));
                    q2++;
                }
                map.put(key, sb.toString());
                p = q2 + 1;
            } else {
                int comma = body.indexOf(',', v);
                if (comma < 0) comma = body.length();
                String num = body.substring(v, comma).trim();
                try {
                    map.put(key, Double.valueOf(num));
                } catch (Exception e) {
                    map.put(key, num);
                }
                p = comma;
            }
            int next = body.indexOf(',', p);
            if (next < 0) break;
            p = next + 1;
        }
    }

    public JSONObject put(String k, Object v) {
        map.put(k, v);
        return this;
    }

    public String optString(String k) {
        Object v = map.get(k);
        return v == null ? "" : String.valueOf(v);
    }

    public String optString(String k, String def) {
        Object v = map.get(k);
        return v == null ? def : String.valueOf(v);
    }

    public int optInt(String k, int def) {
        Object v = map.get(k);
        if (v instanceof Number) return ((Number) v).intValue();
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (Exception e) {
            return def;
        }
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (!first) sb.append(",");
            first = false;
            sb.append('"').append(e.getKey()).append("\":");
            Object v = e.getValue();
            if (v instanceof Number || v instanceof Boolean) sb.append(v);
            else sb.append('"').append(String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return sb.append("}").toString();
    }
}
