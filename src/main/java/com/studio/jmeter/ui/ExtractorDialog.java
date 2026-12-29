package com.studio.jmeter.ui;

import com.studio.jmeter.beautify.FormatException;
import com.studio.jmeter.beautify.Json;
import com.studio.jmeter.beautify.XPathBuilder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.StringReader;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.apache.jmeter.gui.GuiPackage;
import org.apache.jmeter.gui.tree.JMeterTreeNode;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.TestElement;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * UI based correlation: select a value in a response (or search from a request body)
 * and create the matching extractor (JSON, Regular Expression, XPath or Boundary)
 * on the auto-detected sampler that produced the response.
 */
final class ExtractorDialog extends JDialog {
    private enum Type {
        JSON("JSON Extractor  (JSONPath)"), REGEX("Regular Expression Extractor"), XPATH("XPath Extractor"), BOUNDARY("Boundary Extractor  (left / right text)");
        final String label;
        Type(String l) { label = l; }
        @Override public String toString() { return label; }
    }

    private static final String[][] APPLY = {{"Body", "false"}, {"Body (unescaped)", "unescaped"}, {"Response headers", "true"},
        {"Request headers", "request_headers"}, {"URL", "URL"}, {"Response code", "code"}, {"Response message", "message"}};

    private final String text;
    private final int s, e;
    private final int effS, effE;
    private final boolean isFullJsonNode;
    private final String selectedValue;
    private final JMeterTreeNode originNode;

    private final JMeterTreeNode targetNode;
    private final JTextField samplerDisplay = new JTextField(24);
    private final JComboBox<Type> type = new JComboBox<Type>(Type.values());
    private final JTextField var = new JTextField(24), def = new JTextField(24), right = new JTextField(24);
    private final JComboBox<String> expr = new JComboBox<String>();
    private final JComboBox<String> applyTo = new JComboBox<String>();
    private final JSpinner match = new JSpinner(new SpinnerNumberModel(1, -1, 9999, 1));
    private final JLabel exprLabel = new JLabel(), rightLabel = new JLabel("Right boundary:");
    private final JTextArea validationLog = new JTextArea(4, 48);
    private boolean hasValidated;
    private boolean lastEvalUsedRepairedJson;
    private final java.util.concurrent.atomic.AtomicLong evalGen = new java.util.concurrent.atomic.AtomicLong();
    private Json.Node jsonNode;
    private RepairedJson locatedRep;
    private int origNodeStart = -1, origNodeEnd = -1, origKeyStart = -1, origKeyEnd = -1;
    private String[] xp;

    static void open(JTextComponent c, int s, int e) {
        SampleResult sr = CorrelationSupport.findSelectedSampleResult(c);
        String txt = c.getText();
        boolean inHdr = sr != null && txt != null && !txt.isEmpty()
                && txt.equals(sr.getResponseHeaders()) && !txt.equals(sr.getResponseDataAsString());
        new ExtractorDialog(c, txt, s, e, sr, inHdr, null, null).setVisible(true);
    }

    static void openFromBodySearch(JTextComponent origin, JMeterTreeNode originNode, int originS, int originE,
            String selText, CorrelationSupport.ResponseHit hit) {
        new ExtractorDialog(origin, hit.responseText, hit.start, hit.end, hit.sampleResult, hit.inHeaders,
                originNode, selText).setVisible(true);
    }

    private ExtractorDialog(Component anchor, String responseText, int s, int e, SampleResult sr, boolean inHeaders,
            JMeterTreeNode originNode, String explicitValue) {
        super(SwingUtilities.getWindowAncestor(anchor) instanceof Window ? SwingUtilities.getWindowAncestor(anchor) : Gui.frame(),
                "Studio - Create Extractor (Correlation)", ModalityType.APPLICATION_MODAL);
        this.text = responseText == null ? "" : responseText;
        this.s = Math.max(0, Math.min(s, this.text.length()));
        this.e = Math.max(this.s, Math.min(e, this.text.length()));
        this.originNode = originNode;

        LocatedJson located = locateJsonWithBounds(this.text, this.s, this.e);
        this.jsonNode = located != null ? located.node : null;
        if (located != null) {
            this.locatedRep = located.rep;
            this.origNodeStart = located.origStart;
            this.origNodeEnd = located.origEnd;
            this.origKeyStart = located.origKeyStart;
            this.origKeyEnd = located.origKeyEnd;
        }
        int[] eff = resolveEffectiveSpan(this.text, this.s, this.e, this.jsonNode,
                origNodeStart, origNodeEnd, origKeyStart, origKeyEnd);
        this.effS = eff[0];
        this.effE = eff[1];
        this.isFullJsonNode = eff[2] == 1;
        this.selectedValue = explicitValue != null ? explicitValue : this.text.substring(this.effS, this.effE);
        if (this.text.trim().startsWith("<")) xp = XPathBuilder.build(this.text, this.s);
        for (String[] a : APPLY) applyTo.addItem(a[0]);
        if (inHeaders) applyTo.setSelectedItem("Response headers");

        JMeterTreeNode cur = GuiPackage.getInstance() != null ? GuiPackage.getInstance().getCurrentNode() : null;
        CorrelationSupport.SamplerMatch matched = CorrelationSupport.matchSampler(sr, originNode != null ? originNode : cur);
        this.targetNode = matched.node;

        samplerDisplay.setText(matched.name);
        samplerDisplay.setEditable(false);
        if (!matched.reason.isEmpty()) {
            samplerDisplay.setToolTipText(matched.reason + (targetNode != null ? "  |  " + Gui.path(targetNode) : ""));
        }
        expr.setEditable(true);

        JPanel f = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(4, 4, 4, 4); g.anchor = GridBagConstraints.WEST; g.fill = GridBagConstraints.HORIZONTAL;
        int row = 0;
        row = line(f, g, row, new JLabel("Add extractor to sampler:"), samplerDisplay);
        row = line(f, g, row, new JLabel("Extractor type:"), type);
        row = line(f, g, row, new JLabel("Variable name:"), var);
        row = line(f, g, row, exprLabel, expr);
        row = line(f, g, row, rightLabel, right);
        row = line(f, g, row, new JLabel("Apply to:"), applyTo);
        row = line(f, g, row, new JLabel("Match No.  (1 = first, 0 = random, -1 = all):"), match);
        row = line(f, g, row, new JLabel("Default value:"), def);

        validationLog.setEditable(false);
        validationLog.setLineWrap(true);
        validationLog.setWrapStyleWord(true);
        validationLog.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        validationLog.setBackground(StudioUi.surfaceBackground());
        validationLog.setText("Click 'Validate Expression' to test the expression output.");
        JScrollPane logScroll = StudioUi.smoothScroll(validationLog);
        logScroll.setBorder(BorderFactory.createTitledBorder("Validation Output"));
        g.gridx = 0; g.gridy = row; g.gridwidth = 2; g.weightx = 1; g.weighty = 1; g.fill = GridBagConstraints.BOTH;
        f.add(logScroll, g);

        JButton validate = StudioUi.secondaryButton("Validate Expression");
        JButton ok = StudioUi.primaryButton("Create Extractor and Replace the variable");
        JButton cancel = StudioUi.secondaryButton("Cancel");
        validate.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent ev) { hasValidated = true; updateValidationLog(); }
        });
        ok.addActionListener(new ActionListener() { public void actionPerformed(ActionEvent ev) { create(); } });
        cancel.addActionListener(new ActionListener() { public void actionPerformed(ActionEvent ev) { dispose(); } });
        JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT, StudioUi.GAP, 2));
        b.add(validate); b.add(ok); b.add(cancel);

        JPanel root = new JPanel(new BorderLayout(StudioUi.GAP, StudioUi.GAP));
        root.setBorder(StudioUi.outerBorder());
        root.add(f, BorderLayout.CENTER); root.add(b, BorderLayout.SOUTH);
        setContentPane(root);
        setMinimumSize(new java.awt.Dimension(660, 480));
        pack();
        setLocationRelativeTo(anchor);

        type.setSelectedItem(jsonNode != null ? Type.JSON : xp != null ? Type.XPATH : Type.REGEX);
        applyType();
        type.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent ev) { applyType(); if (hasValidated) updateValidationLog(); }
        });
        expr.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent ev) { if (hasValidated) updateValidationLog(); }
        });
        match.addChangeListener(new ChangeListener() {
            @Override public void stateChanged(ChangeEvent ev) {
                hasValidated = true;
                updateValidationLog();
            }
        });
        var.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent ev) { def.setText(var.getText() + "_not_found"); }
            public void removeUpdate(DocumentEvent ev) { def.setText(var.getText() + "_not_found"); }
            public void changedUpdate(DocumentEvent ev) { }
        });
    }

    private static int line(JPanel p, GridBagConstraints g, int row, JLabel l, Component c) {
        g.gridx = 0; g.gridy = row; g.gridwidth = 1; g.weightx = 0; p.add(l, g);
        g.gridx = 1; g.weightx = 1; p.add(c, g);
        return row + 1;
    }

    private String selected() { return text.substring(effS, effE); }

    private String currentExpr() { Object o = expr.getEditor().getItem(); return o == null ? "" : o.toString().trim(); }

    // ------------------------------------------------------------ suggestions
    private static String ident(String raw) {
        String r = raw.replaceAll("[^A-Za-z0-9_]", "_").replaceAll("^_+|_+$", "");
        if (r.isEmpty()) return "value";
        return Character.isDigit(r.charAt(0)) ? "_" + r : r;
    }

    private String leftOf(int max) {
        String l = text.substring(Math.max(0, effS - max), effS);
        int nl = Math.max(l.lastIndexOf('\n'), l.lastIndexOf('\r'));
        return nl >= 0 ? l.substring(nl + 1) : l;
    }

    private String rightOf(int max) {
        String r = text.substring(effE, Math.min(text.length(), effE + max));
        int rn = r.indexOf('\r'), nn = r.indexOf('\n');
        int cut = rn >= 0 && nn >= 0 ? Math.min(rn, nn) : Math.max(rn, nn);
        return cut >= 0 ? r.substring(0, cut) : r;
    }

    private static String esc(String t) { return t.replaceAll("([\\\\.*+?^${}()|\\[\\]])", "\\\\$1"); }

    private String suggestJsonVarName() {
        if (jsonNode == null) return "value";
        if (jsonNode.key != null) return jsonNode.key;
        Json.Node p = jsonNode.parent;
        while (p != null) {
            if (p.key != null) return p.key + "_item";
            p = p.parent;
        }
        return "value";
    }

    private void applyType() {
        Type t = (Type) type.getSelectedItem();
        DefaultComboBoxModel<String> m = new DefaultComboBoxModel<String>();
        String suggestName = "value";
        right.setText("");
        boolean two = false, scopeOk = true;
        switch (t) {
            case JSON:
                exprLabel.setText("JSONPath expression:");
                if (jsonNode != null) {
                    m.addElement(jsonNode.path);
                    if (jsonNode.key != null) {
                        if (jsonNode.key.matches("[A-Za-z_][A-Za-z0-9_]*")) m.addElement("$.." + jsonNode.key);
                        else m.addElement("$..['" + jsonNode.key.replace("\\", "\\\\").replace("'", "\\'") + "']");
                    }
                    suggestName = suggestJsonVarName();
                } else m.addElement("$.");
                scopeOk = false;
                break;
            case XPATH:
                exprLabel.setText("XPath expression:");
                if (xp != null) { m.addElement(xp[0]); if (!xp[1].equals(xp[0])) m.addElement(xp[1]); suggestName = xp[0].replaceAll(".*/@?", "").replaceAll("\\[.*", ""); }
                else m.addElement("//");
                scopeOk = false;
                break;
            case BOUNDARY: {
                exprLabel.setText("Left boundary (text before the value):");
                String[] bounds = suggestBoundaries();
                m.addElement(bounds[0]);
                right.setText(bounds[1]);
                two = true;
                suggestName = isFullJsonNode ? suggestJsonVarName() : lastWord(bounds[0]);
                break;
            }
            default: {
                exprLabel.setText("Regular expression  (value = group 1):");
                String sel = selected(), lRaw = leftOf(24), rRaw = rightOf(24);
                String l = lRaw.replaceFirst("^[ \\t]+", "");
                if (l.isEmpty() && !lRaw.isEmpty()) l = lRaw;
                String r = rRaw;
                String lq = l.length() > 12 ? l.substring(l.length() - 12) : l, rq = r.length() > 12 ? r.substring(0, 12) : r;
                Set<String> opts = new LinkedHashSet<String>();
                String cap = sel.matches("-?\\d+") ? "(-?\\d+)" : "(.+?)";
                String innerKey = extractEscapedInnerJsonKey(lRaw);

                if (isFullJsonNode && jsonNode != null && jsonNode.key != null) {
                    String keyPat = buildJsonKeyRegex(jsonNode.key, jsonNode.type, sel);
                    String anchored = buildSiblingAnchoredRegex(keyPat);
                    if (anchored != null && !matchesFirst(keyPat, sel) && matchesFirst(anchored, sel)) {
                        opts.add(anchored);
                        opts.add(keyPat);
                    } else {
                        opts.add(keyPat);
                        if (anchored != null) opts.add(anchored);
                    }
                    suggestName = suggestJsonVarName();
                } else if (innerKey != null && rRaw.startsWith("\\\"")) {
                    opts.add("\\\\\"" + esc(innerKey) + "\\\\\"\\s*:\\s*\\\\\"([^\\\\\"]+)\\\\\"");
                    suggestName = innerKey;
                } else {
                    suggestName = jsonNode != null && !isFullJsonNode && lRaw.endsWith("\\\"") ? lastWord(l) :
                            (isFullJsonNode ? suggestJsonVarName() : lastWord(l));
                }

                if (lRaw.endsWith("\\\"") && rRaw.startsWith("\\\"") && !lRaw.endsWith("\\\\\\\"")) {
                    String lb = l.length() > 16 ? l.substring(l.length() - 16) : l;
                    opts.add(esc(lb) + "([^\\\\\"]+)\\\\\"");
                } else if (lRaw.endsWith("/") && rRaw.startsWith("/") || lRaw.endsWith("\\/") && rRaw.startsWith("\\/")) {
                    String rbSlash = rRaw.startsWith("\\/") ? "\\/" : "/";
                    String lbTail = l.length() > 16 ? l.substring(l.length() - 16) : l;
                    opts.add(esc(lbTail) + "([^/\"\\\\\\r\\n]+)" + esc(rbSlash));
                } else if (lRaw.endsWith("\"") && rRaw.startsWith("\"")) {
                    String strCap = sel.contains("\\\"") ? "((?:[^\"\\\\]|\\\\.)+)" : (sel.isEmpty() ? "([^\"]*)" : "([^\"]+)");
                    opts.add(esc(l) + strCap + "\"");
                }
                if (sel.contains("\n") || sel.contains("\r")) {
                    opts.add("(?s)" + esc(l) + cap + esc(r));
                }
                opts.add(esc(l) + cap + esc(r));
                if (!lq.equals(l) || !rq.equals(r)) opts.add(esc(lq) + cap + esc(rq));
                if ((lRaw.endsWith("\"") || lRaw.endsWith("'")) && (rRaw.startsWith("\"") || rRaw.startsWith("'"))) {
                    opts.add(esc(l) + "([^\"']*)" + esc(r));
                }
                opts.add(esc(lq) + "(.+?)" + esc(rq));
                for (String o : opts) m.addElement(o);
            }
        }
        expr.setModel(m);
        if (m.getSize() > 0) expr.setSelectedIndex(0);
        right.setVisible(two); rightLabel.setVisible(two);
        right.setEnabled(two);
        applyTo.setEnabled(scopeOk);
        var.setText(ident(suggestName));
        def.setText(var.getText() + "_not_found");
        pack();
    }

    private static String lastWord(String l) {
        Matcher m = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*").matcher(l);
        String w = "value";
        while (m.find()) w = m.group();
        return w;
    }

    // -------------------------------------------------------------- validate
    private void updateValidationLog() {
        final Type t = (Type) type.getSelectedItem();
        final String x = currentExpr();
        final long gen = evalGen.incrementAndGet();
        if (x.isEmpty()) {
            validationLog.setForeground(new Color(160, 40, 40));
            validationLog.setText("Expression is empty.");
            return;
        }
        if (text.length() < LargePayloadOptimizer.LARGE_TEXT_THRESHOLD) {
            try {
                displayValidationResult(evaluateMatches(t, x));
            } catch (Exception ex) {
                displayValidationError(ex);
            }
            return;
        }
        validationLog.setForeground(Color.DARK_GRAY);
        validationLog.setText("Validating expression on large payload...");
        new SwingWorker<List<String>, Void>() {
            private volatile Exception failure;
            @Override protected List<String> doInBackground() {
                try {
                    return evaluateMatches(t, x);
                } catch (Exception ex) {
                    failure = ex;
                    return null;
                }
            }
            @Override protected void done() {
                if (evalGen.get() != gen || !isDisplayable()) return;
                if (failure != null) {
                    displayValidationError(failure);
                    return;
                }
                try {
                    displayValidationResult(get());
                } catch (Exception ex) {
                    displayValidationError(ex);
                }
            }
        }.execute();
    }

    private void displayValidationResult(List<String> matches) {
        if (matches == null || matches.isEmpty()) {
            validationLog.setForeground(new Color(160, 40, 40));
            if (jsonNode != null && jsonNode.type == Json.Type.LITERAL && "null".equals(selected().trim())) {
                validationLog.setText("Matches found: 0  (JSON value is null; JMeter JSON Extractor uses Default value for null)");
            } else {
                validationLog.setText("Matches found: 0  (no match - check the expression)");
            }
            return;
        }
        int matchNo = ((Number) match.getValue()).intValue();
        StringBuilder out = new StringBuilder();
        out.append("Total matches: ").append(matches.size()).append("\n");
        if (matchNo == 0) {
            validationLog.setForeground(new Color(20, 110, 40));
            out.append("Match No. = 0 (random): will pick one of ").append(matches.size()).append(" match(es), e.g. ")
               .append(shorten(matches.get(0)));
        } else if (matchNo == -1) {
            validationLog.setForeground(new Color(20, 110, 40));
            out.append("Match No. = -1 (all): ");
            int show = Math.min(5, matches.size());
            for (int i = 0; i < show; i++) {
                if (i > 0) out.append(" | ");
                out.append("#").append(i + 1).append("=").append(shorten(matches.get(i)));
            }
            if (matches.size() > show) out.append(" ... (+" + (matches.size() - show) + " more)");
        } else if (matchNo <= matches.size()) {
            validationLog.setForeground(new Color(20, 110, 40));
            String matched = matches.get(matchNo - 1);
            out.append("Match #").append(matchNo).append(" value: ").append(matched);
            String targetSel = selected();
            if (!targetSel.isEmpty() && !targetSel.equals(matched)) {
                int idx = matches.indexOf(targetSel);
                if (idx >= 0) {
                    out.append("\n(Tip: Your selected value is Match #").append(idx + 1)
                       .append(" of ").append(matches.size()).append(" — set Match No. to ").append(idx + 1).append(" if needed.)");
                }
            }
        } else {
            validationLog.setForeground(new Color(180, 90, 0));
            out.append("Match #").append(matchNo).append(" out of range (only ").append(matches.size())
               .append(" match(es) found) -> will use Default: ").append(def.getText());
        }
        if (lastEvalUsedRepairedJson) {
            out.append("\n(Note: Response contains malformed JSON formatting; if runtime JSON Extractor fails, use Regular Expression Extractor.)");
        }
        validationLog.setText(out.toString());
        validationLog.setCaretPosition(0);
    }

    private void displayValidationError(Exception ex) {
        Throwable c = ex.getCause() != null ? ex.getCause() : ex;
        if (c.getClass().getName().endsWith("PathNotFoundException")) {
            validationLog.setForeground(new Color(160, 40, 40));
            validationLog.setText("Matches found: 0  (no match - check the expression)");
            return;
        }
        validationLog.setForeground(new Color(160, 40, 40));
        validationLog.setText("Invalid expression: " + shorten(String.valueOf(c.getMessage())));
    }

    private List<String> evaluateMatches(Type t, String x) throws Exception {
        lastEvalUsedRepairedJson = false;
        List<String> matches = new ArrayList<String>();
        switch (t) {
            case JSON: {
                Class<?> jp = Class.forName("com.jayway.jsonpath.JsonPath");
                Class<?> pred = Class.forName("com.jayway.jsonpath.Predicate");
                Object empty = Array.newInstance(pred, 0);
                Method m = jp.getMethod("read", String.class, String.class, empty.getClass());
                Object r;
                try {
                    r = m.invoke(null, text, x, empty);
                } catch (Exception firstErr) {
                    Throwable cause = firstErr.getCause() != null ? firstErr.getCause() : firstErr;
                    if (cause.getClass().getName().endsWith("PathNotFoundException") && locatedRep == null) {
                        return matches;
                    }
                    RepairedJson rep = locatedRep != null ? locatedRep : repairJsonStrings(text, s, e);
                    try {
                        r = m.invoke(null, rep.text, x, empty);
                    } catch (Exception secondErr) {
                        Throwable c2 = secondErr.getCause() != null ? secondErr.getCause() : secondErr;
                        if (c2.getClass().getName().endsWith("PathNotFoundException")) {
                            return matches;
                        }
                        throw secondErr;
                    }
                    lastEvalUsedRepairedJson = true;
                }
                if (r instanceof Collection) {
                    for (Object item : (Collection<?>) r) {
                        if (item != null) matches.add(String.valueOf(item));
                    }
                } else if (r != null) {
                    matches.add(String.valueOf(r));
                }
                break;
            }
            case XPATH: {
                DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
                try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignore) { }
                org.w3c.dom.Document d = f.newDocumentBuilder().parse(new InputSource(new StringReader(text)));
                NodeList nl = (NodeList) XPathFactory.newInstance().newXPath().evaluate(x, d, XPathConstants.NODESET);
                for (int i = 0; i < nl.getLength(); i++) matches.add(nl.item(i).getTextContent());
                break;
            }
            case BOUNDARY: {
                String lb = x, rb = right.getText();
                int from = 0;
                while (!lb.isEmpty() && (from = text.indexOf(lb, from)) >= 0) {
                    int a = from + lb.length(), z = rb.isEmpty() ? -1 : text.indexOf(rb, a);
                    if (z < 0) break;
                    matches.add(text.substring(a, z));
                    from = z;
                }
                break;
            }
            default: {
                Matcher m = Pattern.compile(x).matcher(text);
                while (m.find()) {
                    matches.add(m.groupCount() >= 1 ? m.group(1) : m.group(0));
                }
            }
        }
        return matches;
    }

    private static String shorten(String s) { return s.length() > 80 ? s.substring(0, 77) + "..." : s; }

    // ---------------------------------------------------------------- create
    private void create() {
        String vn = var.getText().trim(), x = currentExpr();
        Type t = (Type) type.getSelectedItem();
        if (!vn.matches("[A-Za-z_0-9][A-Za-z_0-9.\\-]*")) { Gui.error(this, "Invalid variable name."); return; }
        if (x.isEmpty()) { Gui.error(this, "The expression is empty."); return; }
        if (targetNode == null) { Gui.error(this, "No sampler found in the test plan to attach the extractor to."); return; }
        String matchNo = String.valueOf(match.getValue()), dv = def.getText();
        String use = APPLY[Math.max(0, applyTo.getSelectedIndex())][1];
        try {
            TestElement ex;
            switch (t) {
                case JSON: {
                    String cls = "org.apache.jmeter.extractor.json.jsonpath.JSONPostProcessor";
                    for (int i = 0; i < targetNode.getChildCount(); i++) {
                        JMeterTreeNode ch = (JMeterTreeNode) targetNode.getChildAt(i);
                        TestElement te = ch.getTestElement();
                        if (te != null && ch.isEnabled() && te.isEnabled() && te.getClass().getName().equals(cls)) {
                            String existingMatches = te.getPropertyAsString("JSONPostProcessor.match_numbers");
                            String existingRefs = te.getPropertyAsString("JSONPostProcessor.referenceNames");
                            if (!existingRefs.isEmpty() && existingMatches.isEmpty()) existingMatches = "1";
                            te.setProperty("JSONPostProcessor.referenceNames", existingRefs + ";" + vn);
                            te.setProperty("JSONPostProcessor.jsonPathExprs", te.getPropertyAsString("JSONPostProcessor.jsonPathExprs") + ";" + x);
                            te.setProperty("JSONPostProcessor.match_numbers", existingMatches + ";" + matchNo);
                            te.setProperty("JSONPostProcessor.defaultValues", te.getPropertyAsString("JSONPostProcessor.defaultValues") + ";" + dv);
                            finish(vn, targetNode);
                            return;
                        }
                    }
                    ex = Gui.create(cls, "org.apache.jmeter.extractor.json.jsonpath.gui.JSONPostProcessorGui", "JSON Extractor - " + vn);
                    ex.setProperty("JSONPostProcessor.referenceNames", vn);
                    ex.setProperty("JSONPostProcessor.jsonPathExprs", x);
                    ex.setProperty("JSONPostProcessor.match_numbers", matchNo);
                    ex.setProperty("JSONPostProcessor.defaultValues", dv);
                    ex.setProperty("JSONPostProcessor.compute_concat", false);
                    break;
                }
                case XPATH:
                    ex = Gui.create("org.apache.jmeter.extractor.XPathExtractor", "org.apache.jmeter.extractor.gui.XPathExtractorGui", "XPath Extractor - " + vn);
                    ex.setProperty("XPathExtractor.refname", vn);
                    ex.setProperty("XPathExtractor.xpathQuery", x);
                    ex.setProperty("XPathExtractor.default", dv);
                    ex.setProperty("XPathExtractor.matchNumber", matchNo);
                    ex.setProperty("XPathExtractor.validate", false);
                    ex.setProperty("XPathExtractor.tolerant", false);
                    ex.setProperty("XPathExtractor.namespace", false);
                    ex.setProperty("XPathExtractor.fragment", false);
                    break;
                case BOUNDARY:
                    ex = Gui.create("org.apache.jmeter.extractor.BoundaryExtractor", "org.apache.jmeter.extractor.gui.BoundaryExtractorGui", "Boundary Extractor - " + vn);
                    ex.setProperty("BoundaryExtractor.useHeaders", use);
                    ex.setProperty("BoundaryExtractor.refname", vn);
                    ex.setProperty("BoundaryExtractor.lboundary", x);
                    ex.setProperty("BoundaryExtractor.rboundary", right.getText());
                    ex.setProperty("BoundaryExtractor.default", dv);
                    ex.setProperty("BoundaryExtractor.match_number", matchNo);
                    break;
                default:
                    ex = Gui.create("org.apache.jmeter.extractor.RegexExtractor", "org.apache.jmeter.extractor.gui.RegexExtractorGui", "Regex Extractor - " + vn);
                    ex.setProperty("RegexExtractor.useHeaders", use);
                    ex.setProperty("RegexExtractor.refname", vn);
                    ex.setProperty("RegexExtractor.regex", x);
                    ex.setProperty("RegexExtractor.template", "$1$");
                    ex.setProperty("RegexExtractor.default", dv);
                    ex.setProperty("RegexExtractor.match_number", matchNo);
            }
            GuiPackage.getInstance().getTreeModel().addComponent(ex, targetNode);
            finish(vn, targetNode);
        } catch (Exception err) {
            Gui.error(this, "Could not create the extractor: " + err);
        }
    }

    private void finish(String vn, JMeterTreeNode target) {
        Gui.copy("${" + vn + "}");
        dispose();
        // Return to the originating sampler if opened from request body search
        if (originNode != null) {
            Gui.selectNow(originNode);
        }
        Gui.refreshAfterModel();
        CorrelationReplaceDialog.open(target, vn, selectedValue);
    }

    // -------------------------------------------------------------- helpers

    private static String buildJsonKeyRegex(String key, Json.Type type, String sel) {
        String prefix = "\"" + esc(key) + "\"\\s*:\\s*";
        if (type == Json.Type.STRING) {
            if (sel.contains("\\\"")) return prefix + "\"((?:[^\"\\\\]|\\\\.)+)\"";
            return prefix + (sel.isEmpty() ? "\"([^\"]*)\"" : "\"([^\"]+)\"");
        }
        if (sel.matches("-?\\d+")) return prefix + "(-?\\d+)";
        return prefix + "([^,}\\]\\s]+)";
    }

    private String buildSiblingAnchoredRegex(String baseKeyPat) {
        if (jsonNode == null || jsonNode.parent == null || jsonNode.key == null) return null;
        List<Json.Node> siblings = jsonNode.parent.children;
        int idx = siblings.indexOf(jsonNode);
        if (idx < 0) return null;
        // Try anchoring to an adjacent static scalar sibling (next, then previous)
        if (idx + 1 < siblings.size()) {
            String nextClause = siblingClause(siblings.get(idx + 1));
            if (nextClause != null) return baseKeyPat + "\\s*,\\s*" + nextClause;
        }
        if (idx - 1 >= 0) {
            String prevClause = siblingClause(siblings.get(idx - 1));
            if (prevClause != null) return prevClause + "\\s*,\\s*" + baseKeyPat;
        }
        return null;
    }

    private String siblingClause(Json.Node sib) {
        if (sib == null || sib.key == null || sib.isContainer()) return null;
        // Ensure we slice from original text cleanly only when offsets align or node isn't shifted
        int[] bnd = mapRepSpanToOrig(sib.start, sib.end);
        int st = bnd[0], en = bnd[1];
        if (st < 0 || en > text.length() || en <= st || en - st > 64) return null;
        String rawVal = text.substring(st, en);
        if (rawVal.contains("\n") || rawVal.contains("\r") || rawVal.contains("\\\"")) return null;
        if (sib.type == Json.Type.STRING && rawVal.length() >= 2 && rawVal.startsWith("\"") && rawVal.endsWith("\"")) {
            return "\"" + esc(sib.key) + "\"\\s*:\\s*\"" + esc(rawVal.substring(1, rawVal.length() - 1)) + "\"";
        }
        return "\"" + esc(sib.key) + "\"\\s*:\\s*" + esc(rawVal);
    }

    private int[] mapRepSpanToOrig(int repSt, int repEn) {
        if (locatedRep == null) return new int[]{repSt, repEn};
        return new int[]{locatedRep.toOrig(repSt), locatedRep.toOrigEnd(repEn)};
    }

    private boolean matchesFirst(String regex, String target) {
        try {
            Matcher m = Pattern.compile(regex).matcher(text);
            if (!m.find()) return false;
            String g = m.groupCount() >= 1 ? m.group(1) : m.group(0);
            return target.equals(g);
        } catch (Exception ex) {
            return false;
        }
    }

    private String[] suggestBoundaries() {
        String lb;
        String rb;
        if (isFullJsonNode && jsonNode != null && jsonNode.key != null && origKeyStart >= 0 && effS >= origKeyStart) {
            lb = text.substring(origKeyStart, effS);
            if (jsonNode.type == Json.Type.STRING) {
                rb = "\"";
            } else {
                rb = nextNonWsTokenAfter(effE);
            }
            if (!lb.isEmpty() && !rb.isEmpty() && isFirstBoundaryMatch(lb, rb, selected())) {
                return new String[]{lb, rb};
            }
            // If duplicate key earlier in JSON, anchor boundary using adjacent static sibling when available
            if (jsonNode.type == Json.Type.STRING && origNodeEnd > effE) {
                String sibSuffix = siblingBoundarySuffix();
                if (sibSuffix != null && isFirstBoundaryMatch(lb, sibSuffix, selected())) {
                    return new String[]{lb, sibSuffix};
                }
            }
            if (!lb.isEmpty() && !rb.isEmpty()) {
                return new String[]{lb, rb};
            }
        }
        String lRaw = leftOf(20);
        lb = lRaw.replaceFirst("^[ \\t]+", "");
        if (lb.trim().isEmpty()) {
            int p = effS;
            while (p > 0 && Character.isWhitespace(text.charAt(p - 1))) p--;
            int start = Math.max(0, p - 16);
            lb = text.substring(start, effS);
        }
        rb = rightOf(20);
        if (rb.isEmpty()) {
            rb = nextNonWsTokenAfter(effE);
        }
        return new String[]{lb, rb};
    }

    private String siblingBoundarySuffix() {
        if (jsonNode == null || jsonNode.parent == null || origNodeEnd <= effE) return null;
        List<Json.Node> siblings = jsonNode.parent.children;
        int idx = siblings.indexOf(jsonNode);
        if (idx < 0 || idx + 1 >= siblings.size()) return null;
        Json.Node next = siblings.get(idx + 1);
        if (next.key == null || next.isContainer()) return null;
        int[] nb = mapRepSpanToOrig(next.start, next.end);
        if (nb[0] <= origNodeEnd || nb[1] > text.length() || nb[1] - effE > 96) return null;
        String seg = text.substring(effE, nb[1]);
        return seg.contains("\n") ? null : seg;
    }

    private String nextNonWsTokenAfter(int from) {
        int j = from;
        while (j < text.length() && Character.isWhitespace(text.charAt(j))) j++;
        return j < text.length() ? String.valueOf(text.charAt(j)) : "";
    }

    private boolean isFirstBoundaryMatch(String lb, String rb, String expected) {
        if (lb.isEmpty() || rb.isEmpty()) return false;
        int i = text.indexOf(lb);
        if (i < 0) return false;
        int a = i + lb.length();
        int z = text.indexOf(rb, a);
        return z >= 0 && expected.equals(text.substring(a, z));
    }

    private static final Pattern ESC_INNER_KEY = Pattern.compile("\\\\\"([A-Za-z_][A-Za-z0-9_.\\-]*)\\\\\"\\s*:\\s*\\\\\"$");

    private static String extractEscapedInnerJsonKey(String lRaw) {
        Matcher m = ESC_INNER_KEY.matcher(lRaw);
        return m.find() ? m.group(1) : null;
    }

    private static int[] trimSelectionBounds(String raw, int s, int e) {
        int a = Math.max(0, Math.min(s, raw.length()));
        int b = Math.max(a, Math.min(e, raw.length()));
        while (a < b && Character.isWhitespace(raw.charAt(a))) a++;
        while (b > a && Character.isWhitespace(raw.charAt(b - 1))) b--;
        if (b - a > 1 && raw.charAt(b - 1) == ',') {
            b--;
            while (b > a && Character.isWhitespace(raw.charAt(b - 1))) b--;
        }
        return new int[]{a, b};
    }

    private static int[] resolveEffectiveSpan(String raw, int s, int e, Json.Node node,
            int nodeStart, int nodeEnd, int keyStart, int keyEnd) {
        if (node == null || nodeStart < 0 || nodeEnd > raw.length() || nodeEnd <= nodeStart) {
            int[] tr = trimSelectionBounds(raw, s, e);
            return new int[]{tr[0], tr[1], 0};
        }
        int[] tr = trimSelectionBounds(raw, s, e);
        int ts = tr[0], te = tr[1];
        // Selected key name or key+value pair -> snap to inner value
        if (keyStart >= 0 && ts >= keyStart && te <= keyEnd) {
            int vs = node.type == Json.Type.STRING && nodeEnd - nodeStart >= 2 ? nodeStart + 1 : nodeStart;
            int ve = node.type == Json.Type.STRING && nodeEnd - nodeStart >= 2 ? nodeEnd - 1 : nodeEnd;
            return new int[]{vs, ve, 1};
        }
        if (keyStart >= 0 && ts <= keyStart + 1 && te >= nodeEnd - 1) {
            int vs = node.type == Json.Type.STRING && nodeEnd - nodeStart >= 2 ? nodeStart + 1 : nodeStart;
            int ve = node.type == Json.Type.STRING && nodeEnd - nodeStart >= 2 ? nodeEnd - 1 : nodeEnd;
            return new int[]{vs, ve, 1};
        }
        if (node.type == Json.Type.STRING && nodeEnd - nodeStart >= 2) {
            if (ts >= nodeStart && ts <= nodeStart + 1 && te >= nodeEnd - 1 && te <= nodeEnd) {
                return new int[]{nodeStart + 1, nodeEnd - 1, 1};
            }
            return new int[]{ts, te, 0};
        }
        if (ts >= nodeStart && te <= nodeEnd && ts <= nodeStart + 1 && te >= nodeEnd - 1) {
            return new int[]{nodeStart, nodeEnd, 1};
        }
        return new int[]{ts, te, 0};
    }

    /** Locate the JSON node at (s, e), falling back to repaired JSON when formatting is malformed. */
    static Json.Node locateJsonNode(String raw, int s, int e) {
        LocatedJson loc = locateJsonWithBounds(raw, s, e);
        return loc != null ? loc.node : null;
    }

    private static LocatedJson locateJsonWithBounds(String raw, int s, int e) {
        if (raw == null || raw.isEmpty()) return null;
        int[] tr = trimSelectionBounds(raw, s, e);
        int ts = tr[0], te = tr[1];
        try {
            Json.Node root = Json.parse(raw);
            Json.Node n = locatePreferringLeaf(root, ts, te, s, e);
            return n != null ? new LocatedJson(n, null, n.start, n.end, n.keyStart, n.keyEnd) : null;
        } catch (FormatException ignored) {
            RepairedJson rep = repairJsonStrings(raw, ts, te);
            try {
                Json.Node root = Json.parse(rep.text);
                Json.Node n = locatePreferringLeaf(root, rep.s, rep.e, rep.toRep(s), rep.toRep(e));
                if (n == null) return null;
                return new LocatedJson(n, rep, rep.toOrig(n.start), rep.toOrigEnd(n.end),
                        n.keyStart >= 0 ? rep.toOrig(n.keyStart) : -1,
                        n.keyEnd >= 0 ? rep.toOrigEnd(n.keyEnd) : -1);
            } catch (FormatException ignored2) {
                return null;
            }
        }
    }

    private static Json.Node locatePreferringLeaf(Json.Node root, int ts, int te, int rawS, int rawE) {
        Json.Node n = Json.locate(root, ts, te);
        if (n.isContainer() && (ts != rawS || te != rawE)) {
            Json.Node alt = Json.locate(root, rawS, rawE);
            if (!alt.isContainer()) return alt;
        }
        return n;
    }

    /**
     * Repairs common real-world malformed JSON issues (BOM, XSSI prefix, trailing commas, unescaped
     * control chars or inner double quotes inside strings) while keeping accurate selection offsets.
     */
    static RepairedJson repairJsonStrings(String raw, int s, int e) {
        if (raw == null) return new RepairedJson("", 0, 0, new ArrayList<int[]>());
        int len = raw.length();
        StringBuilder sb = new StringBuilder(len + 64);
        List<int[]> edits = new ArrayList<int[]>();
        int ns = Math.max(0, Math.min(s, len));
        int ne = Math.max(ns, Math.min(e, len));

        int i = 0;
        // Strip leading UTF-8 BOM and XSSI guard (e.g. )]}',\n)
        while (i < len && (raw.charAt(i) == '\uFEFF' || Character.isWhitespace(raw.charAt(i)))) {
            if (raw.charAt(i) == '\uFEFF') {
                edits.add(new int[]{sb.length(), sb.length(), i, i + 1});
            } else {
                sb.append(raw.charAt(i));
            }
            i++;
        }
        if (raw.startsWith(")]}'", i)) {
            int j = i + 4;
            if (j < len && raw.charAt(j) == ',') j++;
            while (j < len && Character.isWhitespace(raw.charAt(j))) j++;
            if (j < len && (raw.charAt(j) == '{' || raw.charAt(j) == '[')) {
                edits.add(new int[]{sb.length(), sb.length(), i, j});
                i = j;
            }
        }

        Deque<Character> stack = new ArrayDeque<Character>();
        int state = 0; // 0 = EXPECT_VALUE, 1 = EXPECT_KEY_OR_END, 2 = EXPECT_COLON, 3 = EXPECT_COMMA_OR_END
        boolean inString = false;
        boolean inKeyString = false;

        for (; i < len; i++) {
            char ch = raw.charAt(i);
            if (inString) {
                if (ch == '\\') {
                    if (i + 1 < len) {
                        char nextEsc = raw.charAt(i + 1);
                        if (isValidJsonEscape(raw, i + 1)) {
                            sb.append(ch).append(nextEsc);
                            i++;
                        } else {
                            int rStart = sb.length();
                            sb.append("\\\\").append(nextEsc);
                            edits.add(new int[]{rStart, sb.length(), i, i + 2});
                            i++;
                        }
                    } else {
                        int rStart = sb.length();
                        sb.append("\\\\");
                        edits.add(new int[]{rStart, sb.length(), i, i + 1});
                    }
                    continue;
                }
                if (ch == '\n' || ch == '\r' || ch == '\t') {
                    int rStart = sb.length();
                    sb.append(ch == '\n' ? "\\n" : ch == '\r' ? "\\r" : "\\t");
                    edits.add(new int[]{rStart, sb.length(), i, i + 1});
                    continue;
                }
                if (ch == '"') {
                    if (canCloseString(raw, i + 1, inKeyString, stack)) {
                        inString = false;
                        sb.append(ch);
                        state = inKeyString ? 2 : 3;
                        inKeyString = false;
                    } else {
                        int rStart = sb.length();
                        sb.append("\\\"");
                        edits.add(new int[]{rStart, sb.length(), i, i + 1});
                    }
                    continue;
                }
                sb.append(ch);
            } else {
                if (Character.isWhitespace(ch)) {
                    sb.append(ch);
                    continue;
                }
                if (ch == '"') {
                    inString = true;
                    inKeyString = (state == 1);
                    sb.append(ch);
                } else if (ch == '{') {
                    stack.push('{');
                    state = 1;
                    sb.append(ch);
                } else if (ch == '[') {
                    stack.push('[');
                    state = 0;
                    sb.append(ch);
                } else if (ch == '}' || ch == ']') {
                    if (!stack.isEmpty() && stack.peek() == (ch == '}' ? '{' : '[')) stack.pop();
                    state = 3;
                    sb.append(ch);
                } else if (ch == ':') {
                    state = 0;
                    sb.append(ch);
                } else if (ch == ',') {
                    int k = skipWs(raw, i + 1);
                    if (k < len && (raw.charAt(k) == '}' || raw.charAt(k) == ']')) {
                        edits.add(new int[]{sb.length(), sb.length(), i, i + 1}); // drop trailing comma
                    } else {
                        sb.append(ch);
                        state = (!stack.isEmpty() && stack.peek() == '{') ? 1 : 0;
                    }
                } else {
                    sb.append(ch);
                    state = 3;
                }
            }
        }

        RepairedJson result = new RepairedJson(sb.toString(), 0, 0, edits);
        int mS = Math.max(0, Math.min(sb.length(), result.toRep(ns)));
        int mE = Math.max(mS, Math.min(sb.length(), result.toRep(ne)));
        return new RepairedJson(result.text, mS, mE, edits);
    }

    private static boolean isValidJsonEscape(String raw, int escCharIdx) {
        char c = raw.charAt(escCharIdx);
        if (c == '"' || c == '\\' || c == '/' || c == 'b' || c == 'f' || c == 'n' || c == 'r' || c == 't') {
            return true;
        }
        if (c == 'u' && escCharIdx + 4 < raw.length()) {
            for (int k = 1; k <= 4; k++) {
                char h = raw.charAt(escCharIdx + k);
                if (!((h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F'))) return false;
            }
            return true;
        }
        return false;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static boolean canCloseString(String raw, int afterQuote, boolean inKeyString, Deque<Character> stack) {
        int j = skipWs(raw, afterQuote);
        if (inKeyString) {
            return j < raw.length() && raw.charAt(j) == ':';
        }
        if (j >= raw.length()) {
            return stack.isEmpty();
        }
        char c1 = raw.charAt(j);
        if (c1 == '}' || c1 == ']') {
            return canCloseBracketCluster(raw, j, stack);
        }
        if (c1 != ',') {
            return false;
        }
        int k = skipWs(raw, j + 1);
        if (k >= raw.length() || stack.isEmpty()) return false;
        char c2 = raw.charAt(k);
        if (stack.peek() == '{') {
            if (c2 == '}') return canCloseBracketCluster(raw, k, stack);
            if (c2 != '"' && !raw.startsWith("${", k)) return false;
            return c2 == '"' ? looksLikeValidContinuation(raw, j, stack) : true;
        }
        if (c2 == ']') return canCloseBracketCluster(raw, k, stack);
        if (!(c2 == '"' || c2 == '{' || c2 == '[' || c2 == '-' || (c2 >= '0' && c2 <= '9')
                || c2 == 't' || c2 == 'f' || c2 == 'n' || raw.startsWith("${", k))) {
            return false;
        }
        return looksLikeValidContinuation(raw, j, stack);
    }

    private static boolean canCloseBracketCluster(String raw, int pos, Deque<Character> origStack) {
        Deque<Character> st = new ArrayDeque<Character>(origStack);
        int p = pos;
        while (p < raw.length()) {
            char c = raw.charAt(p);
            if (c == '}' || c == ']') {
                char expectedOpen = (c == '}') ? '{' : '[';
                if (st.isEmpty() || st.peek() != expectedOpen) return false;
                st.pop();
                p = skipWs(raw, p + 1);
                continue;
            }
            if (c == ',') {
                return !st.isEmpty() && looksLikeValidContinuation(raw, p, st);
            }
            return false;
        }
        return st.isEmpty();
    }

    /**
     * Checks structurally (up to a bounded window) that continuing outer JSON from a ',' token
     * does not immediately hit mismatched brackets or stray content after stack completion.
     */
    private static boolean looksLikeValidContinuation(String raw, int commaIdx, Deque<Character> origStack) {
        Deque<Character> st = new ArrayDeque<Character>(origStack);
        int len = raw.length();
        int limit = Math.min(len, commaIdx + 8192);
        int i = commaIdx;
        int state = (!st.isEmpty() && st.peek() == '{') ? 1 : 0; // expecting next key or array elem after ','
        boolean firstComma = true;

        while (i < limit) {
            i = skipWs(raw, i);
            if (i >= limit) break;
            char c = raw.charAt(i);
            if (c == ',') {
                if (firstComma) {
                    firstComma = false;
                    i++;
                    int k = skipWs(raw, i);
                    if (k < limit && (raw.charAt(k) == '}' || raw.charAt(k) == ']')) continue;
                    state = (!st.isEmpty() && st.peek() == '{') ? 1 : 0;
                    continue;
                }
                if (state != 3 || st.isEmpty()) return false;
                i++;
                int k = skipWs(raw, i);
                if (k < limit && (raw.charAt(k) == '}' || raw.charAt(k) == ']')) continue;
                state = (!st.isEmpty() && st.peek() == '{') ? 1 : 0;
            } else if (c == '}') {
                if (st.isEmpty() || st.peek() != '{') return false;
                st.pop();
                i++;
                state = 3;
                if (st.isEmpty()) return skipWs(raw, i) >= len;
            } else if (c == ']') {
                if (st.isEmpty() || st.peek() != '[') return false;
                st.pop();
                i++;
                state = 3;
                if (st.isEmpty()) return skipWs(raw, i) >= len;
            } else if (c == ':') {
                if (state != 2) return false;
                i++;
                state = 0;
            } else if (c == '{') {
                if (state != 0) return false;
                st.push('{');
                i++;
                state = 1;
            } else if (c == '[') {
                if (state != 0) return false;
                st.push('[');
                i++;
                state = 0;
            } else if (c == '"') {
                if (state != 0 && state != 1) return false;
                boolean keyStr = (state == 1);
                i++;
                boolean closed = false;
                while (i < limit) {
                    char sc = raw.charAt(i);
                    if (sc == '\\') { i += 2; continue; }
                    if (sc == '"') {
                        int j = skipWs(raw, i + 1);
                        if (keyStr) {
                            if (j < raw.length() && raw.charAt(j) == ':') { i++; closed = true; break; }
                        } else {
                            if (j >= raw.length()) { if (st.isEmpty()) { i++; closed = true; break; } }
                            else {
                                char nc = raw.charAt(j);
                                if (nc == '}' || nc == ']') {
                                    i++; closed = true; break;
                                }
                                if (nc == ',') {
                                    int nk = skipWs(raw, j + 1);
                                    if (!st.isEmpty() && st.peek() == '{') {
                                        if (nk < raw.length() && (raw.charAt(nk) == '"' || raw.charAt(nk) == '}' || raw.startsWith("${", nk))) {
                                            i++; closed = true; break;
                                        }
                                    } else if (!st.isEmpty()) {
                                        i++; closed = true; break;
                                    }
                                }
                            }
                        }
                    }
                    i++;
                }
                if (!closed) return i >= limit;
                state = keyStr ? 2 : 3;
            } else if (raw.startsWith("${", i)) {
                int j = i + 2, d = 1;
                while (j < limit && d > 0) {
                    if (raw.charAt(j) == '{') d++;
                    else if (raw.charAt(j) == '}') d--;
                    j++;
                }
                i = j;
                state = (state == 1) ? 2 : 3;
            } else {
                if (state != 0) return false;
                int stIdx = i;
                while (i < limit && ",]} \t\r\n:".indexOf(raw.charAt(i)) < 0) i++;
                String tok = raw.substring(stIdx, i);
                if (!("true".equals(tok) || "false".equals(tok) || "null".equals(tok)
                        || tok.matches("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?"))) {
                    return false;
                }
                state = 3;
            }
        }
        return true;
    }

    private static final class LocatedJson {
        final Json.Node node;
        final RepairedJson rep;
        final int origStart;
        final int origEnd;
        final int origKeyStart;
        final int origKeyEnd;

        LocatedJson(Json.Node node, RepairedJson rep, int origStart, int origEnd, int origKeyStart, int origKeyEnd) {
            this.node = node;
            this.rep = rep;
            this.origStart = origStart;
            this.origEnd = origEnd;
            this.origKeyStart = origKeyStart;
            this.origKeyEnd = origKeyEnd;
        }
    }

    static final class RepairedJson {
        final String text;
        final int s;
        final int e;
        private final List<int[]> edits; // {repStart, repEnd, origStart, origEnd}

        RepairedJson(String text, int s, int e) {
            this(text, s, e, new ArrayList<int[]>());
        }

        RepairedJson(String text, int s, int e, List<int[]> edits) {
            this.text = text;
            this.s = s;
            this.e = e;
            this.edits = edits;
        }

        int toRep(int origPos) {
            int p = origPos;
            for (int[] ed : edits) {
                if (origPos < ed[2]) break;
                if (origPos < ed[3]) return ed[0];
                p += (ed[1] - ed[0]) - (ed[3] - ed[2]);
            }
            return p;
        }

        int toOrig(int repPos) {
            return toOrig(repPos, false);
        }

        int toOrigEnd(int repPos) {
            return toOrig(repPos, true);
        }

        private int toOrig(int repPos, boolean endBound) {
            int p = repPos;
            for (int[] ed : edits) {
                if (repPos < ed[0] || (endBound && repPos == ed[0] && ed[0] == ed[1])) break;
                if (repPos < ed[1]) return endBound ? ed[3] : ed[2];
                p += (ed[3] - ed[2]) - (ed[1] - ed[0]);
            }
            return p;
        }
    }
}
