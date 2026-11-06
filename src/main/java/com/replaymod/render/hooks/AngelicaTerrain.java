package com.replaymod.render.hooks;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Method;

/**
 * Access to Angelica 2.x's terrain renderer (Celeritas, a Sodium derivative), used while rendering videos.
 *
 * Celeritas builds chunk meshes in the background and only uploads a limited number per frame, so a video would show
 * the world loading in after the replay was (re)started and chunks popping in when the camera moves quickly. Vanilla
 * chunk rendering is forced to complete by {@code MixinEntityRenderer}, which has no effect with Angelica, so this does
 * the same for Celeritas by building all pending sections synchronously, as Sodium does when asked to update chunks
 * "immediately".
 *
 * Everything goes through reflection so the mod works without Angelica 2.x. On any failure this disables itself.
 */
public final class AngelicaTerrain {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final String WORLD_RENDERER = "com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer";
    private static final String RENDER_DEVICE = "org.embeddedt.embeddium.impl.gl.device.RenderDevice";

    private static boolean initialized;
    private static boolean available;
    private static Method getInstanceOrNull;
    private static Method getRenderSectionManager;
    private static Method getVisibleChunkCount;
    private static Method isTerrainRenderComplete;
    private static Method updateChunks;
    private static Method uploadChunks;
    private static Method enterManagedCode;
    private static Method exitManagedCode;

    private AngelicaTerrain() {
    }

    private static synchronized boolean init() {
        if (!initialized) {
            initialized = true;
            try {
                Class<?> rendererClass = Class.forName(WORLD_RENDERER);
                getInstanceOrNull = rendererClass.getMethod("getInstanceOrNull");
                getRenderSectionManager = rendererClass.getMethod("getRenderSectionManager");
                getVisibleChunkCount = rendererClass.getMethod("getVisibleChunkCount");
                isTerrainRenderComplete = rendererClass.getMethod("isTerrainRenderComplete");
                Class<?> sectionManagerClass = getRenderSectionManager.getReturnType();
                updateChunks = sectionManagerClass.getMethod("updateChunks", boolean.class);
                uploadChunks = sectionManagerClass.getMethod("uploadChunks");
                // Celeritas only allows GPU access between these, which Angelica calls around its own rendering
                Class<?> renderDeviceClass = Class.forName(RENDER_DEVICE);
                enterManagedCode = renderDeviceClass.getMethod("enterManagedCode");
                exitManagedCode = renderDeviceClass.getMethod("exitManagedCode");
                available = true;
            } catch (ClassNotFoundException e) {
                // Angelica 2.x is not installed
            } catch (ReflectiveOperationException | LinkageError e) {
                LOGGER.warn("Angelica found but its terrain renderer API is not as expected, "
                        + "the world may visibly load in during rendering:", e);
            }
        }
        return available;
    }

    private static void disable(Throwable t) {
        LOGGER.warn("Forcing Angelica terrain updates failed, disabling:", t);
        available = false;
    }

    private static Object renderer() throws ReflectiveOperationException {
        return getInstanceOrNull.invoke(null);
    }

    /**
     * @return {@code true} if Angelica 2.x's terrain renderer is in use
     */
    public static boolean isAvailable() {
        return init();
    }

    /**
     * Builds and uploads all chunk sections Celeritas has scheduled, blocking until done.
     * Must be called on the render thread, outside of Angelica's own rendering.
     */
    public static void buildPendingTerrain() {
        if (!init()) return;
        try {
            Object renderer = renderer();
            if (renderer == null) return;
            Object sectionManager = getRenderSectionManager.invoke(renderer);
            if (sectionManager == null) return;
            enterManagedCode.invoke(null);
            try {
                updateChunks.invoke(sectionManager, true);
                uploadChunks.invoke(sectionManager);
            } finally {
                exitManagedCode.invoke(null);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            disable(e);
        }
    }

    /**
     * @return The number of visible chunk sections, or -1 if unknown
     */
    public static int getVisibleChunkCount() {
        if (!init()) return -1;
        try {
            Object renderer = renderer();
            return renderer == null ? -1 : (Integer) getVisibleChunkCount.invoke(renderer);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            disable(e);
            return -1;
        }
    }

    /**
     * @return Whether Celeritas has no more chunk builds queued, {@code true} if unknown
     */
    public static boolean isTerrainRenderComplete() {
        if (!init()) return true;
        try {
            Object renderer = renderer();
            return renderer == null || (Boolean) isTerrainRenderComplete.invoke(renderer);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            disable(e);
            return true;
        }
    }
}
