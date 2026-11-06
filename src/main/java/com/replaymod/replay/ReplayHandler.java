package com.replaymod.replay;

import com.google.common.base.Preconditions;
import com.replaymod.core.utils.Restrictions;
import com.replaymod.replay.camera.CameraEntity;
import com.replaymod.replay.camera.SpectatorCameraController;
import com.replaymod.replay.events.ReplayCloseEvent;
import com.replaymod.replay.events.ReplayOpenEvent;
import com.replaymod.replay.gui.overlay.GuiReplayOverlay;
import com.replaymod.replay.gui.screen.GuiOpeningReplay;
import com.replaymod.replaystudio.data.Marker;
import com.replaymod.replaystudio.replay.ReplayFile;
import com.replaymod.replaystudio.util.Location;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.internal.FMLNetworkHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityOtherPlayerMP;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.network.NetHandlerLoginClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.resources.I18n;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.NetworkManager;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.*;

import static org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;

public class ReplayHandler {

    private static Minecraft mc = Minecraft.getMinecraft();

    /**
     * The file currently being played.
     */
    private final ReplayFile replayFile;

    /**
     * Decodes and sends packets into channel.
     */
    private final ReplaySender replaySender;

    /**
     * Currently active replay restrictions.
     */
    private Restrictions restrictions = new Restrictions();

    /**
     * Whether camera movements by user input and/or server packets should be suppressed.
     */
    private boolean suppressCameraMovements;

    private final List<Marker> markers;

    private final GuiReplayOverlay overlay;

    private EmbeddedChannel channel;

    /**
     * The position at which the camera should be located after the next jump.
     */
    private Location targetCameraPosition;

    private UUID spectating;

    /**
     * The connection of a replay that was (re)started and has not yet joined its world, see {@link #pumpLoginConnection}.
     */
    private NetworkManager loggingInNetworkManager;

    private final LoginConnectionPump loginConnectionPump = new LoginConnectionPump();

    // Public, FML's event bus cannot call handlers of anonymous classes
    public class LoginConnectionPump {
        @SubscribeEvent
        public void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase == TickEvent.Phase.START) {
                pumpLoginConnection();
            }
        }
    }

    public ReplayHandler(ReplayFile replayFile, boolean asyncMode) throws IOException {
        Preconditions.checkState(mc.isCallingFromMinecraftThread(), "Must be called from Minecraft thread.");
        this.replayFile = replayFile;

        FMLCommonHandler.instance().bus().post(new ReplayOpenEvent.Pre(this));

        markers = new ArrayList<>(replayFile.getMarkers().or(Collections.emptySet()));

        replaySender = new ReplaySender(this, replayFile, asyncMode);

        setup();
        FMLCommonHandler.instance().bus().register(loginConnectionPump);

        overlay = new GuiReplayOverlay(this);
        overlay.setVisible(true);

        FMLCommonHandler.instance().bus().post(new ReplayOpenEvent.Post(this));
    }

    void restartedReplay() {
        channel.close();

        restrictions = new Restrictions();

        setup();
    }

    public void endReplay() throws IOException {
        Preconditions.checkState(mc.isCallingFromMinecraftThread(), "Must be called from Minecraft thread.");

        FMLCommonHandler.instance().bus().post(new ReplayCloseEvent.Pre(this));

        replaySender.terminateReplay();
        FMLCommonHandler.instance().bus().unregister(loginConnectionPump);
        loggingInNetworkManager = null;

        replayFile.save();
        replayFile.close();

        channel.close().awaitUninterruptibly();

        if (mc.thePlayer instanceof CameraEntity) {
            mc.thePlayer.setDead();
        }

        if (mc.theWorld != null) {
            mc.theWorld.sendQuittingDisconnectingPacket();
            mc.loadWorld(null);
        }

        mc.timer.timerSpeed = 1;
        overlay.setVisible(false);

        ReplayModReplay.instance.replayHandler = null;

        mc.displayGuiScreen(null);

        FMLCommonHandler.instance().bus().post(new ReplayCloseEvent.Post(this));
    }

    private void setup() {
        mc.ingameGUI.getChatGUI().clearChatMessages();

        NetworkManager networkManager = new NetworkManager(true) {
            @Override
            public void exceptionCaught(ChannelHandlerContext ctx, Throwable t) {
                t.printStackTrace();
            }

            // The replay runs on an EmbeddedChannel, which is neither local nor has an InetSocketAddress.
            // Mods assume every non-local connection has one (e.g. TC Node Tracker casts it in its
            // ClientConnectedToServerEvent handler); an exception there rejects the replayed FML handshake,
            // disconnecting and unregistering dynamic dimensions before the replayed join packet arrives.
            @Override
            public SocketAddress getRemoteAddress() {
                return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
            }
        };
        networkManager.setNetHandler(new NetHandlerLoginClient(networkManager, mc, null));

        mc.displayGuiScreen(new GuiOpeningReplay(networkManager));
        loggingInNetworkManager = networkManager;

        ChannelOutboundHandlerAdapter dummyHandler = new ChannelOutboundHandlerAdapter();
        channel = new EmbeddedChannel(dummyHandler);
        channel.pipeline().remove(dummyHandler);
        channel.pipeline().addFirst("ReplayModReplay_replaySender", replaySender);
        channel.pipeline().addAfter("ReplayModReplay_replaySender", "packet_handler", networkManager);
        channel.pipeline().fireChannelActive();

        // Call twice to force-overwrite the NetworkManager's internal state
        networkManager.setConnectionState(EnumConnectionState.PLAY);
        networkManager.getNetHandler().onConnectionStateTransition(EnumConnectionState.LOGIN, EnumConnectionState.PLAY);
        networkManager.setConnectionState(EnumConnectionState.PLAY);

        FMLNetworkHandler.fmlClientHandshake(networkManager);
    }

    /**
     * Processes the packets of a (re)started replay until it has joined its world.
     * Normally {@link GuiOpeningReplay} does this, but only while it is the current screen: a restart caused by
     * jumping back in time during camera path playback or video rendering is immediately followed by the path
     * player or renderer showing its own screen, so the new connection would never log in and the camera would
     * keep looking at the previous, now frozen, world.
     */
    private void pumpLoginConnection() {
        NetworkManager networkManager = loggingInNetworkManager;
        if (networkManager == null) {
            return;
        }
        NetHandlerPlayClient netHandler = mc.getNetHandler();
        if (netHandler != null && netHandler.getNetworkManager() == networkManager) {
            // Joined the world, packets are processed as usual from now on
            loggingInNetworkManager = null;
            return;
        }
        if (mc.currentScreen instanceof GuiOpeningReplay) {
            return; // Processes the packets itself
        }
        networkManager.processReceivedPackets();
    }

    /**
     * Moves all entities to the positions they are moving towards, skipping the client-side interpolation.
     * Used after sending a large amount of packets at once, e.g. when jumping in time, as otherwise entities (and a
     * camera spectating one) would visibly glide from their spawn positions.
     */
    public void snapEntitiesToTargetPositions() {
        if (mc.theWorld == null) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<Entity> entities = (List<Entity>) mc.theWorld.loadedEntityList;
        for (Entity entity : entities) {
            if (entity instanceof EntityOtherPlayerMP) {
                EntityOtherPlayerMP e = (EntityOtherPlayerMP) entity;
                e.setPosition(e.otherPlayerMPX, e.otherPlayerMPY, e.otherPlayerMPZ);
                e.rotationYaw = (float) e.otherPlayerMPYaw;
                e.rotationPitch = (float) e.otherPlayerMPPitch;
            }
            entity.lastTickPosX = entity.prevPosX = entity.posX;
            entity.lastTickPosY = entity.prevPosY = entity.posY;
            entity.lastTickPosZ = entity.prevPosZ = entity.posZ;
            entity.prevRotationYaw = entity.rotationYaw;
            entity.prevRotationPitch = entity.rotationPitch;
        }
    }

    public ReplayFile getReplayFile() {
        return replayFile;
    }

    public Restrictions getRestrictions() {
        return restrictions;
    }

    public ReplaySender getReplaySender() {
        return replaySender;
    }

    public GuiReplayOverlay getOverlay() {
        return overlay;
    }

    /**
     * Return whether camera movement by user inputs and/or server packets should be suppressed.
     * @return {@code true} if these kinds of movement should be suppressed
     */
    public boolean shouldSuppressCameraMovements() {
        return suppressCameraMovements;
    }

    /**
     * Set whether camera movement by user inputs and/or server packets should be suppressed.
     * @param suppressCameraMovements {@code true} to suppress these kinds of movement, {@code false} to allow them
     */
    public void setSuppressCameraMovements(boolean suppressCameraMovements) {
        this.suppressCameraMovements = suppressCameraMovements;
    }

    /**
     * Returns all markers.
     * When changed, {@link #saveMarkers()} should be called to save the changes.
     * @return Collection of markers in no particular order
     */
    public Collection<Marker> getMarkers() {
        return markers;
    }

    /**
     * Saves all markers.
     */
    public void saveMarkers() {
        try {
            replayFile.writeMarkers(new HashSet<>(markers));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Spectate the specified entity.
     * When the entity is {@code null} or the camera entity, the camera becomes the view entity.
     * @param e The entity to spectate
     */
    public void spectateEntity(EntityLivingBase e) {
        CameraEntity cameraEntity = getCameraEntity();
        if (cameraEntity == null) {
            return; // Cannot spectate if we have no camera
        }
        if (e == null || e == cameraEntity) {
            spectating = null;
            e = cameraEntity;
        } else if (e instanceof EntityPlayer) {
            spectating = e.getUniqueID();
        }

        if (e == cameraEntity) {
            cameraEntity.setCameraController(ReplayModReplay.instance.createCameraController(cameraEntity));
        } else {
            cameraEntity.setCameraController(new SpectatorCameraController(cameraEntity));
        }

        if (mc.renderViewEntity != e) {
            mc.renderViewEntity = e;
            cameraEntity.setCameraPosRot(e);
        }
    }

    /**
     * Set the camera as the view entity.
     * This is equivalent to {@link #spectateEntity(EntityLivingBase) spectateEntity(null)}.
     */
    public void spectateCamera() {
        spectateEntity(null);
    }

    /**
     * Returns whether the current view entity is the camera entity.
     * @return {@code true} if the camera is the view entity, {@code false} otherwise
     */
    public boolean isCameraView() {
        return mc.thePlayer instanceof CameraEntity && mc.thePlayer == mc.renderViewEntity;
    }

    /**
     * Returns the camera entity.
     * @return The camera entity or {@code null} if it does not yet exist
     */
    public CameraEntity getCameraEntity() {
        return mc.thePlayer instanceof CameraEntity ? (CameraEntity) mc.thePlayer : null;
    }

    public UUID getSpectatedUUID() {
        return spectating;
    }

    public void setTargetPosition(Location pos) {
        targetCameraPosition = pos;
    }

    public void moveCameraToTargetPosition() {
        CameraEntity cam = getCameraEntity();
        if (cam != null && targetCameraPosition != null) {
            cam.setCameraPosRot(targetCameraPosition);
        }
    }

    public void doJump(int targetTime, boolean retainCameraPosition) {
        if (replaySender.isHurrying()) {
            return; // When hurrying, no Timeline jumping etc. is possible
        }

        if (targetTime < replaySender.currentTimeStamp()) {
            mc.displayGuiScreen(null);
        }

        if (retainCameraPosition) {
            CameraEntity cam = getCameraEntity();
            if (cam != null) {
                targetCameraPosition = new Location(cam.posX, cam.posY, cam.posZ,
                        cam.rotationYaw, cam.rotationPitch);
            } else {
                targetCameraPosition = null;
            }
        }

        long diff = targetTime - replaySender.getDesiredTimestamp();
        if (diff != 0) {
            if (diff > 0 && diff < 5000) { // Small difference and no time travel
                replaySender.jumpToTime(targetTime);
            } else { // We either have to restart the replay or send a significant amount of packets
                // Render our please-wait-screen
                GuiScreen guiScreen = new GuiScreen() {
                    @Override
                    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
                        drawBackground(0);
                        drawCenteredString(fontRendererObj, I18n.format("replaymod.gui.pleasewait"),
                                width / 2, height / 2, 0xffffffff);
                    }
                };

                // Make sure that the replaysender changes into sync mode
                replaySender.setSyncModeAndWait();

                // Perform the rendering using OpenGL
                GL11.glPushMatrix();
                GL11.glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
                GL11.glEnable(GL_TEXTURE_2D);
                mc.getFramebuffer().bindFramebuffer(true);
                mc.entityRenderer.setupOverlayRendering();

                ScaledResolution resolution = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
                guiScreen.setWorldAndResolution(mc, resolution.getScaledWidth(), resolution.getScaledHeight());
                guiScreen.drawScreen(0, 0, 0);

                mc.getFramebuffer().unbindFramebuffer();
                GL11.glPopMatrix();
                GL11.glPushMatrix();
                mc.getFramebuffer().framebufferRender(mc.displayWidth, mc.displayHeight);
                GL11.glPopMatrix();

                Display.update();

                // Send the packets
                replaySender.sendPacketsTill(targetTime);
                replaySender.setAsyncMode(true);
                replaySender.setReplaySpeed(0);

                mc.getNetHandler().getNetworkManager().processReceivedPackets();
                snapEntitiesToTargetPositions();
                mc.runTick();

                //finally, updating the camera's position (which is not done by the sync jumping)
                moveCameraToTargetPosition();

                // No need to remove our please-wait-screen. It'll vanish with the next
                // render pass as it's never been a real GuiScreen in the first place.
            }
        }
    }
}
