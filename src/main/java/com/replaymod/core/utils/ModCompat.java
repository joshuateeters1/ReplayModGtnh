package com.replaymod.core.utils;

import com.replaymod.replaystudio.data.ModInfo;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.common.registry.GameData;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ModCompat {
    @SuppressWarnings("unchecked")
    public static Collection<ModInfo> getInstalledNetworkMods() {
        Map<String, ModContainer> ignoreCaseMap = Loader.instance().getModList().stream()
                .collect(Collectors.toMap(m -> m.getModId().toLowerCase(), Function.identity()));
        return Stream.concat(
                ((Set<String>) GameData.getBlockRegistry().getKeys()).stream(),
                ((Set<String>) GameData.getItemRegistry().getKeys()).stream()
        ).map(ModCompat::getResourceDomain).filter(s -> !s.equals("minecraft")).distinct()
                .map(String::toLowerCase).map(ignoreCaseMap::get).filter(mod -> mod != null)
                .map(mod -> new ModInfo(mod.getModId(), mod.getName(), mod.getVersion()))
                .collect(Collectors.toList());
    }

    private static String getResourceDomain(String name) {
        if (!name.contains(":")) return null; // Still using old names without namespace, can't do anything, ignore
        return name.split(":", 2)[0];
    }

    /** On the server only, and nothing in a replay needs them: AgentBridge recordings list every mod the server had. */
    private static final Set<String> SERVER_ONLY = new HashSet<>(
            Arrays.asList("agentbridge", "JourneyMapServer", "Morpheus"));

    /** Loaded here, but without blocks or items of its own: its version can't break a replay. */
    private static boolean isLoadedWithoutContent(String id) {
        return Loader.instance().getActiveModList().stream().anyMatch(m -> m.getModId().equals(id));
    }

    private static boolean isDisplayVersion(ModInfo required) {
        return Loader.instance().getActiveModList().stream().anyMatch(m -> m.getModId().equals(required.getId())
                && Objects.equals(m.getDisplayVersion(), required.getVersion()));
    }

    public static final class ModInfoDifference {
        private final Set<ModInfo> missing = new HashSet<>();
        private final Map<ModInfo, String> differing = new HashMap<>();
        public ModInfoDifference(Collection<ModInfo> requiredList) {
            Collection<ModInfo> installedList = getInstalledNetworkMods();
            REQUIRED:
            for (ModInfo required : requiredList) {
                for (ModInfo installed : installedList) {
                    if (required.getId().equals(installed.getId())) {
                        // Mod is installed, check if versions match
                        if (Objects.equals(required.getVersion(), installed.getVersion()) || isDisplayVersion(required)) {
                            // Mod found and version match
                            continue REQUIRED;
                        } else {
                            // Mod found but versions don't match
                            differing.put(required, installed.getVersion());
                            continue REQUIRED;
                        }
                    }
                }
                if (SERVER_ONLY.contains(required.getId()) || isLoadedWithoutContent(required.getId())) continue;
                // Mod no longer installed
                missing.add(required);
            }
        }

        public Set<ModInfo> getMissing() {
            return Collections.unmodifiableSet(missing);
        }

        public Map<ModInfo, String> getDiffering() {
            return Collections.unmodifiableMap(differing);
        }
    }
}
