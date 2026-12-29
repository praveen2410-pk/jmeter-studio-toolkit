package com.studio.jmeter.ui;

import java.awt.AWTEvent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Insets;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ContainerEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.lang.reflect.Method;
import java.util.Locale;
import javax.swing.JTextArea;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.TreeSelectionEvent;
import javax.swing.event.TreeSelectionListener;
import javax.swing.plaf.basic.BasicTextAreaUI;
import javax.swing.text.Document;
import javax.swing.text.Element;
import javax.swing.text.JTextComponent;
import javax.swing.text.PlainView;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.gui.GuiPackage;
import org.apache.jmeter.gui.JMeterGUIComponent;
import org.apache.jmeter.gui.tree.JMeterTreeNode;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.TestElement;
import org.apache.jmeter.testelement.property.JMeterProperty;
import org.apache.jmeter.testelement.property.PropertyIterator;
import org.apache.jmeter.testelement.property.TestElementProperty;

/**
 * Prevents UI freezes when clicking or viewing huge JSON/text payloads (>80 KB) without altering JMeter core:
 * 1) Automatically switches RSyntaxTextArea / JSyntaxTextArea out of slow WrappedSyntaxView / PlainView modes on huge payloads.
 * 2) Debounces View Results Tree selection for large responses with a non-blocking progress banner so accidental clicks
 *    cancel immediately when the user clicks another item.
 */
public final class LargePayloadOptimizer {
    static final int LARGE_TEXT_THRESHOLD = 80_000;
    static final int SMALL_TEXT_RESTORE_THRESHOLD = 32_000;
    static final int VRT_LARGE_RESPONSE_THRESHOLD = 120_000;
    private static final int VRT_DEBOUNCE_MS = 250;

    private static final String EDITOR_HOOKED_KEY = "studio.payloadOpt.editor";
    private static final String LARGE_ACTIVE_KEY = "studio.payloadOpt.largeActive";
    private static final String FAST_UI_KEY = "studio.payloadOpt.fastUi";
    private static final String ORIG_WRAP_KEY = "studio.payloadOpt.origWrap";
    private static final String ORIG_SYNTAX_KEY = "studio.payloadOpt.origSyntax";
    private static final String VRT_WRAPPED_KEY = "studio.payloadOpt.vrtWrapped";
    private static final String MAIN_TREE_WRAPPED_KEY = "studio.payloadOpt.mainWrapped";
    private static volatile boolean installed;

    private LargePayloadOptimizer() { }

    public static synchronized void install() {
        if (installed || GuiPackage.getInstance() == null) return;
        installed = true;

        Toolkit.getDefaultToolkit().addAWTEventListener(new AWTEventListener() {
            @Override public void eventDispatched(AWTEvent event) {
                try {
                    if (event instanceof ContainerEvent && event.getID() == ContainerEvent.COMPONENT_ADDED) {
                        Component ch = ((ContainerEvent) event).getChild();
                        scanComponentTree(ch);
                    }
                } catch (RuntimeException ignore) { }
            }
        }, AWTEvent.CONTAINER_EVENT_MASK);

        GuiPackage gp = GuiPackage.getInstance();
        if (gp != null && gp.getMainFrame() != null) {
            scanComponentTree(gp.getMainFrame());
            JTree mainTree = gp.getMainFrame().getTree();
            if (mainTree != null) {
                wrapMainPlanTree(mainTree, gp.getMainFrame());
            }
        }
    }

    static void scanComponentTree(Component root) {
        if (root == null) return;
        if (root instanceof JTextComponent) {
            optimizeEditor((JTextComponent) root);
        } else if (root.getClass().getName().endsWith("ViewResultsFullVisualizer")) {
            wrapViewResultsTree((Container) root);
        }
        if (root instanceof Container) {
            for (Component child : ((Container) root).getComponents()) {
                scanComponentTree(child);
            }
        }
    }

    static void optimizeEditor(final JTextComponent c) {
        if (c == null || Boolean.TRUE.equals(c.getClientProperty(EDITOR_HOOKED_KEY))) return;
        c.putClientProperty(EDITOR_HOOKED_KEY, Boolean.TRUE);

        if (c instanceof JTextArea && !TextUndoSupport.isRSyntaxTextArea(c)) {
            installFastPlainViewUI((JTextArea) c);
        }

        final DocumentListener dl = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { onDocumentChanged(c, e.getDocument(), true); }
            @Override public void removeUpdate(DocumentEvent e) { onDocumentChanged(c, e.getDocument(), true); }
            @Override public void changedUpdate(DocumentEvent e) { }
        };
        if (c.getDocument() != null) {
            c.getDocument().addDocumentListener(dl);
            onDocumentChanged(c, c.getDocument(), false);
        }
        c.addPropertyChangeListener("document", new PropertyChangeListener() {
            @Override public void propertyChange(PropertyChangeEvent evt) {
                if (evt.getOldValue() instanceof Document) {
                    ((Document) evt.getOldValue()).removeDocumentListener(dl);
                }
                if (evt.getNewValue() instanceof Document) {
                    Document nd = (Document) evt.getNewValue();
                    nd.addDocumentListener(dl);
                    onDocumentChanged(c, nd, false);
                }
            }
        });
    }

    static void onDocumentChanged(JTextComponent c, Document doc) {
        onDocumentChanged(c, doc, false);
    }

    private static void onDocumentChanged(JTextComponent c, Document doc, boolean fromDocEvent) {
        if (c == null || doc == null) return;
        int len = doc.getLength();
        if (len >= LARGE_TEXT_THRESHOLD) {
            enableFastLargeMode(c, doc, fromDocEvent);
        } else if (len <= SMALL_TEXT_RESTORE_THRESHOLD && Boolean.TRUE.equals(c.getClientProperty(LARGE_ACTIVE_KEY))) {
            restoreNormalMode(c);
        }
    }

    private static void enableFastLargeMode(JTextComponent c, Document doc, boolean fromDocEvent) {
        if (!Boolean.TRUE.equals(c.getClientProperty(LARGE_ACTIVE_KEY))) {
            if (c instanceof JTextArea) {
                c.putClientProperty(ORIG_WRAP_KEY, Boolean.valueOf(((JTextArea) c).getLineWrap()));
            }
            if (TextUndoSupport.isRSyntaxTextArea(c)) {
                c.putClientProperty(ORIG_SYNTAX_KEY, getSyntaxStyle(c));
            }
            c.putClientProperty(LARGE_ACTIVE_KEY, Boolean.TRUE);
        }
        // RSyntaxTextArea with lineWrap=true freezes (25-40s+) and throws on 1MB+ single-line JSON/HTML;
        // text/plain also measures every char width synchronously (~19s vs ~100ms for text/json or text/javascript).
        if (c instanceof JTextArea && ((JTextArea) c).getLineWrap()) {
            ((JTextArea) c).setLineWrap(false);
        }
        if (c instanceof JTextArea && !TextUndoSupport.isRSyntaxTextArea(c)
                && !Boolean.TRUE.equals(c.getClientProperty(FAST_UI_KEY))) {
            final JTextArea ta = (JTextArea) c;
            if (fromDocEvent) {
                // Never call setUI synchronously inside DocumentListener.insertUpdate/removeUpdate:
                // swapping UI deinstalls DefaultCaret (setting caret.component = null) while
                // AbstractDocument is still iterating listeners on that Document.
                SwingUtilities.invokeLater(new Runnable() {
                    @Override public void run() { installFastPlainViewUI(ta); }
                });
            } else {
                installFastPlainViewUI(ta);
            }
        }
        if (TextUndoSupport.isRSyntaxTextArea(c)) {
            String curStyle = getSyntaxStyle(c);
            if ("text/plain".equals(curStyle) || curStyle == null) {
                String fastStyle = (doc != null && looksLikeJsonPrefix(doc)) ? "text/json" : "text/javascript";
                setSyntaxStyle(c, fastStyle);
            }
        }
    }

    /**
     * Replaces JTextArea's default PlainView UI once so huge single-line payloads (1M+ chars) do not
     * run O(N) Utilities.getTabbedTextWidth scans inside PlainView.getPreferredSpan / updateDamage.
     */
    private static void installFastPlainViewUI(JTextArea ta) {
        if (ta == null || Boolean.TRUE.equals(ta.getClientProperty(FAST_UI_KEY))) return;
        ta.putClientProperty(FAST_UI_KEY, Boolean.TRUE);
        Font f = ta.getFont();
        Color bg = ta.getBackground();
        Color fg = ta.getForeground();
        Color caret = ta.getCaretColor();
        Color sel = ta.getSelectionColor();
        Color selFg = ta.getSelectedTextColor();
        Border border = ta.getBorder();
        Insets margin = ta.getMargin();
        boolean wrap = ta.getLineWrap();
        boolean word = ta.getWrapStyleWord();
        boolean editable = ta.isEditable();
        try {
            ta.setUI(new FastLargeTextAreaUI());
            if (f != null) ta.setFont(f);
            if (bg != null) ta.setBackground(bg);
            if (fg != null) ta.setForeground(fg);
            if (caret != null) ta.setCaretColor(caret);
            if (sel != null) ta.setSelectionColor(sel);
            if (selFg != null) ta.setSelectedTextColor(selFg);
            if (border != null) ta.setBorder(border);
            if (margin != null) ta.setMargin(margin);
            ta.setLineWrap(wrap);
            ta.setWrapStyleWord(word);
            ta.setEditable(editable);
        } catch (RuntimeException ignore) { }
    }

    private static final class FastLargeTextAreaUI extends BasicTextAreaUI {
        @Override public View create(Element elem) {
            Component comp = getComponent();
            if (comp instanceof JTextArea && ((JTextArea) comp).getLineWrap()) {
                return super.create(elem);
            }
            return new FastPlainView(elem);
        }
    }

    private static final class FastPlainView extends PlainView {
        FastPlainView(Element elem) {
            super(elem);
        }

        private boolean isLarge() {
            Document d = getDocument();
            return d != null && d.getLength() >= LARGE_TEXT_THRESHOLD;
        }

        @Override public float getPreferredSpan(int axis) {
            if (axis == View.X_AXIS && isLarge()) {
                Document d = getDocument();
                Element root = d != null ? d.getDefaultRootElement() : null;
                int maxChars = 256;
                if (root != null) {
                    int count = Math.min(root.getElementCount(), 2000);
                    for (int i = 0; i < count; i++) {
                        Element line = root.getElement(i);
                        int len = line.getEndOffset() - line.getStartOffset();
                        if (len > maxChars) maxChars = len;
                    }
                }
                Component host = getContainer();
                Font font = host != null ? host.getFont() : null;
                int charW = 8;
                if (host != null && font != null) {
                    FontMetrics fm = host.getFontMetrics(font);
                    if (fm != null && fm.charWidth('m') > 0) charW = fm.charWidth('m');
                }
                return Math.max(2000f, (float) maxChars * charW);
            }
            return super.getPreferredSpan(axis);
        }

        @Override public void insertUpdate(DocumentEvent changes, Shape a, ViewFactory f) {
            if (isLarge()) {
                preferenceChanged(null, true, true);
                Component host = getContainer();
                if (host != null) host.repaint();
                return;
            }
            super.insertUpdate(changes, a, f);
        }

        @Override public void removeUpdate(DocumentEvent changes, Shape a, ViewFactory f) {
            if (isLarge()) {
                preferenceChanged(null, true, true);
                Component host = getContainer();
                if (host != null) host.repaint();
                return;
            }
            super.removeUpdate(changes, a, f);
        }
    }

    /**
     * Pre-enables fast mode (lineWrap=false, fast syntax style) on all text editors inside {@code root}
     * BEFORE JMeter calls {@code configure(el)} / {@code setText(hugeString)}, avoiding WrappedPlainView
     * freezing the EDT during {@code setText}.
     */
    static void preEnableFastModeForContainer(Component root) {
        if (root == null) return;
        if (root instanceof JTextComponent) {
            JTextComponent c = (JTextComponent) root;
            optimizeEditor(c);
            enableFastLargeMode(c, c.getDocument(), false);
        }
        if (root instanceof Container) {
            for (Component child : ((Container) root).getComponents()) {
                preEnableFastModeForContainer(child);
            }
        }
    }

    private static void restoreNormalMode(JTextComponent c) {
        c.putClientProperty(LARGE_ACTIVE_KEY, Boolean.FALSE);
        Object origWrap = c.getClientProperty(ORIG_WRAP_KEY);
        if (c instanceof JTextArea && origWrap instanceof Boolean) {
            boolean want = ((Boolean) origWrap).booleanValue();
            if (((JTextArea) c).getLineWrap() != want) {
                ((JTextArea) c).setLineWrap(want);
            }
        }
        Object origSyntax = c.getClientProperty(ORIG_SYNTAX_KEY);
        if (TextUndoSupport.isRSyntaxTextArea(c) && origSyntax instanceof String) {
            String cur = getSyntaxStyle(c);
            if (!origSyntax.equals(cur)) {
                setSyntaxStyle(c, (String) origSyntax);
            }
        }
    }

    private static boolean looksLikeJsonPrefix(Document doc) {
        try {
            int n = Math.min(64, doc.getLength());
            String head = doc.getText(0, n).trim();
            return head.startsWith("{") || head.startsWith("[");
        } catch (Exception ex) {
            return false;
        }
    }

    private static String getSyntaxStyle(JTextComponent c) {
        try {
            Method m = c.getClass().getMethod("getSyntaxEditingStyle");
            Object r = m.invoke(c);
            return r == null ? null : r.toString();
        } catch (Exception ex) {
            return null;
        }
    }

    private static void setSyntaxStyle(JTextComponent c, String style) {
        try {
            Method m = c.getClass().getMethod("setSyntaxEditingStyle", String.class);
            m.invoke(c, style);
        } catch (Exception ignore) { }
    }

    private interface TreePayloadMeasure {
        long sizeOf(TreePath path);
        String labelFor(long bytes);
        void beforeDispatch(TreePath path);
    }

    /** Wraps the main Test Plan tree so clicking a heavy sampler shows progress and cancels on rapid switch. */
    static void wrapMainPlanTree(final JTree tree, final Component anchor) {
        installDebouncedTreeSelection(tree, anchor, MAIN_TREE_WRAPPED_KEY, LARGE_TEXT_THRESHOLD, new TreePayloadMeasure() {
            @Override public long sizeOf(TreePath path) {
                return selectedNodePayloadSize(path);
            }
            @Override public String labelFor(long bytes) {
                return "Loading sampler payload (" + formatSize(bytes) + ")...";
            }
            @Override public void beforeDispatch(TreePath path) {
                GuiPackage gp = GuiPackage.getInstance();
                if (gp == null || path == null) return;
                Object last = path.getLastPathComponent();
                if (last instanceof JMeterTreeNode) {
                    TestElement el = ((JMeterTreeNode) last).getTestElement();
                    if (el != null) {
                        try {
                            JMeterGUIComponent gui = gp.getGui(el);
                            if (gui instanceof Component) {
                                scanComponentTree((Component) gui);
                                preEnableFastModeForContainer((Component) gui);
                            }
                        } catch (Throwable ignore) { }
                    }
                }
            }
        });
    }

    /** Wraps View Results Tree selection so large samples show progress and cancel cleanly on rapid re-click. */
    static void wrapViewResultsTree(final Container vrt) {
        if (vrt == null) return;
        JTree tree = findFirstTree(vrt);
        if (tree == null) return;
        installDebouncedTreeSelection(tree, vrt, VRT_WRAPPED_KEY, VRT_LARGE_RESPONSE_THRESHOLD, new TreePayloadMeasure() {
            @Override public long sizeOf(TreePath path) {
                return selectedSamplePayloadSize(path);
            }
            @Override public String labelFor(long bytes) {
                return "Loading large response (" + formatSize(bytes) + ")...";
            }
            @Override public void beforeDispatch(TreePath path) {
                scanComponentTree(vrt);
                preEnableFastModeForContainer(vrt);
            }
        });
    }

    private static void installDebouncedTreeSelection(final JTree tree, final Component anchor,
            final String flagKey, final int thresholdBytes, final TreePayloadMeasure measure) {
        if (tree == null || Boolean.TRUE.equals(tree.getClientProperty(flagKey))) return;
        final TreeSelectionListener[] originals = tree.getTreeSelectionListeners();
        if (originals == null || originals.length == 0) return;

        tree.putClientProperty(flagKey, Boolean.TRUE);
        final long[] lastRightClickMs = new long[1];
        tree.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isRightMouseButton(e)) {
                    lastRightClickMs[0] = System.currentTimeMillis();
                }
            }
        });
        for (TreeSelectionListener l : originals) {
            tree.removeTreeSelectionListener(l);
        }

        tree.addTreeSelectionListener(new TreeSelectionListener() {
            private Timer pendingTimer;
            private TreePath lastCommittedPath = tree.getSelectionPath();
            private boolean reverting;

            @Override public void valueChanged(final TreeSelectionEvent ev) {
                if (reverting) return;
                if (pendingTimer != null) {
                    pendingTimer.stop();
                    pendingTimer = null;
                }

                final TreePath newPath = ev.getNewLeadSelectionPath();
                long size = measure.sizeOf(newPath);
                boolean isRightClick = (System.currentTimeMillis() - lastRightClickMs[0]) < 250L;
                if (isRightClick || size < thresholdBytes) {
                    AsyncWork.cancelCurrent();
                    lastCommittedPath = newPath;
                    dispatchToOriginals(originals, ev);
                    return;
                }

                final long gen = AsyncWork.nextGeneration();
                AsyncWork.showProgress(anchor, measure.labelFor(size), gen, new Runnable() {
                    @Override public void run() {
                        if (pendingTimer != null) {
                            pendingTimer.stop();
                            pendingTimer = null;
                        }
                        // Revert tree selection back to last loaded item when user clicks Cancel
                        if (lastCommittedPath != null && !lastCommittedPath.equals(tree.getSelectionPath())) {
                            reverting = true;
                            try {
                                tree.setSelectionPath(lastCommittedPath);
                            } finally {
                                reverting = false;
                            }
                        }
                    }
                }, 0);

                pendingTimer = new Timer(VRT_DEBOUNCE_MS, new ActionListener() {
                    @Override public void actionPerformed(ActionEvent ae) {
                        pendingTimer = null;
                        if (AsyncWork.currentGeneration() != gen || !tree.isShowing()) {
                            AsyncWork.hideProgress(gen);
                            return;
                        }
                        lastCommittedPath = newPath;
                        measure.beforeDispatch(newPath);
                        dispatchToOriginals(originals, ev);
                        SwingUtilities.invokeLater(new Runnable() {
                            @Override public void run() {
                                AsyncWork.hideProgress(gen);
                            }
                        });
                    }
                });
                pendingTimer.setRepeats(false);
                pendingTimer.start();
            }
        });
    }

    static long selectedNodePayloadSize(TreePath path) {
        if (path == null) return 0L;
        Object last = path.getLastPathComponent();
        if (!(last instanceof JMeterTreeNode)) return 0L;
        TestElement el = ((JMeterTreeNode) last).getTestElement();
        if (el == null) return 0L;
        long total = 0L;
        PropertyIterator it = el.propertyIterator();
        while (it.hasNext()) {
            JMeterProperty p = it.next();
            if (p == null) continue;
            String name = p.getName();
            if ("RESPONSE_DATA".equals(name) || "REQUEST_DATA".equals(name)) {
                String v = p.getStringValue();
                if (v != null) total += v.length();
            } else if (p instanceof TestElementProperty) {
                TestElement sub = ((TestElementProperty) p).getElement();
                if (sub instanceof Arguments) {
                    Arguments args = (Arguments) sub;
                    for (int i = 0; i < args.getArgumentCount(); i++) {
                        String val = args.getArgument(i).getValue();
                        if (val != null) total += val.length();
                    }
                }
            }
        }
        return total;
    }

    private static void dispatchToOriginals(TreeSelectionListener[] listeners, TreeSelectionEvent ev) {
        for (TreeSelectionListener l : listeners) {
            try {
                l.valueChanged(ev);
            } catch (RuntimeException ignore) { }
        }
    }

    static long selectedSamplePayloadSize(TreePath path) {
        if (path == null) return 0L;
        Object last = path.getLastPathComponent();
        if (!(last instanceof DefaultMutableTreeNode)) return 0L;
        Object uo = ((DefaultMutableTreeNode) last).getUserObject();
        if (!(uo instanceof SampleResult)) return 0L;
        SampleResult sr = (SampleResult) uo;
        byte[] resp = sr.getResponseData();
        String req = sr.getSamplerData();
        return (resp != null ? resp.length : 0L) + (req != null ? req.length() : 0L);
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return (bytes / 1024L) + " KB";
    }

    private static JTree findFirstTree(Container root) {
        for (Component c : root.getComponents()) {
            if (c instanceof JTree) return (JTree) c;
            if (c instanceof Container) {
                JTree t = findFirstTree((Container) c);
                if (t != null) return t;
            }
        }
        return null;
    }
}
