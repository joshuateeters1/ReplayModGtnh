package com.replaymod.extras.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.common.base.Optional;
import com.replaymod.replaystudio.replay.ReplayFile;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * What an AgentBridge agent was doing, read from the agentbridge.json entry its recorder writes into the .mcpr: events
 * (goal, action with target, skill, work order, quest done, note, death), each stamped with replay time "t" in ms.
 * Everything is looked up by replay time, so seeking, rewinding and video rendering need no extra state.
 */
public class AgentTimeline {

    public static final class Event {
        public final int t;
        public final String kind;
        public final JsonObject data;

        Event(int t, String kind, JsonObject data) {
            this.t = t;
            this.kind = kind;
            this.data = data;
        }

        public String str(String key) {
            JsonElement e = data.get(key);
            return e == null || e.isJsonNull() ? null : e.isJsonPrimitive() ? e.getAsString() : e.toString();
        }
    }

    public final String agent;
    public final List<Event> events;

    private AgentTimeline(String agent, List<Event> events) {
        this.agent = agent;
        this.events = events;
    }

    /** The replay's timeline, or null if it has none (not an AgentBridge recording). */
    public static AgentTimeline load(ReplayFile file) {
        try {
            Optional<InputStream> in = file.get("agentbridge.json");
            if (!in.isPresent()) return null;
            JsonObject root;
            try (InputStreamReader r = new InputStreamReader(in.get(), StandardCharsets.UTF_8)) {
                root = new JsonParser().parse(r).getAsJsonObject();
            }
            List<Event> list = new ArrayList<>();
            JsonArray arr = root.getAsJsonArray("events");
            for (JsonElement el : arr) {
                JsonObject o = el.getAsJsonObject();
                list.add(new Event(o.get("t").getAsInt(), o.get("kind").getAsString(), o));
            }
            Collections.sort(list, (a, b) -> Integer.compare(a.t, b.t)); // stable: same-time events keep their order
            return new AgentTimeline(root.has("agent") ? root.get("agent").getAsString() : null, list);
        } catch (Exception e) {
            return null;
        }
    }

    /** Index of the last event at or before time t, or -1. */
    private int indexAt(int t) {
        int lo = 0, hi = events.size() - 1, best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (events.get(mid).t <= t) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /** The latest event of a kind at or before t, or null. */
    public Event latest(String kind, int t) {
        for (int i = indexAt(t); i >= 0; i--) {
            if (events.get(i).kind.equals(kind)) return events.get(i);
        }
        return null;
    }

    /** The first event of a kind after time t, or null. */
    public Event next(String kind, int t) {
        for (int i = indexAt(t) + 1; i < events.size(); i++) {
            if (events.get(i).kind.equals(kind)) return events.get(i);
        }
        return null;
    }

    /** The latest event of a kind at or before t, if no event of the closing kind came after it (still going). */
    public Event open(String kind, String closing, int t) {
        for (int i = indexAt(t); i >= 0; i--) {
            Event e = events.get(i);
            if (e.kind.equals(closing)) return null;
            if (e.kind.equals(kind)) return e;
        }
        return null;
    }

    /** Events of these kinds in (t - window, t], oldest first. */
    public List<Event> recent(int t, int window, String... kinds) {
        List<Event> out = new ArrayList<>();
        for (int i = indexAt(t); i >= 0 && events.get(i).t > t - window; i--) {
            for (String k : kinds) {
                if (events.get(i).kind.equals(k)) {
                    out.add(0, events.get(i));
                    break;
                }
            }
        }
        return out;
    }

    /** The latest note of one of these kinds_of_note (thinking, says, worker) at or before t, within a window. */
    public Event latestNote(int t, int window, String... noteKinds) {
        for (int i = indexAt(t); i >= 0 && events.get(i).t > t - window; i--) {
            Event e = events.get(i);
            if (!e.kind.equals("note")) continue;
            String k = e.str("kind_of_note");
            for (String want : noteKinds) if (want.equals(k)) return e;
        }
        return null;
    }
}
