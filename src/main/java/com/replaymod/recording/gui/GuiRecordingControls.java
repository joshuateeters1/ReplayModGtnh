package com.replaymod.recording.gui;

import com.replaymod.recording.packet.PacketListener;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.resources.I18n;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.common.MinecraftForge;

import java.util.List;

/**
 * Adds "Pause/Resume recording" and "Stop recording" buttons to the in-game (Esc) menu while recording.
 *
 * Unlike upstream ReplayMod, which cuts paused sections out of the replay when saving (which requires re-encoding
 * world state and does not work with GTNH's modded packets), pausing here freezes the replay's clock, see
 * {@link PacketListener#setRecordingPaused(boolean)}. For the same reason a stopped recording cannot be restarted
 * within the same session, as a new replay file would lack the world state received so far.
 */
public class GuiRecordingControls {
    // Arbitrary ids, unlikely to be used by vanilla or other mods in the in-game menu
    private static final int BUTTON_PAUSE_RESUME = 0x524d0001;
    private static final int BUTTON_STOP = 0x524d0002;

    public interface StopHandler {
        void stopRecording();
    }

    private final PacketListener packetListener;
    private final StopHandler stopHandler;

    /**
     * Whether the recording has been resumed at least once (it starts paused when auto-start is disabled).
     */
    private boolean started;

    /**
     * Whether the user stopped the recording (saving happens asynchronously).
     */
    private boolean stopped;

    private GuiButton buttonPauseResume;
    private GuiButton buttonStop;

    public GuiRecordingControls(PacketListener packetListener, boolean autoStart, StopHandler stopHandler) {
        this.packetListener = packetListener;
        this.stopHandler = stopHandler;
        this.started = autoStart;
        packetListener.setRecordingPaused(!autoStart);
    }

    public void register() {
        MinecraftForge.EVENT_BUS.register(this);
    }

    public void unregister() {
        MinecraftForge.EVENT_BUS.unregister(this);
    }

    @SubscribeEvent
    @SuppressWarnings("unchecked")
    public void injectIntoIngameMenu(GuiScreenEvent.InitGuiEvent.Post event) {
        if (!(event.gui instanceof GuiIngameMenu)) {
            return;
        }
        List<GuiButton> buttonList = event.buttonList;
        if (buttonList.isEmpty()) {
            return;
        }
        // Below the lowest button (normally "Disconnect"/"Save and Quit to Title"), in case mods added more
        int y = event.gui.height / 4 + 120 - 16;
        for (GuiButton button : buttonList) {
            if (button.visible && button.yPosition > y && button.yPosition < event.gui.height) {
                y = button.yPosition;
            }
        }
        y += 24;
        int x = event.gui.width / 2 - 100;
        buttonPauseResume = new GuiButton(BUTTON_PAUSE_RESUME, x, y, 98, 20, "");
        buttonStop = new GuiButton(BUTTON_STOP, x + 102, y, 98, 20, "");
        buttonList.add(buttonPauseResume);
        buttonList.add(buttonStop);
        updateState();
    }

    @SubscribeEvent
    public void onButton(GuiScreenEvent.ActionPerformedEvent.Pre event) {
        if (!(event.gui instanceof GuiIngameMenu)) {
            return;
        }
        if (event.button == buttonPauseResume) {
            if (!isStopped()) {
                packetListener.setRecordingPaused(!packetListener.isRecordingPaused());
                started = true;
            }
            updateState();
            event.setCanceled(true);
        } else if (event.button == buttonStop) {
            if (!isStopped()) {
                stopped = true;
                stopHandler.stopRecording();
            }
            updateState();
            event.setCanceled(true);
        }
    }

    private boolean isStopped() {
        return stopped || packetListener.isFinished();
    }

    private void updateState() {
        if (buttonPauseResume == null) return;
        boolean stopped = isStopped();
        String pauseKey;
        if (!packetListener.isRecordingPaused()) {
            pauseKey = "replaymod.gui.recording.pause";
        } else if (started) {
            pauseKey = "replaymod.gui.recording.resume";
        } else {
            pauseKey = "replaymod.gui.recording.start";
        }
        buttonPauseResume.displayString = I18n.format(pauseKey);
        buttonPauseResume.enabled = !stopped;
        buttonStop.displayString = I18n.format(stopped ? "replaymod.gui.recording.stopped" : "replaymod.gui.recording.stop");
        buttonStop.enabled = !stopped;
    }

    public boolean isPaused() {
        return packetListener.isRecordingPaused() && !isStopped();
    }
}
