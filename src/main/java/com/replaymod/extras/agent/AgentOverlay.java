package com.replaymod.extras.agent;

import com.replaymod.core.ReplayMod;
import com.replaymod.extras.Extra;
import com.replaymod.replay.ReplayHandler;
import com.replaymod.replay.ReplayModReplay;
import com.replaymod.replay.camera.CameraEntity;
import com.replaymod.replay.events.ReplayCloseEvent;
import com.replaymod.replay.events.ReplayOpenEvent;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.nio.IntBuffer;
import java.util.List;

/**
 * Shows what an AgentBridge agent is doing while its replay plays, from the replay's agentbridge.json timeline:
 * <ul>
 * <li>a goal panel in the top right (its goal, what it's doing now, its worker's order), like the potion effect list;</li>
 * <li>toasts that slide in, like advancements in later versions: quest complete, new goal, work order, death;</li>
 * <li>a caption at the bottom with its latest thought or what it said;</li>
 * <li>a marker on the block its current action is aimed at;</li>
 * <li>camera modes: free (ReplayMod's own), follow (behind the agent) and orbit (circling it).</li>
 * </ul>
 * Keys: G toggles the overlay (panel, toasts, captions, markers), F cycles the camera mode, U toggles captions.
 * Everything is looked up by replay time and is drawn into rendered videos too (see {@link #drawForVideo}).
 */
public class AgentOverlay implements Extra {

    public enum Camera { FREE, FOLLOW, ORBIT }

    private static AgentOverlay instance;

    private ReplayModReplay module;
    private Minecraft mc;
    private final RenderItem items = new RenderItem();
    private AgentTimeline timeline;
    private boolean overlay = true, captions = true;
    private Camera camera = Camera.FREE;
    // follow camera smoothing, in replay time so a rendered video comes out the same every time
    private double camX, camY, camZ, camYaw;
    private int camTime = -1;

    private static final int TOAST_MS = 5000;
    private static final int CAPTION_MS = 8000;

    @Override
    public void register(ReplayMod mod) {
        instance = this;
        this.module = ReplayModReplay.instance;
        this.mc = mod.getMinecraft();
        // key names for the Controls screen (the lang files are a shared submodule)
        cpw.mods.fml.common.registry.LanguageRegistry lr = cpw.mods.fml.common.registry.LanguageRegistry.instance();
        lr.addStringLocalization("replaymod.input.agentoverlay", "en_US", "Toggle Agent Overlay");
        lr.addStringLocalization("replaymod.input.agentcamera", "en_US", "Agent Camera: Free / Follow / Orbit");
        lr.addStringLocalization("replaymod.input.agentcaptions", "en_US", "Toggle Agent Captions");
        mod.getKeyBindingRegistry().registerKeyBinding("replaymod.input.agentoverlay", Keyboard.KEY_G,
                () -> overlay = !overlay);
        mod.getKeyBindingRegistry().registerKeyBinding("replaymod.input.agentcamera", Keyboard.KEY_F, () -> {
            camera = Camera.values()[(camera.ordinal() + 1) % Camera.values().length];
            camTime = -1;
            if (mc.ingameGUI != null) {
                mc.ingameGUI.getChatGUI().printChatMessage(new net.minecraft.util.ChatComponentText("\u00a77Agent camera: " + camera.name().toLowerCase()));
            }
        });
        mod.getKeyBindingRegistry().registerKeyBinding("replaymod.input.agentcaptions", Keyboard.KEY_U,
                () -> captions = !captions);
        FMLCommonHandler.instance().bus().register(this);
        MinecraftForge.EVENT_BUS.register(this);
    }

    /** Set the camera mode (e.g. from a launcher's request). */
    public static void setCamera(Camera mode) {
        if (instance != null) {
            instance.camera = mode;
            instance.camTime = -1;
        }
    }

    public static Camera camera() {
        return instance == null ? Camera.FREE : instance.camera;
    }

    @SubscribeEvent
    public void replayOpened(ReplayOpenEvent.Post event) {
        timeline = AgentTimeline.load(event.getReplayHandler().getReplayFile());
        camera = Camera.FREE;
        camTime = -1;
    }

    @SubscribeEvent
    public void replayClosed(ReplayCloseEvent.Post event) {
        timeline = null;
    }

    private ReplayHandler handler() {
        return module == null ? null : module.getReplayHandler();
    }

    private int now() {
        ReplayHandler h = handler();
        return h == null ? 0 : h.getReplaySender().currentTimeStamp();
    }

    /** The recorded agent's body in the replay world. */
    private EntityPlayer agent() {
        if (mc.theWorld == null) return null;
        EntityPlayer first = null;
        for (Object o : mc.theWorld.playerEntities) {
            EntityPlayer p = (EntityPlayer) o;
            if (p instanceof CameraEntity) continue;
            if (timeline != null && timeline.agent != null && timeline.agent.equalsIgnoreCase(p.getCommandSenderName())) {
                return p;
            }
            if (first == null) first = p;
        }
        return first;
    }

    // ---- camera ---------------------------------------------------------------------------------------------------

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || camera == Camera.FREE) return;
        ReplayHandler h = handler();
        EntityPlayer target = agent();
        if (h == null || target == null || h.getCameraEntity() == null) return;
        float pt = event.renderTickTime;
        double tx = target.prevPosX + (target.posX - target.prevPosX) * pt;
        double ty = target.boundingBox.minY + (target.posY - target.prevPosY) * (pt - 1);
        double tz = target.prevPosZ + (target.posZ - target.prevPosZ) * pt;
        int t = now();
        double x, y, z;
        if (camera == Camera.ORBIT) {
            double a = Math.toRadians(t / 1000.0 * 9); // a full turn every 40 s of replay
            x = tx + Math.sin(a) * 7;
            z = tz - Math.cos(a) * 7;
            y = ty + 3.2;
        } else { // follow: behind and above, easing after the agent's heading so turns don't whip the camera round
            double yaw = target.rotationYawHead;
            double dt = camTime < 0 ? 1 : Math.max(0, Math.min(0.5, (t - camTime) / 1000.0));
            double k = 1 - Math.exp(-dt * 3);
            if (camTime < 0) camYaw = yaw;
            camYaw += wrap(yaw - camYaw) * k;
            double r = Math.toRadians(camYaw);
            double wx = tx + Math.sin(r) * 5, wz = tz - Math.cos(r) * 5, wy = ty + 2.6;
            if (camTime < 0) {
                camX = wx;
                camY = wy;
                camZ = wz;
            } else {
                double kp = 1 - Math.exp(-dt * 5);
                camX += (wx - camX) * kp;
                camY += (wy - camY) * kp;
                camZ += (wz - camZ) * kp;
            }
            camTime = t;
            x = camX;
            y = camY;
            z = camZ;
        }
        // like a third-person view: stop short of any block between the agent's head and the camera
        net.minecraft.util.Vec3 head = net.minecraft.util.Vec3.createVectorHelper(tx, ty + 1.5, tz);
        net.minecraft.util.Vec3 want = net.minecraft.util.Vec3.createVectorHelper(x, y, z);
        net.minecraft.util.MovingObjectPosition hit = mc.theWorld.rayTraceBlocks(
                net.minecraft.util.Vec3.createVectorHelper(head.xCoord, head.yCoord, head.zCoord), want);
        if (hit != null && hit.hitVec != null) {
            double full = head.distanceTo(want), d = Math.max(0.6, head.distanceTo(hit.hitVec) - 0.4);
            double k = d / full;
            x = head.xCoord + (x - head.xCoord) * k;
            y = head.yCoord + (y - head.yCoord) * k;
            z = head.zCoord + (z - head.zCoord) * k;
            if (camera == Camera.FOLLOW) {
                camX = x;
                camY = y;
                camZ = z;
            }
        }
        double dx = tx - x, dy = ty + 1.4 - y, dz = tz - z;
        float lookYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float lookPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        h.getCameraEntity().setCameraPosition(x, y, z);
        h.getCameraEntity().setCameraRotation(lookYaw, lookPitch, 0);
    }

    private static double wrap(double deg) {
        deg %= 360;
        if (deg > 180) deg -= 360;
        if (deg < -180) deg += 360;
        return deg;
    }

    // ---- target marker --------------------------------------------------------------------------------------------

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        if (!overlay || timeline == null || handler() == null) return;
        AgentTimeline.Event a = timeline.open("action", "action_end", now());
        if (a == null || !a.data.has("target") || !a.data.get("target").isJsonObject()) return;
        double bx = a.data.getAsJsonObject("target").get("x").getAsDouble();
        double by = a.data.getAsJsonObject("target").get("y").getAsDouble();
        double bz = a.data.getAsJsonObject("target").get("z").getAsDouble();
        int color = colorFor(a.str("type"));
        float r = (color >> 16 & 255) / 255f, g = (color >> 8 & 255) / 255f, b = (color & 255) / 255f;
        double ox = RenderManager.renderPosX, oy = RenderManager.renderPosY, oz = RenderManager.renderPosZ;
        double x0 = Math.floor(bx) - ox, y0 = Math.floor(by) - oy, z0 = Math.floor(bz) - oz;
        float pulse = 0.55f + 0.35f * (float) Math.sin(now() / 180.0);

        GL11.glPushMatrix();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        double e = 0.004;
        // a faint fill, seen through other blocks, then a bright outline
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(r, g, b, 0.22f * pulse);
        box(x0 - e, y0 - e, z0 - e, x0 + 1 + e, y0 + 1 + e, z0 + 1 + e, true);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(4f);
        GL11.glColor4f(r, g, b, pulse);
        box(x0 - e, y0 - e, z0 - e, x0 + 1 + e, y0 + 1 + e, z0 + 1 + e, false);
        // the outline again, faint, through blocks in front of it
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(2f);
        GL11.glColor4f(r, g, b, 0.35f * pulse);
        box(x0 - e, y0 - e, z0 - e, x0 + 1 + e, y0 + 1 + e, z0 + 1 + e, false);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(4f);
        // a short beam above it, so it shows from far off
        Tessellator t = Tessellator.instance;
        t.startDrawing(GL11.GL_LINES);
        t.setColorRGBA_F(r, g, b, 0.8f * pulse);
        t.addVertex(x0 + 0.5, y0 + 1, z0 + 0.5);
        t.setColorRGBA_F(r, g, b, 0f);
        t.addVertex(x0 + 0.5, y0 + 4, z0 + 0.5);
        t.draw();
        GL11.glPopAttrib();
        GL11.glPopMatrix();
    }

    private static void box(double x0, double y0, double z0, double x1, double y1, double z1, boolean fill) {
        Tessellator t = Tessellator.instance;
        if (fill) {
            t.startDrawingQuads();
            t.addVertex(x0, y0, z0); t.addVertex(x1, y0, z0); t.addVertex(x1, y0, z1); t.addVertex(x0, y0, z1);
            t.addVertex(x0, y1, z0); t.addVertex(x0, y1, z1); t.addVertex(x1, y1, z1); t.addVertex(x1, y1, z0);
            t.addVertex(x0, y0, z0); t.addVertex(x0, y1, z0); t.addVertex(x1, y1, z0); t.addVertex(x1, y0, z0);
            t.addVertex(x0, y0, z1); t.addVertex(x1, y0, z1); t.addVertex(x1, y1, z1); t.addVertex(x0, y1, z1);
            t.addVertex(x0, y0, z0); t.addVertex(x0, y0, z1); t.addVertex(x0, y1, z1); t.addVertex(x0, y1, z0);
            t.addVertex(x1, y0, z0); t.addVertex(x1, y1, z0); t.addVertex(x1, y1, z1); t.addVertex(x1, y0, z1);
            t.draw();
            return;
        }
        double[][] c = {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}, {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}};
        int[][] edges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        t.startDrawing(GL11.GL_LINES);
        for (int[] ed : edges) {
            t.addVertex(c[ed[0]][0], c[ed[0]][1], c[ed[0]][2]);
            t.addVertex(c[ed[1]][0], c[ed[1]][1], c[ed[1]][2]);
        }
        t.draw();
    }

    private static int colorFor(String type) {
        if (type == null) return 0xFFFFFF;
        if (type.contains("break")) return 0xFF5544;
        if (type.contains("move")) return 0x44DDFF;
        if (type.contains("craft")) return 0x66FF66;
        if (type.contains("place") || type.contains("pillar")) return 0xFFAA33;
        if (type.contains("right_click") || type.contains("use")) return 0xFFEE44;
        if (type.contains("attack")) return 0xFF2266;
        return 0xFFFFFF;
    }

    // ---- HUD ------------------------------------------------------------------------------------------------------

    @SubscribeEvent
    public void onOverlay(RenderGameOverlayEvent.Post event) {
        if (event.type != RenderGameOverlayEvent.ElementType.ALL) return;
        if (!overlay || timeline == null || handler() == null) return;
        drawHud(event.resolution.getScaledWidth(), event.resolution.getScaledHeight());
    }

    /**
     * Called by the video renderer after each frame's world is drawn (the normal HUD isn't drawn into videos): draws
     * the HUD into the frame at a size that matches what you see on screen at the same height.
     */
    public static void drawForVideo() {
        AgentOverlay o = instance;
        if (o == null || !o.overlay || o.timeline == null || o.handler() == null) return;
        IntBuffer vp = BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT, vp);
        int w = vp.get(2), h = vp.get(3);
        if (w <= 0 || h <= 0) return;
        int scale = Math.max(1, Math.min(6, Math.round(h / 300f)));
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w / (double) scale, h / (double) scale, 0, 1000, 3000);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(0, 0, -2000);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_LIGHTING);
        o.drawHud(w / scale, h / scale, true);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
    }

    private void drawHud(int sw, int sh) {
        drawHud(sw, sh, false);
    }

    /** forVideo: drawn into a rendered frame, where ReplayMod's own controls aren't. */
    private void drawHud(int sw, int sh, boolean forVideo) {
        int t = now();
        FontRenderer f = mc.fontRendererObj;
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        // below ReplayMod's play bar and keyframe timelines while they're showing; at the top in a video
        boolean controls = !forVideo && handler() != null && handler().getOverlay() != null && handler().getOverlay().isVisible();
        int y = drawPanel(f, sw, controls ? 78 : 6, t);
        drawToasts(f, sw, y + 4, t);
        if (captions) drawCaption(f, sw, sh, t);
        GL11.glColor4f(1, 1, 1, 1);
    }

    /** The goal panel, top right: returns the y below it. */
    private int drawPanel(FontRenderer f, int sw, int top, int t) {
        AgentTimeline.Event goal = timeline.latest("goal", t);
        AgentTimeline.Event skill = timeline.open("skill", "skill_end", t);
        AgentTimeline.Event action = timeline.open("action", "action_end", t);
        AgentTimeline.Event order = timeline.open("order", "order_end", t);
        String name = timeline.agent != null ? timeline.agent : "Agent";
        // the agent's own words if it said; otherwise what it actually achieved next, read off the replay
        String goalText = goal != null ? goal.str("text") : null;
        String quest = goal != null ? goal.str("quest") : null;
        String heading = "goal";
        if (goalText == null) {
            AgentTimeline.Event nextQuest = timeline.next("quest_done", t);
            if (nextQuest != null) {
                goalText = nextQuest.str("name");
                heading = "next quest done";
            }
        }
        String doing = skill != null ? skillText(skill) : action != null ? actionText(action) : null;
        int w = 170, pad = 5, x = sw - w - 6, y0 = top;
        List<String> goalLines = f.listFormattedStringToWidth(goalText != null ? goalText : "\u00a77...",
                w - 2 * pad - 20);
        if (quest != null) goalLines.add("\u00a7e" + f.trimStringToWidth("Quest: " + quest, w - 2 * pad - 20));
        if (goalLines.size() > 3) goalLines = goalLines.subList(0, 3);
        List<String> orderLines = order == null ? null
                : f.listFormattedStringToWidth("Worker: " + order.str("goal"), w - 2 * pad);
        if (orderLines != null && orderLines.size() > 2) orderLines = orderLines.subList(0, 2);
        int h = pad + 10 + goalLines.size() * 10 + (doing != null ? 11 : 0)
                + (orderLines != null ? orderLines.size() * 10 + 1 : 0) + pad - 2;
        Gui.drawRect(x, y0, x + w, y0 + h, 0xB0101018);
        Gui.drawRect(x, y0, x + 2, y0 + h, 0xFFE8A33A); // accent bar, like a potion effect's color
        item(new ItemStack(Items.compass), x + pad, y0 + pad + 9);
        int yy = y0 + pad;
        f.drawStringWithShadow("\u00a76" + name + " \u00a77\u00a7o" + heading, x + pad + 2, yy, 0xFFFFFF);
        yy += 10;
        for (String l : goalLines) {
            f.drawStringWithShadow(l, x + pad + 20, yy, 0xFFFFFF);
            yy += 10;
        }
        if (doing != null) {
            yy += 1;
            f.drawStringWithShadow("\u00a77" + f.trimStringToWidth(doing, w - 2 * pad), x + pad + 2, yy, 0xFFFFFF);
            yy += 10;
        }
        if (orderLines != null) {
            yy += 1;
            for (String l : orderLines) {
                f.drawStringWithShadow("\u00a7b" + l, x + pad + 2, yy, 0xFFFFFF);
                yy += 10;
            }
        }
        return y0 + h;
    }

    private static String skillText(AgentTimeline.Event e) {
        String name = e.str("name");
        com.google.gson.JsonObject a = e.data.has("args") && e.data.get("args").isJsonObject()
                ? e.data.getAsJsonObject("args") : new com.google.gson.JsonObject();
        if ("collect".equals(name)) {
            return "Collecting " + (a.has("item") ? a.get("item").getAsString() : a.has("block") ? a.get("block").getAsString() : "")
                    + (a.has("count") ? " x" + a.get("count").getAsString() : "");
        }
        if ("dig".equals(name)) {
            boolean up = a.has("up") && a.get("up").getAsBoolean(), down = a.has("down") && a.get("down").getAsBoolean();
            return "Digging " + (down ? "down " : up ? "up " : "") + (a.has("direction") ? a.get("direction").getAsString() : "");
        }
        if ("pillar".equals(name)) return "Pillaring up";
        if ("excavate".equals(name)) return "Excavating an area";
        if ("mine_vein".equals(name)) return "Mining an ore vein";
        return name;
    }

    private static String actionText(AgentTimeline.Event e) {
        String type = e.str("type");
        if (type == null) return null;
        switch (type) {
            case "act.move_to": return "Walking";
            case "act.break": return "Breaking a block";
            case "act.craft": return "Crafting";
            case "act.right_click": return "Using an item";
            case "act.attack": return "Fighting";
            case "act.eat": return "Eating";
            case "act.pillar": return "Pillaring up";
            case "wait": return "Waiting";
            default: return type.replace("act.", "").replace('_', ' ');
        }
    }

    /** Advancement-style toasts under the panel, newest at the top. */
    private void drawToasts(FontRenderer f, int sw, int y, int t) {
        List<AgentTimeline.Event> list = timeline.recent(t, TOAST_MS, "quest_done", "goal", "order", "order_end", "death");
        int shown = 0;
        for (int i = list.size() - 1; i >= 0 && shown < 4; i--, shown++) {
            AgentTimeline.Event e = list.get(i);
            int age = t - e.t;
            // slide in from the right over 300 ms, slide out over the last 400 ms
            float in = Math.min(1f, age / 300f), out = Math.min(1f, (TOAST_MS - age) / 400f);
            float k = Math.max(0f, Math.min(in, out));
            k = k * k * (3 - 2 * k);
            int w = 170, h = 28, x = sw - 6 - (int) (w * k);
            String title, sub;
            ItemStack icon;
            int accent;
            switch (e.kind) {
                case "quest_done":
                    title = "\u00a7eQuest complete!"; sub = e.str("name"); icon = new ItemStack(Items.book); accent = 0xFFFFD54A;
                    break;
                case "goal":
                    title = "\u00a76New goal"; sub = e.str("text"); icon = new ItemStack(Items.compass); accent = 0xFFE8A33A;
                    break;
                case "order":
                    title = "\u00a7bWork order"; sub = e.str("goal"); icon = new ItemStack(Items.iron_pickaxe); accent = 0xFF55CCFF;
                    break;
                case "order_end":
                    AgentTimeline.Event started = timeline.latest("order", e.t);
                    title = "\u00a7bWork order " + statusWord(e.str("status"));
                    sub = started != null ? started.str("goal") : e.str("status");
                    icon = new ItemStack(Items.iron_pickaxe); accent = 0xFF55CCFF;
                    break;
                default:
                    title = "\u00a7cDied"; sub = e.str("message"); icon = new ItemStack(Items.bone); accent = 0xFFFF4444;
            }
            Gui.drawRect(x, y, x + w, y + h, 0xE0151520);
            Gui.drawRect(x, y, x + w, y + 1, accent);
            Gui.drawRect(x, y + h - 1, x + w, y + h, accent);
            item(icon, x + 6, y + 6);
            f.drawStringWithShadow(title, x + 28, y + 5, 0xFFFFFF);
            f.drawStringWithShadow(f.trimStringToWidth(sub == null ? "" : sub, w - 34), x + 28, y + 16, 0xDDDDDD);
            y += h + 3;
        }
    }

    private static String statusWord(String status) {
        if (status == null) return "ended";
        if (status.equals("done")) return "done";
        if (status.startsWith("paused")) return "paused";
        return "stopped";
    }

    /** The agent's latest thought or words, as a caption at the bottom. */
    private void drawCaption(FontRenderer f, int sw, int sh, int t) {
        AgentTimeline.Event n = timeline.latestNote(t, CAPTION_MS, "thinking", "says");
        if (n == null || n.str("text") == null) return;
        boolean thinking = "thinking".equals(n.str("kind_of_note"));
        String text = n.str("text").replace('\n', ' ');
        int width = Math.max(140, Math.min(360, sw - 2 * 186)); // clear of the panel and toasts on the right
        List<String> lines = f.listFormattedStringToWidth(text, width);
        if (lines.size() > 3) {
            lines = lines.subList(0, 3);
            lines.set(2, f.trimStringToWidth(lines.get(2), width - 8) + "...");
        }
        int age = t - n.t;
        float a = Math.min(1f, Math.min(age / 250f, (CAPTION_MS - age) / 600f));
        if (a <= 0.02f) return;
        int alpha = (int) (a * 0xB0) << 24;
        int bottom = sh - 46;
        int top = bottom - lines.size() * 10 - 6;
        int maxW = 0;
        for (String l : lines) maxW = Math.max(maxW, f.getStringWidth(l));
        int x0 = (sw - maxW) / 2 - 6;
        Gui.drawRect(x0, top, x0 + maxW + 12, bottom, alpha | 0x101018);
        String prefix = thinking ? "\u00a76\u00a7o" : "\u00a7f";
        int textAlpha = Math.max(0x10, (int) (a * 255)) << 24;
        int yy = top + 4;
        for (String l : lines) {
            f.drawStringWithShadow(prefix + l, (sw - f.getStringWidth(l)) / 2, yy, textAlpha | 0xFFFFFF);
            yy += 10;
        }
    }

    private void item(ItemStack stack, int x, int y) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        RenderHelper.enableGUIStandardItemLighting();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        items.renderItemAndEffectIntoGUI(mc.fontRendererObj, mc.getTextureManager(), stack, x, y);
        RenderHelper.disableStandardItemLighting();
        GL11.glPopAttrib();
    }
}
