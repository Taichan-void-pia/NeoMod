package neo.entitymodel;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Blockbench の .bbmodel を読んだ物 (形・絵・動き)。
 * <p>
 * 座標は Blockbench のまま (1 = 1 ドット = 1/16 ブロック、y が上、足もとが 0、生き物の前は北 = -z)。
 * 骨 (outliner のグループ) の回転と箱の回転は、Blockbench と同じく Z・Y・X の順の角度 (x を先に掛ける)。
 * 動きの回転は、Blockbench の表示と同じく x・y の符号を反対にして足す (z はそのまま)。位置は x の符号を反対にして足す。
 */
final class BbModel {
    /** ふつう (周りの明るさで描く)。 */
    static final int MODE_DEFAULT = 0;
    /** 光る (Blockbench の render_mode "emissive"。明かりを無視して明るく、透けた所は描かない)。 */
    static final int MODE_EMISSIVE = 1;
    /** 足し算で光る (render_mode "additive"。黒は描かれず、明るい所ほど明るく足される。クモの目と同じ)。 */
    static final int MODE_ADDITIVE = 2;
    /** 骨。parent は親の番号 (無ければ -1)。親は必ず子より前に並ぶ。 */
    record Bone(String name, String uuid, int parent, float ox, float oy, float oz, float rx, float ry, float rz) {}

    /** 1 枚の四角。頂点 4 つ × (x, y, z, u, v)、u・v は 0〜1。法線は骨の座標での向き。 */
    record Quad(int bone, int texture, float[] v, float nx, float ny, float nz) {}

    /** 骨ごとの動きの 1 つの成分 (回転・位置・大きさ)。 */
    record Track(float[] times, float[][] values, String[] interp) {}

    /** 1 つの動き。tracks は [骨][0 回転 / 1 位置 / 2 大きさ] で、無い成分は null。 */
    record Animation(String name, String loop, float length, Track[][] tracks) {
        boolean once() { return "once".equals(loop); }
        boolean hold() { return "hold".equals(loop); }
    }

    final String id;
    final List<Bone> bones;
    final List<Quad> quads;
    final List<byte[]> textures;   // 埋め込みの PNG (無い絵は null)
    final List<String> textureNames;
    /** 絵ごとの描き方 (MODE_*)。Blockbench の絵の render_mode から決める。 */
    final int[] renderModes;
    /** 絵ごとの、上に重ねて光らせる絵の番号 (名前が「元の名前_e」の絵)。無ければ -1。重ねる側の絵は、自分の四角を持たなければ単独では描かない。 */
    final int[] glowLayers;
    final Map<String, Animation> animations;
    /** 合う生き物の種類 (例 minecraft:husk)。null ならどの種類でも。 */
    final String entityType;
    final NameMatcher name;
    final float scale;
    final int headBone;

    private BbModel(String id, List<Bone> bones, List<Quad> quads, List<byte[]> textures, List<String> textureNames,
                    int[] renderModes, int[] glowLayers,
                    Map<String, Animation> animations, String entityType, NameMatcher name, float scale, int headBone) {
        this.id = id;
        this.bones = bones;
        this.quads = quads;
        this.textures = textures;
        this.textureNames = textureNames;
        this.renderModes = renderModes;
        this.glowLayers = glowLayers;
        this.animations = animations;
        this.entityType = entityType;
        this.name = name;
        this.scale = scale;
        this.headBone = headBone;
    }

    /** 読む。合う生き物の決まり (neo.render、無ければ neo.entity.displayName の名前) が無い時は null。 */
    static BbModel parse(String id, JsonObject root) {
        JsonObject neo = root.has("neo") && root.get("neo").isJsonObject() ? root.getAsJsonObject("neo") : new JsonObject();
        JsonObject render = neo.has("render") && neo.get("render").isJsonObject() ? neo.getAsJsonObject("render") : new JsonObject();
        String nameRaw = str(render, "name", null);
        if (nameRaw == null && neo.has("entity") && neo.get("entity").isJsonObject()) nameRaw = str(neo.getAsJsonObject("entity"), "displayName", null);
        if (nameRaw == null || nameRaw.isEmpty()) return null;
        String entityType = str(render, "entity", null);
        float scale = render.has("scale") ? render.get("scale").getAsFloat() : 1.0F;
        String headName = str(render, "head", "head");

        // 絵の大きさ (uv の単位)
        JsonObject res = root.has("resolution") ? root.getAsJsonObject("resolution") : new JsonObject();
        float defW = res.has("width") ? res.get("width").getAsFloat() : 16, defH = res.has("height") ? res.get("height").getAsFloat() : 16;
        List<byte[]> textures = new ArrayList<>();
        List<String> textureNames = new ArrayList<>();
        List<float[]> uvSize = new ArrayList<>();
        List<Integer> modes = new ArrayList<>();
        Map<String, Integer> textureIndex = new HashMap<>();
        if (root.has("textures")) for (JsonElement e : root.getAsJsonArray("textures")) {
            JsonObject t = e.getAsJsonObject();
            String src = str(t, "source", "");
            byte[] png = null;
            int comma = src.indexOf(',');
            if (src.startsWith("data:image/png;base64,") && comma > 0) png = Base64.getDecoder().decode(src.substring(comma + 1));
            textureIndex.put(str(t, "uuid", String.valueOf(textures.size())), textures.size());
            textureIndex.put(str(t, "id", String.valueOf(textures.size())), textures.size());
            textures.add(png);
            textureNames.add(str(t, "name", "texture" + textures.size()));
            String mode = str(t, "render_mode", "default");
            modes.add("emissive".equals(mode) ? MODE_EMISSIVE : "additive".equals(mode) ? MODE_ADDITIVE : MODE_DEFAULT);
            float uw = t.has("uv_width") ? t.get("uv_width").getAsFloat() : defW, uh = t.has("uv_height") ? t.get("uv_height").getAsFloat() : defH;
            uvSize.add(new float[] {uw, uh});
        }

        // 骨 (outliner)。箱は uuid で骨に結ぶ
        List<Bone> bones = new ArrayList<>();
        Map<String, Integer> cubeBone = new HashMap<>();
        bones.add(new Bone("", "", -1, 0, 0, 0, 0, 0, 0)); // 骨に入っていない箱の置き場
        if (root.has("outliner")) walk(root.getAsJsonArray("outliner"), 0, bones, cubeBone);
        int headBone = -1;
        for (int i = 0; i < bones.size(); i++) if (bones.get(i).name().equals(headName)) { headBone = i; break; }

        // 箱 → 四角 (箱の回転は先に掛けておく)
        List<Quad> quads = new ArrayList<>();
        if (root.has("elements")) for (JsonElement e : root.getAsJsonArray("elements")) {
            JsonObject el = e.getAsJsonObject();
            if (!"cube".equals(str(el, "type", "cube"))) continue;
            if (el.has("visibility") && !el.get("visibility").getAsBoolean()) continue;
            int bone = cubeBone.getOrDefault(str(el, "uuid", ""), 0);
            float[] from = vec(el, "from", 0), to = vec(el, "to", 0), origin = vec(el, "origin", 0), rot = vec(el, "rotation", 0);
            float inf = el.has("inflate") ? el.get("inflate").getAsFloat() : 0;
            float x1 = Math.min(from[0], to[0]) - inf, y1 = Math.min(from[1], to[1]) - inf, z1 = Math.min(from[2], to[2]) - inf;
            float x2 = Math.max(from[0], to[0]) + inf, y2 = Math.max(from[1], to[1]) + inf, z2 = Math.max(from[2], to[2]) + inf;
            Matrix4f m = new Matrix4f().translate(origin[0], origin[1], origin[2])
                .rotateZ(rad(rot[2])).rotateY(rad(rot[1])).rotateX(rad(rot[0]))
                .translate(-origin[0], -origin[1], -origin[2]);
            if (!el.has("faces")) continue;
            JsonObject faces = el.getAsJsonObject("faces");
            for (String dir : new String[] {"north", "south", "east", "west", "up", "down"}) {
                if (!faces.has(dir) || !faces.get(dir).isJsonObject()) continue;
                JsonObject f = faces.getAsJsonObject(dir);
                if (!f.has("texture") || f.get("texture").isJsonNull()) continue;
                JsonElement te = f.get("texture");
                Integer tex = te.isJsonPrimitive() && te.getAsJsonPrimitive().isNumber() ? Integer.valueOf(te.getAsInt()) : textureIndex.get(te.getAsString());
                if (tex == null || tex < 0 || tex >= textures.size()) continue;
                float[] uv = vec(f, "uv", 0);
                float[] size = uvSize.get(tex);
                float[][] c = corners(dir, x1, y1, z1, x2, y2, z2);
                // 外から見て 左上・右上・右下・左下 に (u1,v1)・(u2,v1)・(u2,v2)・(u1,v2)
                float[][] uvs = {{uv[0], uv[1]}, {uv[2], uv[1]}, {uv[2], uv[3]}, {uv[0], uv[3]}};
                int turn = f.has("rotation") ? ((f.get("rotation").getAsInt() / 90) % 4 + 4) % 4 : 0;
                float[] v = new float[20];
                for (int k = 0; k < 4; k++) {
                    Vector3f p = m.transformPosition(new Vector3f(c[k][0], c[k][1], c[k][2]));
                    float[] t = uvs[(k + 4 - turn) % 4];
                    v[k * 5] = p.x; v[k * 5 + 1] = p.y; v[k * 5 + 2] = p.z;
                    v[k * 5 + 3] = t[0] / size[0]; v[k * 5 + 4] = t[1] / size[1];
                }
                Vector3f n = m.transformDirection(normal(dir)).normalize();
                quads.add(new Quad(bone, tex, v, n.x, n.y, n.z));
            }
        }

        // 動き
        Map<String, Integer> boneByUuid = new HashMap<>();
        Map<String, Integer> boneByName = new HashMap<>();
        for (int i = 1; i < bones.size(); i++) { boneByUuid.put(bones.get(i).uuid(), i); boneByName.putIfAbsent(bones.get(i).name(), i); }
        Map<String, Animation> animations = new HashMap<>();
        if (root.has("animations")) for (JsonElement e : root.getAsJsonArray("animations")) {
            JsonObject a = e.getAsJsonObject();
            String aname = str(a, "name", "");
            if (aname.isEmpty()) continue;
            Track[][] tracks = new Track[bones.size()][3];
            if (a.has("animators")) for (Map.Entry<String, JsonElement> an : a.getAsJsonObject("animators").entrySet()) {
                JsonObject ao = an.getValue().getAsJsonObject();
                Integer b = boneByUuid.get(an.getKey());
                if (b == null) b = boneByName.get(str(ao, "name", ""));
                if (b == null || !ao.has("keyframes")) continue;
                Map<String, List<JsonObject>> byChannel = new HashMap<>();
                for (JsonElement k : ao.getAsJsonArray("keyframes")) {
                    JsonObject kf = k.getAsJsonObject();
                    byChannel.computeIfAbsent(str(kf, "channel", ""), x -> new ArrayList<>()).add(kf);
                }
                String[] channels = {"rotation", "position", "scale"};
                for (int ch = 0; ch < 3; ch++) {
                    List<JsonObject> list = byChannel.get(channels[ch]);
                    if (list == null || list.isEmpty()) continue;
                    list.sort((p, q) -> Float.compare(p.get("time").getAsFloat(), q.get("time").getAsFloat()));
                    float[] times = new float[list.size()];
                    float[][] values = new float[list.size()][];
                    String[] interp = new String[list.size()];
                    for (int i = 0; i < list.size(); i++) {
                        JsonObject kf = list.get(i);
                        times[i] = kf.get("time").getAsFloat();
                        interp[i] = str(kf, "interpolation", "linear");
                        JsonArray dps = kf.getAsJsonArray("data_points");
                        JsonObject dp = dps.get(0).getAsJsonObject();
                        float def = ch == 2 ? 1 : 0;
                        values[i] = new float[] {num(dp, "x", def), num(dp, "y", def), num(dp, "z", def)};
                    }
                    tracks[b][ch] = new Track(times, values, interp);
                }
            }
            animations.put(aname, new Animation(aname, str(a, "loop", "once"), a.has("length") ? a.get("length").getAsFloat() : 0, tracks));
        }
        // 重ねる光る絵: 「元の名前_e」(.png は除いて比べる) の絵を、元の絵の四角の上にもう 1 度、光らせて描く (OptiFine・Figura の _e と同じ決まり)
        int[] renderModes = new int[textures.size()];
        int[] glowLayers = new int[textures.size()];
        Map<String, Integer> byName = new HashMap<>();
        for (int i = 0; i < textures.size(); i++) {
            renderModes[i] = modes.get(i);
            glowLayers[i] = -1;
            byName.putIfAbsent(baseName(textureNames.get(i)), i);
        }
        for (int i = 0; i < textures.size(); i++) {
            String n = baseName(textureNames.get(i));
            if (!n.endsWith("_e")) continue;
            Integer base = byName.get(n.substring(0, n.length() - 2));
            if (base != null && base != i && glowLayers[base] < 0) glowLayers[base] = i;
        }
        return new BbModel(id, bones, quads, textures, textureNames, renderModes, glowLayers, animations, entityType, NameMatcher.parse(nameRaw), scale, headBone);
    }

    private static String baseName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".png") ? n.substring(0, n.length() - 4) : n;
    }

    private static void walk(JsonArray children, int parent, List<Bone> bones, Map<String, Integer> cubeBone) {
        for (JsonElement c : children) {
            if (c.isJsonPrimitive()) { cubeBone.put(c.getAsString(), parent); continue; }
            if (!c.isJsonObject()) continue;
            JsonObject g = c.getAsJsonObject();
            if (g.has("visibility") && !g.get("visibility").getAsBoolean()) continue;
            float[] o = vec(g, "origin", 0), r = vec(g, "rotation", 0);
            int index = bones.size();
            bones.add(new Bone(str(g, "name", ""), str(g, "uuid", ""), parent, o[0], o[1], o[2], r[0], r[1], r[2]));
            if (g.has("children")) walk(g.getAsJsonArray("children"), index, bones, cubeBone);
        }
    }

    /** 外から見て 左上・右上・右下・左下 (Java のブロックの模型と同じ並び)。 */
    private static float[][] corners(String dir, float x1, float y1, float z1, float x2, float y2, float z2) {
        return switch (dir) {
            case "north" -> new float[][] {{x2, y2, z1}, {x1, y2, z1}, {x1, y1, z1}, {x2, y1, z1}};
            case "south" -> new float[][] {{x1, y2, z2}, {x2, y2, z2}, {x2, y1, z2}, {x1, y1, z2}};
            case "east" -> new float[][] {{x2, y2, z2}, {x2, y2, z1}, {x2, y1, z1}, {x2, y1, z2}};
            case "west" -> new float[][] {{x1, y2, z1}, {x1, y2, z2}, {x1, y1, z2}, {x1, y1, z1}};
            case "up" -> new float[][] {{x1, y2, z1}, {x2, y2, z1}, {x2, y2, z2}, {x1, y2, z2}};
            default -> new float[][] {{x1, y1, z2}, {x2, y1, z2}, {x2, y1, z1}, {x1, y1, z1}};
        };
    }

    private static Vector3f normal(String dir) {
        return switch (dir) {
            case "north" -> new Vector3f(0, 0, -1);
            case "south" -> new Vector3f(0, 0, 1);
            case "east" -> new Vector3f(1, 0, 0);
            case "west" -> new Vector3f(-1, 0, 0);
            case "up" -> new Vector3f(0, 1, 0);
            default -> new Vector3f(0, -1, 0);
        };
    }

    /**
     * 動きの 1 つの成分の値 (t は秒)。キーフレームの間は、どちらかが catmullrom なら Catmull-Rom、前が step ならその値、それ以外は直線。
     * Molang の式は読まない (数にならない値は 0、大きさは 1)。
     */
    static void sample(Track track, float t, float[] out) {
        float[] times = track.times();
        float[][] v = track.values();
        int n = times.length;
        if (n == 1 || t <= times[0]) { System.arraycopy(v[0], 0, out, 0, 3); return; }
        if (t >= times[n - 1]) { System.arraycopy(v[n - 1], 0, out, 0, 3); return; }
        int i = 0;
        while (i < n - 2 && t >= times[i + 1]) i++;
        float span = times[i + 1] - times[i];
        float a = span <= 0 ? 1 : (t - times[i]) / span;
        String before = track.interp()[i], after = track.interp()[i + 1];
        if ("step".equals(before)) { System.arraycopy(v[i], 0, out, 0, 3); return; }
        if ("catmullrom".equals(before) || "catmullrom".equals(after)) {
            float[] p0 = v[Math.max(0, i - 1)], p1 = v[i], p2 = v[i + 1], p3 = v[Math.min(n - 1, i + 2)];
            float a2 = a * a, a3 = a2 * a;
            for (int k = 0; k < 3; k++) {
                out[k] = 0.5F * (2 * p1[k] + (-p0[k] + p2[k]) * a + (2 * p0[k] - 5 * p1[k] + 4 * p2[k] - p3[k]) * a2 + (-p0[k] + 3 * p1[k] - 3 * p2[k] + p3[k]) * a3);
            }
            return;
        }
        for (int k = 0; k < 3; k++) out[k] = v[i][k] + (v[i + 1][k] - v[i][k]) * a;
    }

    static float rad(float deg) { return deg * (float) (Math.PI / 180.0); }

    private static String str(JsonObject o, String key, String def) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : def;
    }

    private static float[] vec(JsonObject o, String key, float def) {
        float[] r = {def, def, def, def};
        if (!o.has(key) || !o.get(key).isJsonArray()) return r;
        JsonArray a = o.getAsJsonArray(key);
        for (int i = 0; i < Math.min(4, a.size()); i++) r[i] = a.get(i).getAsFloat();
        return r;
    }

    private static float num(JsonObject o, String key, float def) {
        if (!o.has(key)) return def;
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive()) return def;
        String s = e.getAsString().trim();
        if (s.isEmpty()) return def;
        try { return Float.parseFloat(s); } catch (NumberFormatException ex) { return def; }
    }

    /** OptiFine の名前の条件 (完全一致・pattern:・ipattern:・regex:・iregex:、先頭の ! で否定)。 */
    record NameMatcher(Pattern pattern, String exact, boolean negate) {
        static NameMatcher parse(String raw) {
            String s = raw;
            boolean negate = s.startsWith("!");
            if (negate) s = s.substring(1);
            int ci = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
            if (s.startsWith("pattern:")) return new NameMatcher(wildcard(s.substring(8), 0), null, negate);
            if (s.startsWith("ipattern:")) return new NameMatcher(wildcard(s.substring(9), ci), null, negate);
            if (s.startsWith("regex:")) return new NameMatcher(Pattern.compile(s.substring(6)), null, negate);
            if (s.startsWith("iregex:")) return new NameMatcher(Pattern.compile(s.substring(7), ci), null, negate);
            return new NameMatcher(null, s, negate);
        }

        boolean matches(String name) {
            if (name == null) return negate;
            boolean m = pattern != null ? pattern.matcher(name).matches() : exact.equals(name);
            return m != negate;
        }

        private static Pattern wildcard(String glob, int flags) {
            StringBuilder re = new StringBuilder();
            for (char c : glob.toCharArray()) {
                if (c == '*') re.append(".*");
                else if (c == '?') re.append('.');
                else re.append(Pattern.quote(String.valueOf(c)));
            }
            return Pattern.compile(re.toString(), flags);
        }
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%s (骨 %d・面 %d・動き %d)", id, bones.size() - 1, quads.size(), animations.size());
    }
}
