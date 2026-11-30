package com.replaymod.replay;

import com.replaymod.replay.camera.CameraEntity;
import com.replaymod.replaystudio.replay.ZipReplayFile;
import com.replaymod.replaystudio.studio.ReplayStudio;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ScreenShotHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;

/**
 * Opens a replay straight from launch: for watching one (a launcher script picks it), or for testing recordings
 * without anyone at the keyboard (e.g. ones written by a server).
 * <p>
 * Watching: a file {@code replaymod-open.json} in the game folder, {@code {"file": "...", "follow": "Name"}}. It is
 * read once and deleted, so the next normal launch goes to the main menu. The camera starts behind the player
 * followed and is then yours. Optional: {@code "camera"} (free, follow or orbit: the agent overlay's camera mode),
 * {@code "shots"} (screenshots, one every 4 s) and {@code "quit"} (close the game after them), for checking a
 * recording without anyone at the keyboard.
 * <p>
 * Testing, by JVM properties:
 * <ul>
 * <li>{@code replaymod.autoopen}: the .mcpr file to open once the main menu is up</li>
 * <li>{@code replaymod.autoopen.follow}: name of the player to follow with a third-person camera (default: the
 * first other player in the replay)</li>
 * <li>{@code replaymod.autoopen.shots}: screenshots to take, one every 4 s of real time (default 6)</li>
 * <li>{@code replaymod.autoopen.quit}: {@code true} to close the game afterwards</li>
 * </ul>
 * Progress goes to the game log, lines starting with "[AutoOpen]"; screenshots to the usual screenshots folder.
 */
public class AutoOpen {
    private static final Logger LOG = LogManager.getLogger("ReplayMod AutoOpen");
    private final Minecraft mc = Minecraft.getMinecraft();
    private final File file;
    private final String follow;
    private final int shots;
    private final boolean quit;
    private String camera;

    private int menuTicks;
    private int state; // 0 waiting for the menu, 1 loading, 2 playing, 3 done
    private long worldSince;
    private int taken;
    private int ticks;

    private AutoOpen(File file, String follow, int shots, boolean quit) {
        this.file = file;
        this.follow = follow;
        this.shots = shots;
        this.quit = quit;
    }

    public static void registerIfRequested() {
        AutoOpen open = null;
        String path = System.getProperty("replaymod.autoopen");
        if (path != null && !path.isEmpty()) {
            open = new AutoOpen(new File(path), System.getProperty("replaymod.autoopen.follow"),
                    Integer.getInteger("replaymod.autoopen.shots", 6), Boolean.getBoolean("replaymod.autoopen.quit"));
        } else {
            File request = new File(Minecraft.getMinecraft().mcDataDir, "replaymod-open.json");
            if (request.isFile()) {
                try {
                    String text = new String(java.nio.file.Files.readAllBytes(request.toPath()),
                            java.nio.charset.StandardCharsets.UTF_8);
                    com.google.gson.JsonObject o = new com.google.gson.JsonParser().parse(text).getAsJsonObject();
                    open = new AutoOpen(new File(o.get("file").getAsString()),
                            o.has("follow") ? o.get("follow").getAsString() : null,
                            o.has("shots") ? o.get("shots").getAsInt() : 0,
                            o.has("quit") && o.get("quit").getAsBoolean());
                    if (o.has("camera")) open.camera = o.get("camera").getAsString();
                } catch (Exception e) {
                    LOG.error("[AutoOpen] couldn't read {}", request, e);
                }
                if (!request.delete()) request.deleteOnExit();
            }
        }
        if (open == null) return;
        LOG.info("[AutoOpen] will open {}", open.file);
        FMLCommonHandler.instance().bus().register(open);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        try {
            tick();
        } catch (Throwable t) {
            LOG.error("[AutoOpen] failed", t);
            state = 3;
            finish();
        }
    }

    private void tick() throws Exception {
        if (state == 0) {
            // the main menu (whatever mod draws it) is up and nothing is loaded yet
            if (mc.theWorld == null && mc.currentScreen != null && !(mc.currentScreen instanceof GuiIngameMenu)) {
                if (++menuTicks == 100) {
                    LOG.info("[AutoOpen] opening {} ({} bytes)", file, file.length());
                    ReplayModReplay.instance.startReplay(new ZipReplayFile(new ReplayStudio(), file), false);
                    state = 1;
                }
            }
            return;
        }
        ReplayHandler handler = ReplayModReplay.instance.getReplayHandler();
        if (state == 1) {
            if (handler != null && mc.theWorld != null && mc.thePlayer instanceof CameraEntity) {
                LOG.info("[AutoOpen] in the replay world: dimension {}, duration {} ms",
                        mc.theWorld.provider.dimensionId, handler.getReplayFile().getMetaData().getDuration());
                handler.getReplaySender().setReplaySpeed(1);
                worldSince = System.currentTimeMillis();
                state = 2;
                if (camera != null) {
                    try {
                        com.replaymod.extras.agent.AgentOverlay.setCamera(
                                com.replaymod.extras.agent.AgentOverlay.Camera.valueOf(camera.toUpperCase()));
                    } catch (IllegalArgumentException e) {
                        LOG.warn("[AutoOpen] unknown camera {}", camera);
                    }
                }
            } else if (++ticks % 100 == 0) {
                LOG.info("[AutoOpen] still loading (screen {}, world {})",
                        mc.currentScreen == null ? null : mc.currentScreen.getClass().getName(), mc.theWorld != null);
            }
            return;
        }
        if (state == 2 && handler != null && mc.theWorld != null) {
            Entity target = target();
            CameraEntity camera = handler.getCameraEntity();
            if (com.replaymod.extras.agent.AgentOverlay.camera() != com.replaymod.extras.agent.AgentOverlay.Camera.FREE) {
                camera = null; // the agent overlay's follow or orbit camera has it
                if (shots <= 0) {
                    state = 3;
                    return;
                }
            }
            if (target != null && camera != null) {
                // third person: behind and above the player, looking at them
                double yaw = Math.toRadians(target.rotationYaw);
                double cx = target.posX + Math.sin(yaw) * 4.5, cz = target.posZ - Math.cos(yaw) * 4.5;
                double cy = target.boundingBox.minY + 3.2;
                double dx = target.posX - cx, dy = target.boundingBox.minY + 1.2 - cy, dz = target.posZ - cz;
                float lookYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                float lookPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                camera.setCameraPosition(cx, cy, cz);
                camera.setCameraRotation(lookYaw, lookPitch, 0);
                if (shots <= 0) {
                    // watching: start behind them, then the camera is the viewer's
                    LOG.info("[AutoOpen] camera placed behind {}; handing over", target.getCommandSenderName());
                    state = 3;
                    return;
                }
            } else if (shots <= 0 && ++ticks > 200) {
                state = 3; // nobody to follow: leave the camera where it is
                return;
            }
            if (++ticks % 40 == 0) {
                LOG.info("[AutoOpen] replay time {} ms; target {}; camera {}; entities {}; chunks: {}",
                        handler.getReplaySender().currentTimeStamp(),
                        target == null ? "not found" : String.format("%s at %.1f %.1f %.1f", target.getCommandSenderName(),
                                target.posX, target.boundingBox.minY, target.posZ),
                        camera == null ? null : String.format("%.1f %.1f %.1f", camera.posX, camera.posY, camera.posZ),
                        mc.theWorld.loadedEntityList.size(), mc.theWorld.getProviderName());
            }
        }
    }

    private Entity target() {
        for (Object o : mc.theWorld.playerEntities) {
            EntityPlayer p = (EntityPlayer) o;
            if (p instanceof CameraEntity) continue;
            if (follow == null || follow.equalsIgnoreCase(p.getCommandSenderName())) return p;
        }
        return null;
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || state != 2) return;
        long since = System.currentTimeMillis() - worldSince;
        if (since > 4000L * (taken + 1) && taken < shots) {
            taken++;
            mc.ingameGUI.getChatGUI().printChatMessage(
                    ScreenShotHelper.saveScreenshot(mc.mcDataDir, mc.displayWidth, mc.displayHeight, mc.getFramebuffer()));
            LOG.info("[AutoOpen] screenshot {} of {}", taken, shots);
            if (taken == shots) {
                state = 3;
                finish();
            }
        }
    }

    private void finish() {
        LOG.info("[AutoOpen] done");
        if (quit) mc.shutdown();
    }
}
