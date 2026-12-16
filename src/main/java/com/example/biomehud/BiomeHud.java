package com.example.biomehud;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.LightLayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Biome HUD: client-side weather + biome indicator with an animated chibi character. */
public class BiomeHud implements ClientModInitializer {
    public static final String ID = "biomehud";
    static final int PW = 96, PH = 48, GROUND = 36, STRIP = 20;
    static boolean openConfig = false;

    @Override
    public void onInitializeClient() {
        Cfg.load();

        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(ID, "biome_hud"),
                (g, dt) -> Renderer.render(g, false));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            State.tick(client);
            if (openConfig) {
                openConfig = false;
                client.gui.setScreen(new ConfigScreen());
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            LiteralArgumentBuilder<FabricClientCommandSource> root = LiteralArgumentBuilder.literal("biomehud");
            root.executes(c -> { openConfig = true; return 1; });
            root.then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("toggle").executes(c -> {
                Cfg.I.enabled = !Cfg.I.enabled;
                Cfg.save();
                c.getSource().sendFeedback(Component.literal("Biome HUD: " + (Cfg.I.enabled ? "ON" : "OFF")));
                return 1;
            }));
            dispatcher.register(root);
        });
    }

    // ------------------------------------------------------------------ config
    static class Cfg {
        static Cfg I = new Cfg();
        private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
        boolean enabled = true;
        int anchor = 0;          // 0..8 = 3x3 grid (row-major from top-left)
        int offsetX = 4, offsetY = 4;
        int size = 100;          // percent, 50..400 (100 = one art pixel per GUI pixel)
        boolean effects = true;  // rain/snow/particles
        boolean transitions = true;
        boolean idle = true;        // breathing / blinking
        boolean rest = true;        // random idle animations after 10 s standing still
        boolean armsSync = true;    // arms move together (also while pacing)
        boolean showText = true;

        static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("biomehud.json"); }
        static void load() {
            try {
                Path f = file();
                if (Files.exists(f)) {
                    Cfg c = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), Cfg.class);
                    if (c != null) I = c;
                }
            } catch (Exception e) { e.printStackTrace(); }
            I.size = Math.max(50, Math.min(400, I.size));
            I.anchor = Math.max(0, Math.min(8, I.anchor));
        }
        static void save() {
            try { Files.writeString(file(), GSON.toJson(I), StandardCharsets.UTF_8); }
            catch (Exception e) { e.printStackTrace(); }
        }
    }

    // ------------------------------------------------------------------ state
    enum Weather {
        CLEAR("Clear"), RAIN("Rain"), STORM("Thunderstorm"), SNOW("Snow"),
        DRY("Dry"), UNDER("Underground"), NONE("No weather");
        final String label;
        Weather(String l) { label = l; }
    }

    /** IDLE = standing (breathing, blinking). Everything else is a random rest animation. */
    enum Anim { IDLE, SIT, READ, DOZE, PACE, HUM, DANCE, STRETCH, LOOK, WAVE }

    static class State {
        // ---- idle tracking: rest animations start after 10 s without moving
        static Anim anim = Anim.IDLE, lastRest = null;
        static long animStart, idleSince = System.currentTimeMillis(), restEnd, nextRestAt;
        static boolean hasLast;
        static double lastX, lastY, lastZ;
        static final java.util.Random RNG = new java.util.Random();

        static boolean ready;
        static String curKey, pendKey;
        static int pendTicks;
        static String curBg = "plains", prevBg = "plains", curName = "", prevName = "";
        static String line2 = "";
        static Weather weather = Weather.CLEAR;
        static long transStart = -1;
        static final long TRANS_MS = 1500;

        static void trackActivity(net.minecraft.client.player.LocalPlayer player) {
            double px = player.getX(), py = player.getY(), pz = player.getZ();
            double dx = px - lastX, dy = py - lastY, dz = pz - lastZ;
            boolean moved = hasLast && (dx * dx + dy * dy + dz * dz) > 0.0004;
            lastX = px; lastY = py; lastZ = pz; hasLast = true;
            long now = System.currentTimeMillis();
            if (moved) {
                idleSince = now;
                if (anim != Anim.IDLE) { anim = Anim.IDLE; animStart = now; }
            } else if (anim == Anim.IDLE) {
                if (now - idleSince >= 10_000 && now >= nextRestAt) {
                    Anim[] opts = {Anim.SIT, Anim.READ, Anim.DOZE, Anim.PACE, Anim.HUM, Anim.DANCE, Anim.STRETCH, Anim.LOOK, Anim.WAVE};
                    Anim pick;
                    do { pick = opts[RNG.nextInt(opts.length)]; } while (pick == lastRest);
                    long dur = switch (pick) {
                        case SIT -> 12000 + RNG.nextInt(6000);
                        case READ -> 14000 + RNG.nextInt(6000);
                        case DOZE -> 10000 + RNG.nextInt(4000);
                        case PACE -> 7600 + 7600L * RNG.nextInt(2);
                        case HUM -> 8000 + RNG.nextInt(4000);
                        case DANCE -> 6000 + RNG.nextInt(3000);
                        case STRETCH -> 4000;
                        case LOOK -> 5000 + 5000L * RNG.nextInt(2);
                        default -> 4000 + RNG.nextInt(2000);
                    };
                    anim = pick; animStart = now; restEnd = now + dur;
                }
            } else if (now >= restEnd) {
                lastRest = anim; anim = Anim.IDLE; animStart = now; nextRestAt = now + 2000 + RNG.nextInt(3000);
            }
        }

        static void tick(Minecraft mc) {
            var level = mc.level;
            var player = mc.player;
            if (level == null || player == null) { ready = false; curKey = null; pendKey = null; hasLast = false; return; }
            var pos = player.blockPosition();
            trackActivity(player);

            String dim = idPath(lastId(level.dimension().toString()));
            boolean nether = dim.contains("nether"), end = dim.contains("end");
            String biomeId = lastId(level.getBiome(pos).unwrapKey().map(k -> k.toString()).orElse("minecraft:plains"));
            String path = idPath(biomeId), ns = idNs(biomeId);

            boolean under = false, deep = false;
            if (!nether && !end) {
                under = level.getBrightness(LightLayer.SKY, pos) == 0 && pos.getY() < 55;
                deep = pos.getY() < 0;
            }

            // Ask the game what actually falls here (biome + altitude), exactly like vanilla rain rendering.
            String prec = level.getBiome(pos).value().getPrecipitationAt(pos, level.getSeaLevel()).name();
            Weather w;
            if (nether || end) w = Weather.NONE;
            else if (under) w = Weather.UNDER;
            else if (!level.isRaining()) w = Weather.CLEAR;
            else if (prec.equals("NONE")) w = Weather.DRY;
            else if (prec.equals("SNOW")) w = Weather.SNOW;
            else w = level.isThundering() ? Weather.STORM : Weather.RAIN;
            weather = w;
            line2 = w == Weather.UNDER ? "Underground  Y " + pos.getY() : w.label;

            String bg = resolveBg(nether, end, under, deep, path);
            String name = displayName(ns, path);
            String key = dim + "|" + biomeId + "|" + (under ? (deep ? "D" : "U") : "S");

            if (!ready || curKey == null) {
                ready = true; curKey = key; pendKey = null;
                curBg = prevBg = bg; curName = prevName = name; transStart = -1;
                return;
            }
            if (key.equals(curKey)) { pendKey = null; return; }
            if (!key.equals(pendKey)) { pendKey = key; pendTicks = 0; return; }
            if (++pendTicks < 10) return;   // must stay ~0.5s in the new zone

            prevBg = curBg; prevName = curName;
            curBg = bg; curName = name; curKey = key; pendKey = null;
            transStart = Cfg.I.transitions ? System.currentTimeMillis() : -1;
        }

        static float progress() {
            if (transStart < 0) return 1f;
            float p = (System.currentTimeMillis() - transStart) / (float) TRANS_MS;
            if (p >= 1f) { transStart = -1; return 1f; }
            return Math.max(0f, p);
        }
    }

    // ------------------------------------------------------------------ biome helpers
    private static final Pattern ID_PAT = Pattern.compile("[a-z0-9_.\\-]+:[a-z0-9_./\\-]+");

    static String lastId(String s) {
        Matcher m = ID_PAT.matcher(s.toLowerCase());
        String last = null;
        while (m.find()) last = m.group();
        return last != null ? last : "minecraft:" + s.toLowerCase();
    }
    static String idPath(String id) { int i = id.indexOf(':'); return i >= 0 ? id.substring(i + 1) : id; }
    static String idNs(String id) { int i = id.indexOf(':'); return i >= 0 ? id.substring(0, i) : "minecraft"; }

    static String resolveBg(boolean nether, boolean end, boolean under, boolean deep, String p) {
        if (nether) {
            if (p.contains("soul_sand")) return "soul_sand";
            if (p.contains("crimson")) return "crimson";
            if (p.contains("warped")) return "warped";
            if (p.contains("basalt")) return "basalt";
            return "nether_wastes";
        }
        if (end) return "end";
        if (p.contains("void")) return "void";
        if (p.contains("lush_caves")) return "lush_caves";
        if (p.contains("dripstone")) return "dripstone";
        if (p.contains("deep_dark")) return "deep_dark";
        if (under) return deep ? "deepslate" : "cave";
        if (p.contains("mushroom")) return "mushroom";
        if (p.contains("pale_garden")) return "pale";
        if (p.contains("cherry")) return "cherry";
        if (p.contains("dappled")) return "dappled_forest";
        if (p.contains("swamp") || p.contains("mangrove")) return "swamp";
        if (p.contains("jungle") || p.contains("bamboo")) return "jungle";
        if (p.contains("desert")) return "desert";
        if (p.contains("badlands")) return "badlands";
        if (p.contains("savanna")) return "savanna";
        if (p.contains("dark_forest")) return "dark_forest";
        if (p.contains("birch")) return "birch";
        if (p.contains("frozen_river") || p.contains("frozen_ocean") || p.contains("snowy_beach")) return "snowy";
        if (p.contains("river")) return "river";
        if (p.contains("beach") || p.contains("stony_shore")) return "beach";
        if (p.contains("ocean")) return "ocean";
        if (p.contains("frozen_peaks") || p.contains("jagged_peaks")) return "peaks";
        if (p.contains("snow") || p.contains("ice_spikes") || p.contains("grove")) return "snowy";
        if (p.contains("taiga")) return "taiga";
        if (p.contains("windswept") || p.contains("stony") || p.contains("peaks")) return "mountain";
        if (p.contains("forest")) return "forest";
        return "plains";
    }

    static String displayName(String ns, String path) {
        String key = "biome." + ns + "." + path.replace('/', '.');
        String s = Component.translatable(key).getString();
        if (!s.equals(key)) return s;
        StringBuilder sb = new StringBuilder();
        for (String w : path.replace('/', ' ').replace('_', ' ').split(" ")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ renderer
    static class Renderer {
        static final Identifier SKIN = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin.png");
        static final Identifier SKIN_BLINK = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_blink.png");
        static final Identifier SKIN_F = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_flip.png");
        static final Identifier SKIN_HALF = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_half.png");
        static final Identifier SKIN_HALF_F = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_half_flip.png");
        static final Identifier LIMBS = Identifier.fromNamespaceAndPath(ID, "textures/gui/limbs.png");
        static final Identifier SKIN_BLINK_F = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_blink_flip.png");
        static final Map<String, Identifier> TEX = new HashMap<>();
        static final int OUTLINE = 0xFF1A1210;

        static float F = 1f;      // art pixel -> GUI pixel factor
        static int OX, OY;        // panel origin in GUI pixels

        static Identifier bgTex(String name) {
            return TEX.computeIfAbsent(name, n -> Identifier.fromNamespaceAndPath(ID, "textures/gui/bg/" + n + ".png"));
        }

        static int hash(int n) {
            n = (n ^ 61) ^ (n >>> 16); n *= 9; n ^= n >>> 4; n *= 0x27d4eb2d; n ^= n >>> 15;
            return n & 0x7fffffff;
        }

        static int rx(float v) { return Math.round(v * F); }

        /** Fill a rectangle given in art pixels. */
        static void rect(GuiGraphicsExtractor g, float x, float y, float w, float h, int color) {
            g.fill(OX + rx(x), OY + rx(y), OX + rx(x + w), OY + rx(y + h), color);
        }

        /** Blit a texture region to a rectangle given in art pixels. */
        static void blit(GuiGraphicsExtractor g, Identifier tex, int x, int y, int w, int h,
                         int u, int v, int rw, int rh, int tw, int th) {
            int x0 = rx(x), y0 = rx(y);
            g.blit(RenderPipelines.GUI_TEXTURED, tex, OX + x0, OY + y0, u, v,
                    Math.max(1, rx(x + w) - x0), Math.max(1, rx(y + h) - y0), rw, rh, tw, th);
        }

        static int[] position(int bw, int bh) {
            Minecraft mc = Minecraft.getInstance();
            int sw = mc.getWindow().getGuiScaledWidth(), sh = mc.getWindow().getGuiScaledHeight();
            Cfg c = Cfg.I;
            int col = c.anchor % 3, row = c.anchor / 3;
            int x = col == 0 ? c.offsetX : col == 1 ? (sw - bw) / 2 + c.offsetX : sw - bw - c.offsetX;
            int y = row == 0 ? c.offsetY : row == 1 ? (sh - bh) / 2 + c.offsetY : sh - bh - c.offsetY;
            return new int[]{x, y};
        }

        static void render(GuiGraphicsExtractor g, boolean preview) {
            Cfg c = Cfg.I;
            if (!preview && (!c.enabled || !State.ready)) return;
            Minecraft mc = Minecraft.getInstance();
            F = c.size / 100f;
            int pw = rx(PW), ph = rx(PH);
            float p = State.progress();
            boolean trans = p < 1f;

            String name = p < 0.5f ? State.prevName : State.curName;
            if (preview && name.isEmpty()) name = "Preview";
            int strip = c.showText ? STRIP : 0;
            int textW = c.showText ? Math.max(mc.font.width(name) + 8, mc.font.width(State.line2) + 21) : 0;
            int bw = Math.max(pw, textW), bh = ph + strip;
            int[] pos = position(bw, bh);
            OX = pos[0]; OY = pos[1];
            double t = (System.currentTimeMillis() % 100000000L) / 1000.0;

            // 1) background (pixel dissolve during biome transition)
            if (!trans) {
                blit(g, bgTex(State.curBg), 0, 0, PW, PH, 0, 0, PW, PH, PW, PH);
            } else {
                for (int cy = 0; cy < 6; cy++) {
                    for (int cx = 0; cx < 12; cx++) {
                        float thr = (cx / 11f) * 0.55f + ((hash(cx * 31 + cy * 7) % 1000) / 1000f) * 0.35f;
                        String n = p >= thr ? State.curBg : State.prevBg;
                        blit(g, bgTex(n), cx * 8, cy * 8, 8, 8, cx * 8, cy * 8, 8, 8, PW, PH);
                    }
                }
            }

            // 2) chibi character: idle / rest animation, or hop + cheer while the biome changes
            boolean forced = ConfigScreen.forced >= 0;
            Anim an = animation(c);
            long now = System.currentTimeMillis();
            double at = (now - (forced ? ConfigScreen.forcedStart : State.animStart)) / 1000.0;
            double left = forced ? 1e9 : (State.restEnd - now) / 1000.0;
            Pose po;
            if (trans) {
                an = Anim.IDLE;
                po = pose(an, t, at, left, c.armsSync);
                po.bodyDy = -(int) (Math.abs(Math.sin(p * Math.PI * 2)) * 4);
                if (p > 0.1f && p < 0.9f) { po.armL = po.armR = -4 + ((now / 140) % 2 == 0 ? 0 : 1); po.armSpread = 3; }
            } else {
                po = pose(an, t, at, left, c.armsSync);
            }
            if (!c.idle && an == Anim.IDLE && !trans) { po.headDy = 0; po.headDx = 0; po.armL = po.armR = 0; po.eyes = 0; }
            drawChar(g, an, po, t, at);

            // 3) weather + ambient effects
            if (c.effects) effects(g, t);

            // 4) frame + text strip
            g.outline(OX, OY, pw, ph, 0xFF111111);
            if (c.showText) {
                int sy = OY + ph;
                g.fill(OX, sy, OX + bw, sy + strip, 0xDD161616);
                g.outline(OX, sy, bw, strip, 0xFF111111);
                g.text(mc.font, trim(mc, name, bw - 8), OX + 4, sy + 2, 0xFFFFFFFF, true);
                icon(g, OX + 4, sy + 11, State.weather);
                g.text(mc.font, trim(mc, State.line2, bw - 20), OX + 15, sy + 11, 0xFFDDDDDD, true);
            }
        }

        static String trim(Minecraft mc, String s, int max) {
            if (mc.font.width(s) <= max) return s;
            while (s.length() > 1 && mc.font.width(s + "...") > max) s = s.substring(0, s.length() - 1);
            return s + "...";
        }

        // ================================================================ animation rig
        static class Pose {
            int x, bodyDy, legRows = 5, legL, legR, spread, armL, armR, armSpread, armLx, armRx, headDx, headDy, tap;
            int eyes;                       // 0 open, 1 half closed, 2 closed
            boolean flip, headFlip, front, sit;
        }

        static Anim animation(Cfg c) {
            if (ConfigScreen.forced >= 0) return Anim.values()[ConfigScreen.forced];
            return c.rest ? State.anim : Anim.IDLE;
        }

        static int blinkFrame() {
            long m = System.currentTimeMillis() % 3600;
            return m < 60 ? 1 : m < 120 ? 2 : m < 180 ? 1 : 0;
        }

        /** Standing -> crouch -> settle -> sitting (and back). Returns true while in the crouch frame. */
        static boolean sitDown(Pose p, double at, double left) {
            if (at < 0.2 || left < 0.2) {
                p.legRows = 3; p.headDy = 1; p.armL = p.armR = 1;
                return true;
            }
            p.sit = true;
            if (at < 0.4 || left < 0.4) p.bodyDy = -2;
            return false;
        }

        static void walk(Pose p, double t, boolean sync) {
            int k = (int) (t / 0.12) % 8;
            int[] lift = {0, 1, 2, 2, 1, 0, 0, 0};
            p.legL = lift[k];
            p.legR = lift[(k + 4) % 8];
            p.bodyDy = (k == 1 || k == 5) ? -1 : 0;
            int sw = k % 4 < 2 ? 0 : 1;
            if (sync) p.armL = p.armR = sw; else { p.armL = sw == 0 ? -1 : 1; p.armR = -p.armL; }
        }

        static Pose pose(Anim a, double t, double at, double left, boolean sync) {
            Pose p = new Pose();
            // standing base: 4-phase breathing (head first, arms follow), 3-frame blink, occasional head tilt
            int ph = (int) (t / 0.8) % 4;
            p.headDy = ph >= 2 ? 1 : 0;
            p.armL = p.armR = ph == 3 ? 1 : 0;
            p.eyes = blinkFrame();
            double tilt = t % 9.0;
            if (tilt > 6.0 && tilt < 7.2) p.headDx = 1;

            switch (a) {
                case IDLE -> { }
                case SIT -> {
                    if (!sitDown(p, at, left)) {
                        p.armL = p.armR = 1;
                        p.tap = (at % 6.0 < 2.0 && (int) (at / 0.25) % 2 == 0) ? 1 : 0;      // tapping the foot
                        double g = at % 8.0;
                        p.headDx = 0; p.headDy = at % 5.0 < 0.35 ? 1 : 0;                      // small sigh
                        if (g > 5.0 && g < 5.4) p.front = true;                                // glances at the viewer
                    }
                }
                case READ -> {
                    if (!sitDown(p, at, left)) {
                        p.armL = p.armR = -2; p.armSpread = -1; p.headDy = 1; p.headDx = 0;
                        if (p.eyes == 0) p.eyes = 1;                                           // eyes lowered to the page
                        double g = at % 10.0;
                        if (g > 8.0 && g < 8.8) { p.front = true; p.headDy = 0; p.eyes = 0; }   // looks up now and then
                    }
                }
                case DOZE -> {
                    if (!sitDown(p, at, left)) {
                        p.armL = p.armR = 1; p.eyes = 2; p.headDx = 0;
                        p.headDy = 1 + (int) (Math.sin(at * 0.9) * 0.5 + 0.5 + 0.4);
                        double w = at % 7.0;
                        if (w > 5.8 && w < 6.2) { p.headDy = 0; p.eyes = 1; }                  // nods awake
                    }
                }
                case PACE -> {
                    double u = at % 7.6;
                    boolean walking = true;
                    if (u < 3.0) p.x = (int) (u / 3.0 * 24);
                    else if (u < 3.8) { p.x = 24; walking = false; p.front = u > 3.2 && u < 3.6; p.flip = u >= 3.6; }
                    else if (u < 6.8) { p.x = 24 - (int) ((u - 3.8) / 3.0 * 24); p.flip = true; }
                    else { p.x = 0; walking = false; p.front = u > 7.0 && u < 7.4; p.flip = u < 7.0; }
                    if (walking) walk(p, t, sync);
                }
                case HUM -> {
                    int[] sway = {0, 1, 0, -1};
                    p.headDx = sway[(int) (t / 0.45) % 4];
                    p.eyes = (int) (t / 1.5) % 3 == 2 ? 0 : 2;
                    p.legL = (int) (t / 0.225) % 2 == 0 ? 1 : 0;                              // foot tapping to the tune
                    p.armL = p.armR = (int) (t / 0.45) % 2 == 0 ? 0 : 1;
                }
                case DANCE -> {
                    int beat = (int) (t / 0.4);
                    boolean up = beat % 2 == 0;
                    p.bodyDy = up ? 0 : -1;
                    p.armL = p.armR = up ? -5 : 0; p.armSpread = up ? 4 : 0;
                    p.legL = up ? 1 : 0; p.legR = up ? 0 : 1;
                    p.headDx = up ? 1 : -1; p.eyes = 0;
                }
                case STRETCH -> {
                    double u = at % 4.0;
                    if (u < 0.4) p.armL = p.armR = -3;
                    else if (u < 0.8) { p.armL = p.armR = -6; p.armSpread = 3; }
                    else if (u < 2.2) { p.armL = p.armR = -7; p.armSpread = 4; p.bodyDy = -1; p.eyes = 2; p.headDy = 0; }   // yawn
                    else if (u < 2.8) { p.armL = p.armR = -3; }
                    else if (u < 3.4) { p.armL = p.armR = -1; }
                }
                case LOOK -> {
                    double u = at % 5.0;
                    if (u < 0.8) { }
                    else if (u < 1.1) p.front = true;
                    else if (u < 2.3) p.headFlip = true;
                    else if (u < 2.6) p.front = true;
                    else if (u < 3.6) { }
                    else if (u < 3.9) p.front = true;
                    else if (u < 4.7) p.headFlip = true;
                    else p.front = true;
                }
                case WAVE -> {
                    int w = (int) (t / 0.18) % 2 == 0 ? 1 : -1;
                    p.armL = p.armR = -6; p.armSpread = 4;
                    p.armRx = w; p.armLx = -w;                       // mirrored, so both hands wave together
                    p.bodyDy = (int) (t / 0.36) % 2 == 0 ? 0 : -1;
                    p.eyes = 0;
                }
            }
            return p;
        }

        static int AX2;   // mirror axis * 2 (the character mirrors around its torso centre)

        static int mxl(int x, int w, boolean f) { return f ? AX2 - x - w : x; }

        static void part(GuiGraphicsExtractor g, int u, int v, int w, int h, int x, int y, int dw, int dh,
                         boolean f, Identifier tex) {
            Identifier t = tex != null ? tex : (f ? SKIN_F : SKIN);
            blit(g, t, mxl(x, dw, f), y, dw, dh, f ? 64 - u - w : u, v, w, h, 64, 64);
        }

        static Identifier face(int eyes, boolean f) {
            return switch (eyes) {
                case 1 -> f ? SKIN_HALF_F : SKIN_HALF;
                case 2 -> f ? SKIN_BLINK_F : SKIN_BLINK;
                default -> null;
            };
        }

        static void obox(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean f) {
            rect(g, mxl(x, w, f) - 1, y - 1, w + 2, h + 2, OUTLINE);
        }

        static void shade(GuiGraphicsExtractor g, int x, int y, int w, int h, int color, boolean f) {
            rect(g, mxl(x, w, f), y, w, h, color);
        }

        /** Outlined props: all outlines first, then all fills, so adjacent rects share one outline. */
        static void prop(GuiGraphicsExtractor g, int[]... r) {
            for (int[] q : r) rect(g, q[0] - 1, q[1] - 1, q[2] + 2, q[3] + 2, OUTLINE);
            for (int[] q : r) rect(g, q[0], q[1], q[2], q[3], q[4]);
        }

        static void drawChar(GuiGraphicsExtractor g, Anim a, Pose p, double t, double at) {
            int tx = 20 + p.x, gy = GROUND + p.bodyDy;
            AX2 = 2 * tx + 11;
            boolean f = p.flip;
            int ty;
            rect(g, tx - 6, GROUND, 22, 1, 0x55000000);              // ground shadow (stays on the floor)

            if (p.sit) {
                ty = gy - 11;
                // torso first, then the legs stretched out in front of it
                obox(g, tx, ty, 11, 9, f);
                part(g, 16, 20, 3, 9, tx, ty, 3, 9, f, null); part(g, 20, 20, 8, 9, tx + 3, ty, 8, 9, f, null);
                part(g, 16, 36, 3, 9, tx, ty, 3, 9, f, null); part(g, 20, 36, 8, 9, tx + 3, ty, 8, 9, f, null);
                shade(g, tx, ty, 3, 9, 0x46000000, f);
                shade(g, tx + 3, ty, 8, 2, 0x3C000000, f);
                int[][] sl = {{tx + 12, gy - 7, 2, 3, 0}, {tx + 9, gy - 4, 0, 1, p.tap}};   // far leg, near leg
                for (int[] l : sl) {
                    rect(g, l[0] - 1, l[1] - 1, 11, 6, OUTLINE);
                    rect(g, l[0] + 9, l[1] - 1 - l[4], 5, 6, OUTLINE);
                }
                for (int[] l : sl) {
                    for (int k = 2; k <= 3; k++) {
                        int ix = l[k] * 12;
                        blit(g, LIMBS, l[0], l[1], 9, 4, ix, 0, 9, 4, 64, 16);                  // thigh + shin
                        blit(g, LIMBS, l[0] + 9, l[1] - l[4], 3, 4, ix + 9, 0, 3, 4, 64, 16);   // foot (can tap)
                    }
                }
            } else {
                int ly = gy - p.legRows;
                ty = ly - 9;
                int[][] legs = {{tx + 1 - p.spread, 4, 20, 4, 36, p.legR}, {tx + 6 + p.spread, 20, 52, 4, 52, p.legL}};
                for (int[] l : legs) {
                    int rows = Math.max(1, p.legRows - l[5]), v0 = 12 - rows;
                    obox(g, l[0], ly, 4, rows, f);
                    part(g, l[1], l[2] + v0, 4, rows, l[0], ly, 4, rows, f, null);
                    part(g, l[3], l[4] + v0, 4, rows, l[0], ly, 4, rows, f, null);
                }
                obox(g, tx, ty, 11, 9, f);
                part(g, 16, 20, 3, 9, tx, ty, 3, 9, f, null); part(g, 20, 20, 8, 9, tx + 3, ty, 8, 9, f, null);
                part(g, 16, 36, 3, 9, tx, ty, 3, 9, f, null); part(g, 20, 36, 8, 9, tx + 3, ty, 8, 9, f, null);
                shade(g, tx, ty, 3, 9, 0x46000000, f);
                shade(g, tx + 3, ty, 8, 2, 0x3C000000, f);
            }

            // ---- arms: identical size, mirrored outside the torso
            int[][] arms = {{tx - 3 - p.armSpread + p.armRx, 44, 23, 44, 39, p.armR}, {tx + 11 + p.armSpread + p.armLx, 36, 55, 52, 55, p.armL}};
            for (int[] r : arms) {
                obox(g, r[0], ty + r[5], 3, 9, f);
                part(g, r[1], r[2], 3, 9, r[0], ty + r[5], 3, 9, f, null);
                part(g, r[3], r[4], 3, 9, r[0], ty + r[5], 3, 9, f, null);
            }

            // ---- head: 3/4 view (side strip + front) or straight to the viewer, plus the hat layer
            boolean hf = f ^ p.headFlip;
            int hy = ty - 16 + p.headDy, hx = tx - 1 + p.headDx, sx = hx - 4;
            Identifier ft = face(p.eyes, hf);
            if (p.front) {
                obox(g, hx, hy, 16, 16, hf);
                part(g, 8, 8, 8, 8, hx, hy, 16, 16, hf, ft);
                part(g, 40, 8, 8, 8, hx, hy, 16, 16, hf, null);
            } else {
                obox(g, sx, hy, 20, 16, hf);
                part(g, 0, 8, 8, 8, sx, hy, 4, 16, hf, null);
                part(g, 8, 8, 8, 8, hx, hy, 16, 16, hf, ft);
                part(g, 32, 8, 8, 8, sx, hy, 4, 16, hf, null);
                part(g, 40, 8, 8, 8, hx, hy, 16, 16, hf, null);
                shade(g, sx, hy, 4, 16, 0x46000000, hf);
            }

            // ---- props
            switch (a) {
                case READ -> {
                    int turn = at % 3.2 < 0.1 ? 1 : at % 3.2 < 0.25 ? 2 : 0;
                    prop(g, new int[]{tx + 1, ty + 3, 11, 7, 0xFF603C22});
                    rect(g, tx + 2, ty + 4, 4, 5, 0xFFF6ECCE); rect(g, tx + 7, ty + 4, 4, 5, 0xFFF6ECCE);
                    rect(g, tx + 6, ty + 4, 1, 5, 0xFF967850);
                    for (int yy = 5; yy <= 7; yy += 2) { rect(g, tx + 3, ty + yy, 2, 1, 0xFFAAA082); rect(g, tx + 8, ty + yy, 2, 1, 0xFFAAA082); }
                    if (turn == 1) { rect(g, tx + 6, ty + 3, 1, 6, 0xFFFFFAE6); rect(g, tx + 7, ty + 3, 1, 1, 0xFFFFFAE6); }
                    if (turn == 2) { rect(g, tx + 4, ty + 3, 3, 6, 0xFFFFFAE6); rect(g, tx + 4, ty + 3, 3, 1, 0xFFD2C8AA); }
                }
                case HUM, DANCE -> {
                    int[] cols = {0xFFFFD65A, 0xFFFF96C8, 0xFF8CDCFF};
                    for (int i = 0; i < 3; i++) {
                        int nx = (int) (tx + 17 + i * 4 + Math.sin(t * 2 + i) * 1.5);
                        int ny = (int) (gy - 24 - ((t * 7 + i * 5) % 16));
                        rect(g, nx, ny + 4, 2, 2, OUTLINE); rect(g, nx + 1, ny, 1, 5, OUTLINE); rect(g, nx + 2, ny, 2, 1, OUTLINE);
                        if (i == 1) rect(g, nx + 2, ny + 1, 2, 1, OUTLINE);
                        rect(g, nx, ny + 4, 2, 2, cols[i]); rect(g, nx + 1, ny, 1, 5, cols[i]); rect(g, nx + 2, ny, 2, 1, cols[i]);
                        if (i == 1) rect(g, nx + 2, ny + 1, 2, 1, cols[i]);
                    }
                }
                case DOZE -> {
                    int zy = ty - 2 - (int) (t * 3) % 4;
                    for (int i = 0; i < 3; i++) {
                        int sz = 1 + i, xx = tx + 17 + i * 4, yy = zy - i * 5;
                        rect(g, xx, yy, sz + 2, 1, 0xFFFFFFFF); rect(g, xx, yy + sz + 1, sz + 2, 1, 0xFFFFFFFF);
                        for (int j = 0; j < sz; j++) rect(g, xx + sz + 1 - j, yy + 1 + j, 1, 1, 0xFFFFFFFF);
                    }
                }
                default -> { }
            }
        }

        // ---------------------------------------------------------------- effects (art-pixel coordinates)
        static void effects(GuiGraphicsExtractor g, double t) {
            Weather w = State.weather;
            long ms = System.currentTimeMillis();
            if (w == Weather.RAIN || w == Weather.STORM) {
                boolean storm = w == Weather.STORM;
                rect(g, 0, 0, PW, GROUND, storm ? 0x44000000 : 0x28000000);
                rain(g, t, storm ? 64 : 34, storm ? 0xB08FB4FF : 0x909BC4FF);
                if (storm) {
                    long ph = ms % 6500;
                    if (ph < 90) rect(g, 0, 0, PW, PH, 0x77FFFFFF);
                    else if (ph > 190 && ph < 260) rect(g, 0, 0, PW, PH, 0x44FFFFFF);
                }
            } else if (w == Weather.SNOW) {
                rect(g, 0, 0, PW, GROUND, 0x18FFFFFF);
                snow(g, t, 44);
            }
            switch (State.curBg) {
                case "nether_wastes" -> rise(g, t, 16, 0xFFFFA030, 12, 28);
                case "crimson" -> rise(g, t, 16, 0xFFFF7A5A, 10, 24);
                case "soul_sand" -> rise(g, t, 16, 0xFF5FEFFF, 8, 20);
                case "warped" -> rise(g, t, 16, 0xFF7FFFD4, 8, 20);
                case "basalt" -> fall(g, t, 20, 0xAAAAAAAA, 8, 18);
                case "lush_caves" -> rise(g, t, 10, 0xFFD7FF6A, 4, 10);
                case "cherry" -> fall(g, t, 16, 0xFFFFCDE4, 6, 14);
                case "dappled_forest" -> fall(g, t, 14, 0xFFE0802A, 6, 14);
                case "end" -> twinkle(g, ms, 24, 0xFFD8B8FF);
                case "deep_dark" -> twinkle(g, ms, 10, 0xFF38E8F8);
                case "void" -> twinkle(g, ms, 18, 0xFF9A8AD8);
                default -> { }
            }
        }

        static void rain(GuiGraphicsExtractor g, double t, int n, int color) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 7919 + 13);
                int px = h % PW;
                double sp = 70 + (h >> 8) % 50;
                int py = (int) (((h >> 12) % GROUND + t * sp) % GROUND);
                rect(g, px, py, 1, 3, color);
            }
        }

        static void snow(GuiGraphicsExtractor g, double t, int n) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 104729 + 7);
                double sp = 10 + (h >> 8) % 14;
                int py = (int) (((h >> 12) % GROUND + t * sp) % GROUND);
                int px = ((h % PW) + (int) Math.round(Math.sin(t * 1.4 + i) * 2) + PW) % PW;
                rect(g, px, py, 1, 1, 0xDDFFFFFF);
            }
        }

        static void rise(GuiGraphicsExtractor g, double t, int n, int color, int spMin, int spMax) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 15485863 + 3);
                double sp = spMin + (h >> 8) % (spMax - spMin + 1);
                int py = PH - (int) (((h >> 12) % PH + t * sp) % PH);
                int px = ((h % PW) + (int) Math.round(Math.sin(t + i) * 2) + PW) % PW;
                rect(g, px, py, 1, 1, color);
            }
        }

        static void fall(GuiGraphicsExtractor g, double t, int n, int color, int spMin, int spMax) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 32452843 + 5);
                double sp = spMin + (h >> 8) % (spMax - spMin + 1);
                int py = (int) (((h >> 12) % GROUND + t * sp) % GROUND);
                int px = ((h % PW) + (int) Math.round(Math.sin(t * 0.8 + i) * 3) + PW) % PW;
                rect(g, px, py, 1, 1, color);
            }
        }

        static void twinkle(GuiGraphicsExtractor g, long ms, int n, int color) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 49979687 + 11);
                if (((ms / 400 + h) % 4) == 0) continue;
                rect(g, h % PW, (h >> 10) % GROUND, 1, 1, color);
            }
        }

        // ---------------------------------------------------------------- 8x8 weather icons
        static void icon(GuiGraphicsExtractor g, int x, int y, Weather w) {
            switch (w) {
                case CLEAR -> {
                    g.fill(x + 2, y + 2, x + 6, y + 6, 0xFFFFD84A);
                    g.fill(x + 3, y, x + 5, y + 1, 0xFFFFD84A); g.fill(x + 3, y + 7, x + 5, y + 8, 0xFFFFD84A);
                    g.fill(x, y + 3, x + 1, y + 5, 0xFFFFD84A); g.fill(x + 7, y + 3, x + 8, y + 5, 0xFFFFD84A);
                }
                case DRY -> {
                    g.fill(x + 2, y + 2, x + 6, y + 6, 0xFFFF9A3A);
                    g.fill(x + 3, y, x + 5, y + 1, 0xFFFF9A3A); g.fill(x + 3, y + 7, x + 5, y + 8, 0xFFFF9A3A);
                    g.fill(x, y + 3, x + 1, y + 5, 0xFFFF9A3A); g.fill(x + 7, y + 3, x + 8, y + 5, 0xFFFF9A3A);
                }
                case RAIN -> {
                    g.fill(x + 1, y + 1, x + 7, y + 4, 0xFFC8D0D8);
                    g.fill(x + 2, y + 5, x + 3, y + 7, 0xFF5AA0FF); g.fill(x + 4, y + 6, x + 5, y + 8, 0xFF5AA0FF);
                    g.fill(x + 6, y + 5, x + 7, y + 7, 0xFF5AA0FF);
                }
                case STORM -> {
                    g.fill(x + 1, y + 1, x + 7, y + 4, 0xFF8A929C);
                    g.fill(x + 4, y + 4, x + 6, y + 5, 0xFFFFE040); g.fill(x + 3, y + 5, x + 5, y + 6, 0xFFFFE040);
                    g.fill(x + 4, y + 6, x + 5, y + 8, 0xFFFFE040);
                }
                case SNOW -> {
                    g.fill(x + 3, y, x + 5, y + 8, 0xFFFFFFFF); g.fill(x, y + 3, x + 8, y + 5, 0xFFFFFFFF);
                    g.fill(x + 1, y + 1, x + 2, y + 2, 0xFFDDEEFF); g.fill(x + 6, y + 1, x + 7, y + 2, 0xFFDDEEFF);
                    g.fill(x + 1, y + 6, x + 2, y + 7, 0xFFDDEEFF); g.fill(x + 6, y + 6, x + 7, y + 7, 0xFFDDEEFF);
                }
                case UNDER -> {
                    g.fill(x + 1, y + 1, x + 7, y + 7, 0xFF7A7A7A);
                    g.fill(x + 2, y + 2, x + 4, y + 4, 0xFF5A5A5A); g.fill(x + 4, y + 4, x + 6, y + 6, 0xFF9A9A9A);
                }
                default -> g.fill(x + 1, y + 3, x + 7, y + 5, 0xFF888888);
            }
        }
    }

    // ------------------------------------------------------------------ config screen
    static class ConfigScreen extends Screen {
        static final String[] ANCHORS = {"Top-left", "Top-center", "Top-right", "Middle-left", "Center",
                "Middle-right", "Bottom-left", "Bottom-center", "Bottom-right"};
        /** Index into Anim.values() of the animation being previewed, or -1 for the real one. */
        static int forced = -1;
        static long forcedStart;

        ConfigScreen() { super(Component.literal("Biome HUD")); }

        private void btn(int x, int y, int w, String label, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                action.run();
                Cfg.save();
                rebuildWidgets();
            }).bounds(x, y, w, 20).build());
        }

        /** [-big][-small] label [+small][+big] */
        private void stepper(int x, int y, int w, String label, int small, int big, java.util.function.IntConsumer apply) {
            btn(x, y, 24, "-" + big, () -> apply.accept(-big));
            btn(x + 24, y, 24, "-" + small, () -> apply.accept(-small));
            Button l = Button.builder(Component.literal(label), b -> { }).bounds(x + 48, y, w - 96, 20).build();
            l.active = false;
            addRenderableWidget(l);
            btn(x + w - 48, y, 24, "+" + small, () -> apply.accept(small));
            btn(x + w - 24, y, 24, "+" + big, () -> apply.accept(big));
        }

        private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

        @Override
        protected void init() {
            Cfg c = Cfg.I;
            int cw = 150, gap = 6, row = 22;
            int lx = this.width / 2 - cw - gap / 2, rx = this.width / 2 + gap / 2;
            int y = Math.max(24, this.height / 2 - 80);

            // left column: layout
            btn(lx, y, cw, "HUD: " + onOff(c.enabled), () -> c.enabled = !c.enabled);
            btn(lx, y + row, cw, "Position: " + ANCHORS[c.anchor], () -> c.anchor = (c.anchor + 1) % 9);
            stepper(lx, y + row * 2, cw, "X: " + c.offsetX, 1, 10, d -> c.offsetX += d);
            stepper(lx, y + row * 3, cw, "Y: " + c.offsetY, 1, 10, d -> c.offsetY += d);
            stepper(lx, y + row * 4, cw, "Size: " + c.size + "%", 5, 25, d -> c.size = Math.max(50, Math.min(400, c.size + d)));
            btn(lx, y + row * 5, cw, "Text: " + onOff(c.showText), () -> c.showText = !c.showText);

            // right column: effects + animation
            btn(rx, y, cw, "Weather fx: " + onOff(c.effects), () -> c.effects = !c.effects);
            btn(rx, y + row, cw, "Biome transition: " + onOff(c.transitions), () -> c.transitions = !c.transitions);
            btn(rx, y + row * 2, cw, "Breathing/blink: " + onOff(c.idle), () -> c.idle = !c.idle);
            btn(rx, y + row * 3, cw, "Idle animations: " + onOff(c.rest), () -> c.rest = !c.rest);
            btn(rx, y + row * 4, cw, "Pacing arms: " + (c.armsSync ? "In sync" : "Alternate"), () -> c.armsSync = !c.armsSync);

            // bottom row
            String pv = forced < 0 ? "Auto" : Anim.values()[forced].name().toLowerCase();
            btn(lx, y + row * 6 + 4, cw, "Preview: " + pv, () -> {
                forced = forced + 1 >= Anim.values().length ? -1 : forced + 1;
                forcedStart = System.currentTimeMillis();
            });
            btn(rx, y + row * 6 + 4, 72, "Reset", () -> Cfg.I = new Cfg());
            addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                    .bounds(rx + 78, y + row * 6 + 4, 72, 20).build());
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            super.extractRenderState(graphics, mouseX, mouseY, delta);
            Renderer.render(graphics, true);   // live preview at the configured position
            String title = "Biome HUD settings (live preview at its real position)";
            graphics.text(this.font, title, (this.width - this.font.width(title)) / 2, 8, 0xFFFFFFFF, true);
        }

        @Override
        public void onClose() {
            forced = -1;
            Cfg.save();
            Minecraft.getInstance().gui.setScreen(null);
        }
    }
}
