package com.studio.jmeter.compare;

import com.studio.jmeter.beautify.Beautifier;
import com.studio.jmeter.beautify.FormatException;
import com.studio.jmeter.beautify.Json;
import com.studio.jmeter.compare.JmxCompare.Options;
import com.studio.jmeter.compare.JmxScript.Param;
import com.studio.jmeter.compare.JmxScript.SamplerDef;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds line-aligned side-by-side diff rows and section change flags
 * for comparing any Base Script sampler against any Compare Script sampler.
 * Variable/correlated values render in NORMAL color; only genuine additions (Green),
 * removals (Red), and hardcoded changes (Yellow/Amber) are highlighted.
 */
public final class JmxDiffBuilder {

    public enum LineHighlight {
        NORMAL,
        HEADER_SECTION,
        ADDED,
        REMOVED,
        CHANGED,
        CORRELATED
    }

    public static final class DiffRow {
        public final String leftText;
        public final String rightText;
        public final LineHighlight leftHighlight;
        public final LineHighlight rightHighlight;

        DiffRow(String leftText, LineHighlight leftHighlight, String rightText, LineHighlight rightHighlight) {
            this.leftText = leftText == null ? "" : leftText;
            this.rightText = rightText == null ? "" : rightText;
            this.leftHighlight = leftHighlight == null ? LineHighlight.NORMAL : leftHighlight;
            this.rightHighlight = rightHighlight == null ? LineHighlight.NORMAL : rightHighlight;
        }
    }

    public static final class PairDiff {
        public final SamplerDef s1;
        public final SamplerDef s2;
        public final boolean isNewSampler;
        public final boolean isRemovedSampler;
        public final boolean urlChanged;
        public final boolean paramsChanged;
        public final boolean headersChanged;
        public final boolean bodyChanged;
        public final List<DiffRow> rows;

        PairDiff(SamplerDef s1, SamplerDef s2, boolean isNewSampler, boolean isRemovedSampler,
                 boolean urlChanged, boolean paramsChanged, boolean headersChanged, boolean bodyChanged,
                 List<DiffRow> rows) {
            this.s1 = s1;
            this.s2 = s2;
            this.isNewSampler = isNewSampler;
            this.isRemovedSampler = isRemovedSampler;
            this.urlChanged = urlChanged;
            this.paramsChanged = paramsChanged;
            this.headersChanged = headersChanged;
            this.bodyChanged = bodyChanged;
            this.rows = Collections.unmodifiableList(rows);
        }

        public boolean hasAnyChange() {
            return isNewSampler || isRemovedSampler || urlChanged || paramsChanged || headersChanged || bodyChanged;
        }

        public String badgeSummary() {
            if (isNewSampler) return "New Sampler";
            if (isRemovedSampler) return "Removed in Compare Script";
            List<String> parts = new ArrayList<String>();
            if (urlChanged) parts.add("Method/Path");
            if (paramsChanged) parts.add("Params");
            if (headersChanged) parts.add("Headers");
            if (bodyChanged) parts.add("Payload");
            if (parts.isEmpty()) return "Same";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(parts.get(i));
            }
            return sb.toString();
        }
    }

    private JmxDiffBuilder() { }

    public static PairDiff buildDiff(SamplerDef s1, SamplerDef s2, Options opts) {
        Options o = opts != null ? opts : new Options();
        List<DiffRow> rows = new ArrayList<DiffRow>();

        if (s1 == null && s2 == null) {
            return new PairDiff(null, null, false, false, false, false, false, false, rows);
        }

        if (s1 == null) {
            rows.add(new DiffRow("(Not present in Base Script)", LineHighlight.NORMAL, "+ NEW SAMPLER IN Compare Script", LineHighlight.ADDED));
            appendSingleSide(rows, s2, false);
            return new PairDiff(null, s2, true, false, false, false, false, false, rows);
        }

        if (s2 == null) {
            rows.add(new DiffRow("- ONLY IN Base Script (Removed in Compare Script)", LineHighlight.REMOVED, "(Not present in Compare Script)", LineHighlight.NORMAL));
            appendSingleSide(rows, s1, true);
            return new PairDiff(s1, null, false, true, false, false, false, false, rows);
        }

        rows.add(new DiffRow("=== SAMPLER ===", LineHighlight.HEADER_SECTION, "=== SAMPLER ===", LineHighlight.HEADER_SECTION));
        rows.add(new DiffRow("Name:   " + s1.name, LineHighlight.NORMAL, "Name:   " + s2.name, LineHighlight.NORMAL));
        rows.add(new DiffRow("Group:  " + s1.threadGroup + " / " + s1.transaction, LineHighlight.NORMAL,
                "Group:  " + s2.threadGroup + " / " + s2.transaction, LineHighlight.NORMAL));

        // 1. Method, URL (host) & Path (correlated ${var} segments render NORMAL, NOT highlighted)
        rows.add(new DiffRow("", LineHighlight.NORMAL, "", LineHighlight.NORMAL));
        rows.add(new DiffRow("=== METHOD & PATH ===", LineHighlight.HEADER_SECTION, "=== METHOD & PATH ===", LineHighlight.HEADER_SECTION));

        boolean methodDiff = !s1.method.equalsIgnoreCase(s2.method);
        boolean protoDiff = !eqIgnoreCase(s1.protocol, s2.protocol) && !isCorrelatedPair(s1.protocol, s2.protocol, o);
        boolean domDiff = !eqIgnoreCase(s1.domain, s2.domain) && !isCorrelatedPair(s1.domain, s2.domain, o);
        boolean portDiff = !isDefaultPortEquiv(s1.protocol, s1.port, s2.protocol, s2.port)
                && !isCorrelatedPair(s1.port, s2.port, o);

        String bp1 = normPath(s1.basePath);
        String bp2 = normPath(s2.basePath);
        boolean pathDiff = !bp1.equals(bp2) && !isCorrelatedPath(bp1, bp2, o);

        boolean hostDiff = protoDiff || domDiff || portDiff;
        boolean urlChanged = methodDiff || hostDiff || pathDiff;

        rows.add(new DiffRow("Method: " + s1.method, methodDiff ? LineHighlight.CHANGED : LineHighlight.NORMAL,
                "Method: " + s2.method, methodDiff ? LineHighlight.CHANGED : LineHighlight.NORMAL));

        String host1 = formatHost(s1);
        String host2 = formatHost(s2);
        if (!host1.isEmpty() || !host2.isEmpty()) {
            rows.add(new DiffRow("Host:   " + host1, hostDiff ? LineHighlight.CHANGED : LineHighlight.NORMAL,
                    "Host:   " + host2, hostDiff ? LineHighlight.CHANGED : LineHighlight.NORMAL));
        }
        String pDisplay1 = s1.rawPath.isEmpty() ? "/" : s1.rawPath;
        String pDisplay2 = s2.rawPath.isEmpty() ? "/" : s2.rawPath;
        rows.add(new DiffRow("Path:   " + pDisplay1, pathDiff ? LineHighlight.CHANGED : LineHighlight.NORMAL,
                "Path:   " + pDisplay2, pathDiff ? LineHighlight.CHANGED : LineHighlight.NORMAL));

        // 2. Parameters (query + form)
        boolean paramsChanged = false;
        if (!s1.params.isEmpty() || !s2.params.isEmpty()) {
            rows.add(new DiffRow("", LineHighlight.NORMAL, "", LineHighlight.NORMAL));
            rows.add(new DiffRow("=== PARAMETERS ===", LineHighlight.HEADER_SECTION, "=== PARAMETERS ===", LineHighlight.HEADER_SECTION));
            Map<String, List<Param>> m1 = groupParams(s1.params);
            Map<String, List<Param>> m2 = groupParams(s2.params);

            for (Map.Entry<String, List<Param>> e : m2.entrySet()) {
                String k = e.getKey();
                List<Param> l2 = e.getValue();
                List<Param> l1 = m1.get(k);
                int max = Math.max(l1 != null ? l1.size() : 0, l2.size());
                for (int i = 0; i < max; i++) {
                    Param p1 = (l1 != null && i < l1.size()) ? l1.get(i) : null;
                    Param p2 = i < l2.size() ? l2.get(i) : null;
                    if (p1 == null && p2 != null) {
                        paramsChanged = true;
                        rows.add(new DiffRow("", LineHighlight.NORMAL, "+ " + k + " = " + p2.value, LineHighlight.ADDED));
                    } else if (p1 != null && p2 == null) {
                        paramsChanged = true;
                        rows.add(new DiffRow("- " + k + " = " + p1.value, LineHighlight.REMOVED, "", LineHighlight.NORMAL));
                    } else if (p1 != null && p2 != null) {
                        LineHighlight hl = classifyScalar(p1.value, p2.value, o);
                        if (hl == LineHighlight.CHANGED) paramsChanged = true;
                        rows.add(new DiffRow("  " + k + " = " + p1.value, hl, "  " + k + " = " + p2.value, hl));
                    }
                }
            }
            for (Map.Entry<String, List<Param>> e : m1.entrySet()) {
                if (!m2.containsKey(e.getKey())) {
                    paramsChanged = true;
                    for (Param p1 : e.getValue()) {
                        rows.add(new DiffRow("- " + e.getKey() + " = " + p1.value, LineHighlight.REMOVED, "", LineHighlight.NORMAL));
                    }
                }
            }
        }

        // 3. Headers (honors ignoreVolatileHeaders so UI matches JmxCompare engine)
        boolean headersChanged = false;
        Map<String, String[]> h1 = normHeaders(s1.headers, o.ignoreVolatileHeaders);
        Map<String, String[]> h2 = normHeaders(s2.headers, o.ignoreVolatileHeaders);
        if (!h1.isEmpty() || !h2.isEmpty()) {
            rows.add(new DiffRow("", LineHighlight.NORMAL, "", LineHighlight.NORMAL));
            rows.add(new DiffRow("=== HEADERS ===", LineHighlight.HEADER_SECTION, "=== HEADERS ===", LineHighlight.HEADER_SECTION));
            for (Map.Entry<String, String[]> e : h2.entrySet()) {
                String lk = e.getKey();
                String[] v2 = e.getValue();
                String[] v1 = h1.get(lk);
                if (v1 == null) {
                    headersChanged = true;
                    rows.add(new DiffRow("", LineHighlight.NORMAL, "+ " + v2[0] + ": " + v2[1], LineHighlight.ADDED));
                } else {
                    LineHighlight hl = classifyScalar(v1[1], v2[1], o);
                    if (hl == LineHighlight.CHANGED) headersChanged = true;
                    rows.add(new DiffRow("  " + v1[0] + ": " + v1[1], hl, "  " + v2[0] + ": " + v2[1], hl));
                }
            }
            for (Map.Entry<String, String[]> e : h1.entrySet()) {
                if (!h2.containsKey(e.getKey())) {
                    headersChanged = true;
                    String[] v1 = e.getValue();
                    rows.add(new DiffRow("- " + v1[0] + ": " + v1[1], LineHighlight.REMOVED, "", LineHighlight.NORMAL));
                }
            }
        }

        // 4. Payload / Body (JSON, XML, GraphQL, or raw text)
        boolean bodyChanged = false;
        String b1 = s1.bodyRaw == null ? "" : s1.bodyRaw.trim();
        String b2 = s2.bodyRaw == null ? "" : s2.bodyRaw.trim();
        if (!b1.isEmpty() || !b2.isEmpty()) {
            rows.add(new DiffRow("", LineHighlight.NORMAL, "", LineHighlight.NORMAL));
            rows.add(new DiffRow("=== PAYLOAD ===", LineHighlight.HEADER_SECTION, "=== PAYLOAD ===", LineHighlight.HEADER_SECTION));
            bodyChanged = appendPayloadDiff(rows, b1, b2, o);
        }

        return new PairDiff(s1, s2, false, false, urlChanged, paramsChanged, headersChanged, bodyChanged, rows);
    }

    private static boolean appendPayloadDiff(List<DiffRow> rows, String b1, String b2, Options o) {
        if (b1.isEmpty() && !b2.isEmpty()) {
            for (String line : prettyBody(b2).split("\\r?\\n", -1)) {
                rows.add(new DiffRow("", LineHighlight.NORMAL, "+ " + line, LineHighlight.ADDED));
            }
            return true;
        }
        if (!b1.isEmpty() && b2.isEmpty()) {
            for (String line : prettyBody(b1).split("\\r?\\n", -1)) {
                rows.add(new DiffRow("- " + line, LineHighlight.REMOVED, "", LineHighlight.NORMAL));
            }
            return true;
        }
        if ((b1.startsWith("{") || b1.startsWith("[")) && (b2.startsWith("{") || b2.startsWith("["))) {
            try {
                Json.Node n1 = Json.parse(b1);
                Json.Node n2 = Json.parse(b2);
                boolean[] changed = {false};
                appendJsonNodeDiff(rows, n1, b1, n2, b2, null, 0, o, changed);
                return changed[0];
            } catch (FormatException ignore) {
                // Fall back to line-aligned XML/GraphQL/text diff below
            }
        }
        return appendLcsLineDiff(rows, prettyBody(b1), prettyBody(b2), o);
    }

    private static void appendJsonNodeDiff(List<DiffRow> rows,
            Json.Node n1, String t1, Json.Node n2, String t2,
            String keyLabel, int indent, Options o, boolean[] changed) {
        String pad = spaces(indent * 2);
        String keyPrefix = keyLabel != null ? "\"" + keyLabel + "\": " : "";

        if (n1 != null && n2 != null && n1.type == Json.Type.OBJECT && n2.type == Json.Type.OBJECT) {
            rows.add(new DiffRow(pad + keyPrefix + "{", LineHighlight.NORMAL, pad + keyPrefix + "{", LineHighlight.NORMAL));
            Map<String, Json.Node> m1 = new LinkedHashMap<String, Json.Node>();
            Map<String, Json.Node> m2 = new LinkedHashMap<String, Json.Node>();
            for (Json.Node ch : n1.children) m1.put(ch.key, ch);
            for (Json.Node ch : n2.children) m2.put(ch.key, ch);

            for (Map.Entry<String, Json.Node> e : m2.entrySet()) {
                String k = e.getKey();
                Json.Node c2 = e.getValue();
                Json.Node c1 = m1.get(k);
                if (c1 == null) {
                    changed[0] = true;
                    appendSingleJsonSubtree(rows, k, c2, t2, indent + 1, false);
                } else {
                    appendJsonNodeDiff(rows, c1, t1, c2, t2, k, indent + 1, o, changed);
                }
            }
            for (Map.Entry<String, Json.Node> e : m1.entrySet()) {
                if (!m2.containsKey(e.getKey())) {
                    changed[0] = true;
                    appendSingleJsonSubtree(rows, e.getKey(), e.getValue(), t1, indent + 1, true);
                }
            }
            rows.add(new DiffRow(pad + "}", LineHighlight.NORMAL, pad + "}", LineHighlight.NORMAL));
            return;
        }

        if (n1 != null && n2 != null && n1.type == Json.Type.ARRAY && n2.type == Json.Type.ARRAY) {
            rows.add(new DiffRow(pad + keyPrefix + "[", LineHighlight.NORMAL, pad + keyPrefix + "[", LineHighlight.NORMAL));
            int min = Math.min(n1.children.size(), n2.children.size());
            for (int i = 0; i < min; i++) {
                appendJsonNodeDiff(rows, n1.children.get(i), t1, n2.children.get(i), t2, null, indent + 1, o, changed);
            }
            for (int i = min; i < n2.children.size(); i++) {
                changed[0] = true;
                appendSingleJsonSubtree(rows, null, n2.children.get(i), t2, indent + 1, false);
            }
            for (int i = min; i < n1.children.size(); i++) {
                changed[0] = true;
                appendSingleJsonSubtree(rows, null, n1.children.get(i), t1, indent + 1, true);
            }
            rows.add(new DiffRow(pad + "]", LineHighlight.NORMAL, pad + "]", LineHighlight.NORMAL));
            return;
        }

        if (n1 == null && n2 != null) {
            changed[0] = true;
            appendSingleJsonSubtree(rows, keyLabel, n2, t2, indent, false);
            return;
        }
        if (n1 != null && n2 == null) {
            changed[0] = true;
            appendSingleJsonSubtree(rows, keyLabel, n1, t1, indent, true);
            return;
        }

        String raw1 = t1.substring(n1.start, n1.end);
        String raw2 = t2.substring(n2.start, n2.end);
        String unq1 = unquoteJson(n1, t1);
        String unq2 = unquoteJson(n2, t2);
        LineHighlight hl;
        if ("query".equals(keyLabel) && JmxCompare.looksLikeGraphQl(unq1) && JmxCompare.looksLikeGraphQl(unq2)) {
            String nu1 = JmxCompare.normalizeGraphQlText(unq1);
            String nu2 = JmxCompare.normalizeGraphQlText(unq2);
            hl = classifyScalar(nu1, nu2, o);
        } else {
            hl = classifyScalar(unq1, unq2, o);
        }
        if (hl == LineHighlight.CHANGED) changed[0] = true;
        rows.add(new DiffRow(pad + keyPrefix + raw1, hl, pad + keyPrefix + raw2, hl));
    }

    private static void appendSingleJsonSubtree(List<DiffRow> rows, String keyLabel, Json.Node node,
            String text, int indent, boolean isLeft) {
        String pad = spaces(indent * 2);
        String keyPrefix = keyLabel != null ? "\"" + keyLabel + "\": " : "";
        String sub = text.substring(node.start, node.end);
        String pretty;
        try {
            pretty = Json.beautify(sub, "  ");
        } catch (Exception ex) {
            pretty = sub;
        }
        String[] lines = pretty.split("\\r?\\n", -1);
        LineHighlight hl = isLeft ? LineHighlight.REMOVED : LineHighlight.ADDED;
        String sign = isLeft ? "- " : "+ ";
        for (int i = 0; i < lines.length; i++) {
            String textLine = pad + sign + (i == 0 ? keyPrefix : "") + lines[i];
            if (isLeft) {
                rows.add(new DiffRow(textLine, hl, "", LineHighlight.NORMAL));
            } else {
                rows.add(new DiffRow("", LineHighlight.NORMAL, textLine, hl));
            }
        }
    }

    private static boolean appendLcsLineDiff(List<DiffRow> rows, String formatted1, String formatted2, Options o) {
        String[] lines1 = formatted1.isEmpty() ? new String[0] : formatted1.split("\\r?\\n", -1);
        String[] lines2 = formatted2.isEmpty() ? new String[0] : formatted2.split("\\r?\\n", -1);
        int n = lines1.length;
        int m = lines2.length;
        int[][] dp = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                if (linesEquivalent(lines1[i], lines2[j], o)) {
                    dp[i][j] = 1 + dp[i + 1][j + 1];
                } else {
                    dp[i][j] = Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
        }

        boolean anyChanged = false;
        int i = 0, j = 0;
        List<String> pendingLeft = new ArrayList<String>();
        List<String> pendingRight = new ArrayList<String>();
        while (i < n || j < m) {
            if (i < n && j < m && linesEquivalent(lines1[i], lines2[j], o)) {
                if (flushPendingLines(rows, pendingLeft, pendingRight, o)) anyChanged = true;
                rows.add(new DiffRow("  " + lines1[i], LineHighlight.NORMAL, "  " + lines2[j], LineHighlight.NORMAL));
                i++;
                j++;
            } else if (j < m && (i == n || dp[i][j + 1] >= dp[i + 1][j])) {
                pendingRight.add(lines2[j++]);
            } else {
                pendingLeft.add(lines1[i++]);
            }
        }
        if (flushPendingLines(rows, pendingLeft, pendingRight, o)) anyChanged = true;
        return anyChanged;
    }

    private static boolean flushPendingLines(List<DiffRow> rows, List<String> left, List<String> right, Options o) {
        boolean anyChanged = false;
        int common = Math.min(left.size(), right.size());
        for (int k = 0; k < common; k++) {
            LineHighlight hl = classifyScalar(left.get(k).trim(), right.get(k).trim(), o);
            if (hl == LineHighlight.CHANGED) anyChanged = true;
            rows.add(new DiffRow("  " + left.get(k), hl, "  " + right.get(k), hl));
        }
        for (int k = common; k < right.size(); k++) {
            anyChanged = true;
            rows.add(new DiffRow("", LineHighlight.NORMAL, "+ " + right.get(k), LineHighlight.ADDED));
        }
        for (int k = common; k < left.size(); k++) {
            anyChanged = true;
            rows.add(new DiffRow("- " + left.get(k), LineHighlight.REMOVED, "", LineHighlight.NORMAL));
        }
        left.clear();
        right.clear();
        return anyChanged;
    }

    private static boolean linesEquivalent(String a, String b, Options o) {
        String ta = a.trim();
        String tb = b.trim();
        if (ta.equals(tb)) return true;
        return o != null && o.skipCorrelated && isCorrelatedPair(ta, tb, o);
    }

    private static void appendSingleSide(List<DiffRow> rows, SamplerDef s, boolean onLeft) {
        LineHighlight hl = onLeft ? LineHighlight.REMOVED : LineHighlight.ADDED;
        List<String> lines = new ArrayList<String>();
        lines.add("Name:   " + s.name);
        lines.add("Group:  " + s.threadGroup + " / " + s.transaction);
        lines.add("Method: " + s.method);
        String host = formatHost(s);
        if (!host.isEmpty()) lines.add("Host:   " + host);
        lines.add("Path:   " + (s.rawPath.isEmpty() ? "/" : s.rawPath));
        if (!s.params.isEmpty()) {
            lines.add("");
            lines.add("=== PARAMETERS ===");
            for (Param p : s.params) {
                lines.add("  " + p.name + " = " + p.value + (p.fromPath ? " [path]" : ""));
            }
        }
        if (!s.headers.isEmpty()) {
            lines.add("");
            lines.add("=== HEADERS ===");
            for (Map.Entry<String, String> h : s.headers.entrySet()) {
                lines.add("  " + h.getKey() + ": " + h.getValue());
            }
        }
        String b = prettyBody(s.bodyRaw);
        if (!b.isEmpty()) {
            lines.add("");
            lines.add("=== PAYLOAD ===");
            for (String bl : b.split("\\r?\\n", -1)) {
                lines.add("  " + bl);
            }
        }
        for (String line : lines) {
            LineHighlight lh = line.startsWith("===") ? LineHighlight.HEADER_SECTION : hl;
            if (onLeft) {
                rows.add(new DiffRow(line, lh, "", LineHighlight.NORMAL));
            } else {
                rows.add(new DiffRow("", LineHighlight.NORMAL, line, lh));
            }
        }
    }

    static String formatHost(SamplerDef s) {
        if (s == null) return "";
        if (s.domain.isEmpty() && s.protocol.isEmpty() && s.port.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        if (!s.protocol.isEmpty()) sb.append(s.protocol).append("://");
        sb.append(s.domain);
        if (!s.port.isEmpty()) sb.append(':').append(s.port);
        return sb.toString();
    }

    static String formatEndpoint(SamplerDef s) {
        if (s == null) return "";
        if (s.rawPath.contains("://")) return s.method + " " + s.rawPath;
        StringBuilder sb = new StringBuilder(s.method).append(' ');
        String host = formatHost(s);
        sb.append(host);
        if (!s.rawPath.isEmpty()) {
            if (!s.rawPath.startsWith("/") && !s.domain.isEmpty()) sb.append('/');
            sb.append(s.rawPath);
        } else if (s.domain.isEmpty()) {
            sb.append('/');
        }
        return sb.toString();
    }

    private static LineHighlight classifyScalar(String v1, String v2, Options o) {
        String a = v1 == null ? "" : v1;
        String b = v2 == null ? "" : v2;
        if (a.equals(b)) return LineHighlight.NORMAL;
        if (isCorrelatedPair(a, b, o)) return LineHighlight.NORMAL;
        return LineHighlight.CHANGED;
    }

    private static boolean isCorrelatedPath(String p1, String p2, Options o) {
        if (o == null || !o.skipCorrelated) return false;
        if (JmxCompare.containsExpr(p1) && JmxCompare.matchTemplate(p1, p2, true) != null) return true;
        return JmxCompare.containsExpr(p2) && JmxCompare.matchTemplate(p2, p1, true) != null;
    }

    private static boolean isCorrelatedPair(String a, String b, Options o) {
        if (o == null || !o.skipCorrelated) return false;
        String s1 = a == null ? "" : a;
        String s2 = b == null ? "" : b;
        if (JmxCompare.containsExpr(s1) && JmxCompare.matchTemplate(s1, s2, false) != null) {
            return true;
        }
        return JmxCompare.containsExpr(s2) && JmxCompare.matchTemplate(s2, s1, false) != null;
    }

    private static boolean isDefaultPortEquiv(String ep, String ePort, String rp, String rPort) {
        String a = ePort == null ? "" : ePort.trim();
        String b = rPort == null ? "" : rPort.trim();
        if (a.equals(b)) return true;
        String proto = !ep.isEmpty() ? ep.toLowerCase(Locale.ROOT) : rp.toLowerCase(Locale.ROOT);
        if ("http".equals(proto) && ((a.isEmpty() && "80".equals(b)) || ("80".equals(a) && b.isEmpty()))) return true;
        if ("https".equals(proto) && ((a.isEmpty() && "443".equals(b)) || ("443".equals(a) && b.isEmpty()))) return true;
        return false;
    }

    private static Map<String, List<Param>> groupParams(List<Param> params) {
        Map<String, List<Param>> m = new LinkedHashMap<String, List<Param>>();
        for (Param p : params) {
            List<Param> l = m.get(p.name);
            if (l == null) {
                l = new ArrayList<Param>();
                m.put(p.name, l);
            }
            l.add(p);
        }
        return m;
    }

    private static Map<String, String[]> normHeaders(Map<String, String> headers, boolean ignoreVolatile) {
        Map<String, String[]> m = new LinkedHashMap<String, String[]>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey().trim();
            if (k.isEmpty()) continue;
            if (ignoreVolatile && JmxCompare.isVolatileHeader(k)) continue;
            m.put(k.toLowerCase(Locale.ROOT), new String[]{k, e.getValue() == null ? "" : e.getValue()});
        }
        return m;
    }

    private static String unquoteJson(Json.Node n, String text) {
        if (n.type == Json.Type.STRING && n.end - n.start >= 2) {
            return text.substring(n.start + 1, n.end - 1);
        }
        return text.substring(n.start, n.end);
    }

    private static String prettyBody(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        try {
            if (t.startsWith("{") || t.startsWith("[")) {
                return Beautifier.beautify(t, Beautifier.Language.JSON);
            }
            if (t.startsWith("<")) {
                return Beautifier.beautify(t, Beautifier.Language.XML);
            }
        } catch (Exception ignore) { }
        return t;
    }

    private static String normPath(String p) {
        if (p == null) return "/";
        String t = p.trim();
        if (t.isEmpty()) return "/";
        if (t.length() > 1 && t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private static String spaces(int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) sb.append(' ');
        return sb.toString();
    }

    private static boolean eqIgnoreCase(String a, String b) {
        return (a == null ? "" : a).equalsIgnoreCase(b == null ? "" : b);
    }
}
