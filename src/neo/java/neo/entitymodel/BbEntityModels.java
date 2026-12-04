package neo.entitymodel;

import java.io.Reader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import neo.entitytex.NamedRenderState;
import neo.menu.config.ModManagerConfig;
import neo.util.NeoAssets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 名前を付けた生き物を、リソースパックの Blockbench の模型 (.bbmodel) で描く。
 * <p>
 * 置き場所: {@code assets/<名前空間>/neo/entity/**}{@code /*.bbmodel}。形・埋め込みの絵・動きをそのまま読む。
 * どの生き物に使うかは bbmodel の {@code neo.render} に書く:
 * <pre>
 * "neo": { "render": { "entity": "minecraft:husk", "name": "regex:風見の守り手.*", "scale": 1.0, "head": "head" } }
 * </pre>
 * {@code name} は OptiFine の名前の条件と同じ書き方 (無ければ {@code neo.entity.displayName} の完全一致)。{@code entity} を省くとどの種類でも合う。
 * <p>
 * 動きの選び方: 止まっている間は {@code idle}、歩く速さに合わせて {@code walk} を重ねる。その上に 1 つだけ「技の動き」を重ねる:
 * 死んでいく間は {@code death}、それ以外はオフハンドの品の custom_model_data の strings に動きの名前があればそれ
 * ({@code 名前#何か} と書くと、# の後ろが変わるたびに頭から出し直す)、無ければ腕を振った時に {@code attack}。
 * strings の中の loop の動きは、idle の代わりの「ふだんの動き」になる (例 {@code ["sword_guard","sword_strike#3"]}: 持ち替えた後の構えの上で斬る)。
 * 切り替わりは 0.15 秒でつなぐ。once の動きは終わると元へ戻り、hold は最後の形で止まる。
 * <p>
 * 光る絵: Blockbench で絵の描き方 (render_mode) を「発光」(emissive) にした絵は明かりを無視して明るく、「加算」(additive) はクモの目と同じ足し算で描く。
 * 名前が「元の名前_e」の絵は、元の絵を貼った四角の上にもう 1 度、光らせて重ねる (透けた所は描かない。目・紋・刃の筋だけを描いた絵にする。縦横の比を元の絵と揃えれば大きさは違ってよい。_e の絵を「加算」にすると足し算で重ねる)。
 * <p>
 * 機能のスイッチは「ランダムエンティティ互換」(random_entity_textures) と共通。合わない生き物・OFF の時は今までどおりバニラの形で描く。
 */
public final class BbEntityModels {
    private static final Logger LOGGER = LoggerFactory.getLogger("neo");
    private static final String DIR = "neo/entity";
    private static final float FADE = 3.0F; // つなぎの長さ (tick)
    /** 光の最大値 (ブロック光 15・空の光 15。バニラの LightTexture.FULL_BRIGHT と同じ値)。 */
    private static final int FULL_BRIGHT = 0xF000F0;

    /** 読んだ模型 (リソースの再読み込みで捨てる)。null はまだ読んでいない。 */
    private static volatile List<Loaded> models;
    /** 個体ごとの、合った模型と動きの覚え。見なくなった個体の分は時間で捨てる。 */
    private static final Cache<UUID, Animator> ANIMATORS = CacheBuilder.newBuilder()
        .expireAfterAccess(Duration.ofMinutes(2)).maximumSize(4096).build();

    private BbEntityModels() {}

    /** 読んだ模型と、登録した絵。 */
    record Loaded(BbModel model, Identifier[] textures) {}

    /** 描く時に渡す物 (描画用データに持たせる)。matrices は骨ごとの 4×4 (列優先)。 */
    public record Pose(Loaded loaded, float[] matrices) {}

    /** リソースの再読み込みの始まり (neo.mixin.MixinReloadableResourceManager)。 */
    public static void clear() {
        List<Loaded> old = models;
        models = null;
        ANIMATORS.invalidateAll();
        if (old == null || old.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            TextureManager tm = mc.getTextureManager();
            for (Loaded l : old) for (Identifier id : l.textures()) if (id != null) tm.release(id);
        });
    }

    /**
     * 描画用データを作る時 (neo.mixin.MixinLivingEntityRendererBbModel)。合う模型があれば、骨の形をいまの時点で決めて持たせる。
     * 名前 (NamedRenderState) は先に EntityRenderer#extractRenderState で写してある。
     */
    public static void extract(LivingEntity entity, LivingEntityRenderState state, float partialTick) {
        ModelRenderState holder = (ModelRenderState) state;
        holder.neo$setBbPose(null);
        if (!ModManagerConfig.RANDOM_ENTITY_TEXTURES.getValue()) {
            if (models != null) clear(); // OFF にしたら溜めた物を捨てる (P-42)
            return;
        }
        String name = ((NamedRenderState) state).neo$customName();
        if (name == null) return;
        List<Loaded> all = models();
        if (all.isEmpty()) return;

        UUID id = entity.getUUID();
        Animator anim = ANIMATORS.getIfPresent(id);
        if (anim == null || !name.equals(anim.name)) {
            Loaded hit = find(all, entity, name);
            if (anim == null) anim = new Animator();
            anim.name = name;
            if (anim.loaded != hit) anim.reset();
            anim.loaded = hit;
            ANIMATORS.put(id, anim);
        }
        if (anim.loaded == null) return;
        holder.neo$setBbPose(anim.pose(entity, state, entity.tickCount + partialTick, partialTick));
    }

    /**
     * 体を描く所 (neo.mixin.MixinLivingEntityRendererBbModel が LivingEntityRenderer#submit の submitModel を包む)。
     * 模型を描いたら true (元の体は描かない)。pose は元の体を描く直前の物 (向き・大きさ・上下の反転が済んでいる)。
     */
    public static boolean submit(LivingEntityRenderState state, PoseStack pose, SubmitNodeCollector collector, int light, int overlay, int tint) {
        Pose p = ((ModelRenderState) state).neo$bbPose();
        if (p == null) return false;
        BbModel model = p.loaded().model();
        pose.pushPose();
        // LivingEntityRenderer が掛けた translate(0,-1.501,0)・scale(-1,-1,1) を打ち消し、足もとを原点・y を上・前を -z にする
        pose.translate(0.0F, 1.501F, 0.0F);
        pose.scale(-1.0F, -1.0F, 1.0F);
        float s = model.scale / 16.0F;
        pose.scale(s, s, s);
        boolean translucent = (tint >>> 24) < 0xFF;
        Identifier[] textures = p.loaded().textures();
        float[] matrices = p.matrices();
        for (int t = 0; t < textures.length; t++) {
            if (textures[t] == null) continue;
            final int tex = t;
            int mode = model.renderModes[t];
            RenderType type = switch (mode) {
                case BbModel.MODE_EMISSIVE -> RenderTypes.entityTranslucentEmissive(textures[t]);
                case BbModel.MODE_ADDITIVE -> RenderTypes.eyes(textures[t]);
                default -> translucent ? RenderTypes.entityTranslucent(textures[t]) : RenderTypes.entityCutout(textures[t]);
            };
            int l = mode == BbModel.MODE_DEFAULT ? light : FULL_BRIGHT;
            collector.submitCustomGeometry(pose, type, (last, vc) -> draw(model, tex, matrices, last, vc, l, overlay, tint));
        }
        // 重ねる光る絵 (_e): 体の後に描く (バニラの光る重ね描き LivingEntityEmissiveLayer と同じく order 1)
        for (int t = 0; t < textures.length; t++) {
            int g = model.glowLayers[t];
            if (g < 0 || textures[g] == null) continue;
            final int tex = t;
            // 重ねる絵自身を「加算」にしていれば足し算で光らせる (それ以外は発光)
            RenderType type = model.renderModes[g] == BbModel.MODE_ADDITIVE ? RenderTypes.eyes(textures[g]) : RenderTypes.entityTranslucentEmissive(textures[g]);
            collector.order(1).submitCustomGeometry(pose, type, (last, vc) -> draw(model, tex, matrices, last, vc, FULL_BRIGHT, overlay, tint));
        }
        pose.popPose();
        return true;
    }

    /** 模型を描いている生き物は、鎧・手の品などの重ね描き (layers) をしない。 */
    public static boolean hidesLayers(LivingEntityRenderState state) {
        return ((ModelRenderState) state).neo$bbPose() != null;
    }

    private static void draw(BbModel model, int tex, float[] matrices, PoseStack.Pose last, VertexConsumer vc, int light, int overlay, int tint) {
        int n = model.bones.size();
        Matrix4f[] pos = new Matrix4f[n];
        Matrix3f[] nor = new Matrix3f[n];
        Vector3f p = new Vector3f();
        Vector3f nv = new Vector3f();
        for (BbModel.Quad q : model.quads) {
            if (q.texture() != tex) continue;
            int b = q.bone();
            if (pos[b] == null) {
                Matrix4f bm = new Matrix4f().set(matrices, b * 16);
                pos[b] = new Matrix4f(last.pose()).mul(bm);
                nor[b] = new Matrix3f(last.normal()).mul(new Matrix3f(bm));
            }
            nor[b].transform(nv.set(q.nx(), q.ny(), q.nz()));
            if (nv.lengthSquared() > 1.0E-8F) nv.normalize();
            float[] v = q.v();
            for (int k = 0; k < 4; k++) {
                pos[b].transformPosition(p.set(v[k * 5], v[k * 5 + 1], v[k * 5 + 2]));
                vc.addVertex(p.x, p.y, p.z, tint, v[k * 5 + 3], v[k * 5 + 4], overlay, light, nv.x, nv.y, nv.z);
            }
        }
    }

    private static Loaded find(List<Loaded> all, LivingEntity entity, String name) {
        String type = EntityType.getKey(entity.getType()).toString();
        for (Loaded l : all) {
            BbModel m = l.model();
            if (m.entityType != null && !m.entityType.equals(type)) continue;
            if (m.name.matches(name)) return l;
        }
        return null;
    }

    private static List<Loaded> models() {
        List<Loaded> m = models;
        if (m == null) {
            m = load();
            models = m;
        }
        return m;
    }

    private static List<Loaded> load() {
        Minecraft mc = Minecraft.getInstance();
        ResourceManager resources = mc.getResourceManager();
        List<Loaded> out = new ArrayList<>();
        Map<Identifier, Resource> found = resources.listResources(DIR, id -> id.getPath().endsWith(".bbmodel"));
        for (Map.Entry<Identifier, Resource> e : found.entrySet()) {
            Identifier file = e.getKey();
            try (Reader reader = e.getValue().openAsReader()) {
                BbModel model = BbModel.parse(file.toString(), JsonParser.parseReader(reader).getAsJsonObject());
                if (model == null) {
                    LOGGER.warn("[NeoMods] 生き物の模型 {}: neo.render.name も neo.entity.displayName も無いので使わない", file);
                    continue;
                }
                Identifier[] textures = new Identifier[model.textures.size()];
                for (int i = 0; i < textures.length; i++) {
                    byte[] png = model.textures.get(i);
                    if (png == null) continue;
                    String path = "dynamic/bbmodel/" + file.getNamespace() + "/" + file.getPath().replaceAll("[^a-z0-9/._-]", "_") + "/" + i;
                    Identifier texId = Identifier.fromNamespaceAndPath(NeoAssets.NAMESPACE, path.toLowerCase(Locale.ROOT));
                    NativeImage image = NativeImage.read(png);
                    mc.getTextureManager().register(texId, new DynamicTexture(() -> "neo bbmodel " + texId, image));
                    textures[i] = texId;
                }
                out.add(new Loaded(model, textures));
                LOGGER.info("[NeoMods] 生き物の模型: {}", model);
            } catch (Exception ex) {
                LOGGER.warn("[NeoMods] 生き物の模型 {} を読めなかった: {}", file, ex.toString());
            }
        }
        return out;
    }

    /**
     * オフハンドの品の custom_model_data の strings から、模型にある動きの名前 (# の前) を探す。無ければ null。
     * loop の動きは「ふだんの動き」(idle の代わり)、それ以外は「技の動き」として、それぞれ最初の 1 つを使う。
     */
    private static String signal(LivingEntity entity, BbModel model, boolean loop) {
        ItemStack off = entity.getOffhandItem();
        if (off.isEmpty()) return null;
        CustomModelData data = off.get(DataComponents.CUSTOM_MODEL_DATA);
        if (data == null) return null;
        for (String s : data.strings()) {
            BbModel.Animation a = model.animations.get(base(s));
            if (a != null && "loop".equals(a.loop()) == loop) return s;
        }
        return null;
    }

    private static String base(String key) {
        int hash = key.indexOf('#');
        return hash < 0 ? key : key.substring(0, hash);
    }

    /** 個体ごとの動きの覚え。描画のスレッドだけが触る。 */
    private static final class Animator {
        String name;
        Loaded loaded;
        String key;          // 今の技の動きの合図 (名前#何か)。null は無し
        float start;         // 始まった時 (tick)
        String prevKey;      // 1 つ前の技の動き (つなぎの間だけ使う)
        float prevStart;
        boolean swinging;

        void reset() { key = null; prevKey = null; swinging = false; }

        Pose pose(LivingEntity entity, LivingEntityRenderState state, float age, float partialTick) {
            BbModel model = loaded.model();
            int n = model.bones.size();
            float[] rot = new float[n * 3], pos = new float[n * 3], scl = new float[n * 3];
            java.util.Arrays.fill(scl, 1.0F);

            // 技の動きを選ぶ
            String want = null;
            boolean swingNow = entity.getSwingAnimation(partialTick) > 0.0F;
            if (state.deathTime > 0.0F && model.animations.containsKey("death")) want = "death";
            if (want == null) want = signal(entity, model, false);
            if (want == null && key != null && key.startsWith("attack#") && !finished(model, key, age - start)) want = key;
            if (want == null && swingNow && !swinging && model.animations.containsKey("attack")) want = "attack#" + (int) age;
            swinging = swingNow;
            if (!java.util.Objects.equals(want, key)) {
                prevKey = key;
                prevStart = start;
                key = want;
                start = age;
            }

            // ふだん (idle。合図に loop の動きがあればそれ) と歩き (walk)
            String idleKey = signal(entity, model, true);
            BbModel.Animation idle = model.animations.get(idleKey != null ? base(idleKey) : "idle");
            if (idle != null) apply(model, idle, loopTime(idle, age / 20.0F), 1.0F, rot, pos, scl);
            BbModel.Animation walk = model.animations.get("walk");
            float walkW = Math.min(1.0F, state.walkAnimationSpeed * 2.0F);
            if (walk != null && walkW > 0.001F) {
                float cycle = state.walkAnimationPos * 0.6662F / (float) (2.0 * Math.PI); // バニラの脚の振りの 1 周 = walk の 1 周
                apply(model, walk, loopTime(walk, cycle * walk.length()), walkW, rot, pos, scl);
            }

            // 技の動き (1 つ前 → 今 をつなぐ)
            float since = age - start;
            float fadeIn = Math.min(1.0F, since / FADE);
            if (prevKey != null && fadeIn < 1.0F) {
                BbModel.Animation prev = model.animations.get(base(prevKey));
                if (prev != null) {
                    float w = layerWeight(prev, age - prevStart);
                    if (key == null) w *= 1.0F - fadeIn;
                    apply(model, prev, actionTime(prev, (age - prevStart) / 20.0F), w, rot, pos, scl);
                }
            }
            if (key != null) {
                BbModel.Animation cur = model.animations.get(base(key));
                if (cur != null) {
                    float w = Math.min(fadeIn, layerWeight(cur, since));
                    if (w > 0.0F) apply(model, cur, actionTime(cur, since / 20.0F), w, rot, pos, scl);
                }
            }

            // 頭を見ている方へ向ける
            float headPitch = model.headBone > 0 ? state.xRot : 0.0F, headYaw = model.headBone > 0 ? state.yRot : 0.0F;

            float[] out = new float[n * 16];
            Matrix4f[] world = new Matrix4f[n];
            world[0] = new Matrix4f();
            world[0].get(out, 0);
            for (int i = 1; i < n; i++) {
                BbModel.Bone b = model.bones.get(i);
                float ex = b.rx() - rot[i * 3], ey = b.ry() - rot[i * 3 + 1], ez = b.rz() + rot[i * 3 + 2];
                if (i == model.headBone) { ex -= headPitch; ey -= headYaw; }
                Matrix4f m = new Matrix4f(world[Math.max(0, b.parent())])
                    .translate(b.ox() - pos[i * 3], b.oy() + pos[i * 3 + 1], b.oz() + pos[i * 3 + 2])
                    .rotateZ(BbModel.rad(ez)).rotateY(BbModel.rad(ey)).rotateX(BbModel.rad(ex))
                    .scale(scl[i * 3], scl[i * 3 + 1], scl[i * 3 + 2])
                    .translate(-b.ox(), -b.oy(), -b.oz());
                world[i] = m;
                m.get(out, i * 16);
            }
            return new Pose(loaded, out);
        }

        /** once の動きは終わってから FADE かけて消える。それ以外は 1。 */
        private static float layerWeight(BbModel.Animation a, float sinceTicks) {
            if (!a.once()) return 1.0F;
            float over = sinceTicks - a.length() * 20.0F;
            return over <= 0.0F ? 1.0F : Math.max(0.0F, 1.0F - over / FADE);
        }

        private static boolean finished(BbModel model, String key, float sinceTicks) {
            BbModel.Animation a = model.animations.get(base(key));
            return a == null || (a.once() && sinceTicks > a.length() * 20.0F + FADE);
        }

        private static float loopTime(BbModel.Animation a, float t) {
            return a.length() > 0.0F ? ((t % a.length()) + a.length()) % a.length() : 0.0F;
        }

        private static float actionTime(BbModel.Animation a, float t) {
            if (a.once() || a.hold()) return Math.min(t, a.length());
            return loopTime(a, t);
        }

        private static void apply(BbModel model, BbModel.Animation a, float t, float w, float[] rot, float[] pos, float[] scl) {
            float[] v = new float[3];
            BbModel.Track[][] tracks = a.tracks();
            for (int i = 1; i < tracks.length; i++) {
                for (int ch = 0; ch < 3; ch++) {
                    BbModel.Track tr = tracks[i][ch];
                    if (tr == null) continue;
                    BbModel.sample(tr, t, v);
                    float[] dst = ch == 0 ? rot : ch == 1 ? pos : scl;
                    for (int k = 0; k < 3; k++) dst[i * 3 + k] += (v[k] - dst[i * 3 + k]) * w;
                }
            }
        }
    }
}
