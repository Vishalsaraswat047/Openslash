package app.slash.mobile.automation;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * One captured screen: a compact text tree identical in shape to the
 * DroidPod format the TS parser in @ride/mobile-execution consumes.
 *
 *   screen: package=… screen_on=true is_locked=false truncated=false nodes=N
 *   windows: app <pkg> "<title>" [l,t,r,b] active
 *   [7001] LinearLayout "Search settings" #search_action_bar click [41,112,1039,297]
 *
 * node_id = generation*1000 + index, valid ONLY for the latest capture.
 * Hint text is reported as hint=, never as content. Password values are
 * never included (only the password flag).
 */
public final class ScreenSnapshot {

    public static final class NodeSnap {
        public int id;
        public AccessibilityNodeInfo node; // live ref, revalidated on use
        public String cls = "";
        public String text = "";
        public String desc = "";
        public String hint = "";
        public String resId = "";
        public final List<String> flags = new ArrayList<>();
        public final Rect bounds = new Rect();
        public boolean password;
        public String fingerprint = ""; // cls|resId|bounds|textHash, for stale checks

        public String toLine() {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(id).append("] ").append(cls);
            if (!text.isEmpty()) sb.append(" \"").append(escape(text)).append('"');
            if (!desc.isEmpty()) sb.append(" desc=\"").append(escape(desc)).append('"');
            if (!hint.isEmpty()) sb.append(" hint=\"").append(escape(hint)).append('"');
            if (!resId.isEmpty()) sb.append(" #").append(resId);
            for (String f : flags) sb.append(' ').append(f);
            if (password) sb.append(" password");
            sb.append(" [")
              .append(bounds.left).append(',').append(bounds.top).append(',')
              .append(bounds.right).append(',').append(bounds.bottom).append(']');
            return sb.toString();
        }
    }

    public int generation;
    public String foregroundPackage = "";
    public boolean screenOn;
    public boolean locked;
    public boolean truncated;
    public final List<NodeSnap> nodes = new ArrayList<>();
    public final List<String> windows = new ArrayList<>();

    public NodeSnap byId(int id) {
        for (NodeSnap n : nodes) if (n.id == id) return n;
        return null;
    }

    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("screen: package=").append(foregroundPackage)
          .append(" screen_on=").append(screenOn)
          .append(" is_locked=").append(locked)
          .append(" truncated=").append(truncated)
          .append(" nodes=").append(nodes.size());
        if (!windows.isEmpty()) sb.append("\nwindows: ").append(String.join(" | ", windows));
        for (NodeSnap n : nodes) sb.append('\n').append(n.toLine());
        return sb.toString();
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"");
    }

    static String shortClass(String fqcn) {
        int i = fqcn.lastIndexOf('.');
        return i >= 0 ? fqcn.substring(i + 1) : fqcn;
    }
}
