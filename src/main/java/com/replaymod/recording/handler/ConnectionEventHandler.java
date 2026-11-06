package com.replaymod.recording.handler;

import com.replaymod.core.ReplayMod;
import com.replaymod.core.utils.ModCompat;
import com.replaymod.core.utils.Utils;
import com.replaymod.recording.Setting;
import com.replaymod.recording.gui.GuiRecordingControls;
import com.replaymod.recording.gui.GuiRecordingOverlay;
import com.replaymod.recording.packet.PacketListener;
import com.replaymod.recording.packet.RawPacketCapture;
import com.replaymod.replaystudio.replay.ReplayFile;
import com.replaymod.replaystudio.replay.ReplayMetaData;
import com.replaymod.replaystudio.replay.ZipReplayFile;
import com.replaymod.replaystudio.studio.ReplayStudio;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.client.Minecraft;
import io.netty.channel.Channel;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.NetworkManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Calendar;

/**
 * Handles connection events and initiates recording if enabled.
 */
public class ConnectionEventHandler {

    private static final String packetHandlerKey = "packet_handler";
    private static final String DATE_FORMAT = "yyyy_MM_dd_HH_mm_ss";
    private static final SimpleDateFormat sdf = new SimpleDateFormat(DATE_FORMAT);
    private static final Minecraft mc = Minecraft.getMinecraft();

    private final Logger logger;
    private final ReplayMod core;

    private RecordingEventHandler recordingEventHandler;
    private PacketListener packetListener;
    private GuiRecordingOverlay guiOverlay;
    private GuiRecordingControls guiControls;
    private Channel channel;

    public ConnectionEventHandler(Logger logger, ReplayMod core) {
        this.logger = logger;
        this.core = core;
    }

    public void onConnectedToServerEvent(NetworkManager networkManager) {
        try {
            boolean local = networkManager.isLocalChannel();
            if (local) {
                if(!core.getSettingsRegistry().get(Setting.RECORD_SINGLEPLAYER)) {
                    logger.info("Singleplayer Recording is disabled");
                    return;
                }
            } else {
                if(!core.getSettingsRegistry().get(Setting.RECORD_SERVER)) {
                    logger.info("Multiplayer Recording is disabled");
                    return;
                }
            }

            String worldName;
            if (local) {
                worldName = mc.getIntegratedServer().getWorldName();
            } else if (Minecraft.getMinecraft().getCurrentServerData() != null) {
                worldName = Minecraft.getMinecraft().getCurrentServerData().serverIP;
            } else {
                logger.info("Recording not started as the world is neither local nor remote (probably a replay).");
                return;
            }

            File folder = core.getReplayFolder();

            String name = sdf.format(Calendar.getInstance().getTime());
            File currentFile = new File(folder, Utils.replayNameToFileName(name));
            ReplayFile replayFile = new ZipReplayFile(new ReplayStudio(), currentFile);

            replayFile.writeModInfo(ModCompat.getInstalledNetworkMods());

            ReplayMetaData metaData = new ReplayMetaData();
            metaData.setSingleplayer(local);
            metaData.setServerName(worldName);
            metaData.setGenerator("ReplayMod v" + ReplayMod.getContainer().getVersion());
            metaData.setDate(System.currentTimeMillis());
            metaData.setMcVersion(ReplayMod.getMinecraftVersion());
            packetListener = new PacketListener(replayFile, metaData);
            networkManager.channel().pipeline().addBefore(packetHandlerKey, "replay_recorder", packetListener);
            // Remote connections carry framed bytes; record those as-is (local connections pass packet objects)
            if (networkManager.channel().pipeline().get("splitter") != null) {
                networkManager.channel().pipeline().addAfter("splitter", "replay_recorder_raw",
                        new RawPacketCapture(packetListener));
            }

            channel = networkManager.channel();

            recordingEventHandler = new RecordingEventHandler(packetListener);
            recordingEventHandler.register();

            boolean autoStart = core.getSettingsRegistry().get(Setting.AUTO_START_RECORDING);
            guiControls = new GuiRecordingControls(packetListener, autoStart, this::stopRecording);
            guiControls.register();

            guiOverlay = new GuiRecordingOverlay(mc, core.getSettingsRegistry(), guiControls);
            guiOverlay.register();

            core.printInfoToChat(autoStart ? "replaymod.chat.recordingstarted" : "replaymod.chat.recordingpaused");
        } catch(Throwable e) {
            e.printStackTrace();
            core.printWarningToChat("replaymod.chat.recordingfailed");
        }
    }

    @SubscribeEvent
    public void onDisconnectedFromServerEvent(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        if (packetListener != null) {
            stopEventHandlers();
            guiControls.unregister();
            guiControls = null;
            packetListener = null;
            channel = null;
        }
    }

    private void stopEventHandlers() {
        if (guiOverlay != null) {
            guiOverlay.unregister();
            guiOverlay = null;
        }
        if (recordingEventHandler != null) {
            recordingEventHandler.unregister();
            recordingEventHandler = null;
        }
    }

    /**
     * Stops the current recording and saves the replay while staying connected.
     * Called from the client thread.
     */
    private void stopRecording() {
        PacketListener listener = packetListener;
        Channel channel = this.channel;
        if (listener == null || channel == null || listener.isFinished()) {
            return;
        }
        stopEventHandlers();
        // Packets are handled on the channel's event loop, so the pipeline is changed there
        channel.eventLoop().execute(() -> {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get("replay_recorder_raw") != null) {
                pipeline.remove("replay_recorder_raw");
            }
            if (pipeline.get("replay_recorder") != null) {
                pipeline.remove("replay_recorder");
            }
            // Saving can take a while, don't stall the connection meanwhile
            new Thread(() -> {
                listener.stopRecording();
                core.runLater(() -> core.printInfoToChat("replaymod.chat.recordingstopped"));
            }, "replaymod-save-recording").start();
        });
    }

    public PacketListener getPacketListener() {
        return packetListener;
    }
}
