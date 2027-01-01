package com.studio.jmeter.compare;

import com.studio.jmeter.compare.JmxCompare.CompareResult;
import com.studio.jmeter.compare.JmxCompare.Options;
import com.studio.jmeter.compare.JmxCompare.SamplerDiff;
import com.studio.jmeter.compare.JmxCompare.Status;
import com.studio.jmeter.compare.JmxDiffBuilder.DiffRow;
import com.studio.jmeter.compare.JmxDiffBuilder.LineHighlight;
import com.studio.jmeter.compare.JmxDiffBuilder.PairDiff;
import com.studio.jmeter.compare.JmxMerger.ApplyOptions;
import com.studio.jmeter.compare.JmxMerger.CorrelationDictionary;
import com.studio.jmeter.compare.JmxMerger.MergeReport;
import com.studio.jmeter.compare.JmxScript.SamplerDef;
import com.studio.jmeter.ui.GlassPalette;
import com.studio.jmeter.ui.Gui;
import com.studio.jmeter.ui.StudioUi;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JTree;
import javax.swing.SwingWorker;
import javax.swing.event.TreeSelectionEvent;
import javax.swing.event.TreeSelectionListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import org.apache.jmeter.gui.GuiPackage;
import org.apache.jmeter.gui.tree.JMeterTreeNode;

/**
 * Side-by-side Base Script vs Compare Script JMX comparison window:
 * - Maximizable/resizable JFrame.
 * - Thread Group and Transaction filters strictly scope both the trees and comparison.
 * - Auto-matches Compare Script's Thread Group / Transaction to Base Script's selection.
 * - Click any highlighted sampler ([NEW], [REMOVED], [CHANGED]) in the tree to view bottom diff logs.
 * - Bottom actions: Export Changes (CSV), Merge to Base, Merge All.
 */
public final class JmxCompareDialog extends JFrame {
    private static final String ALL_GROUPS = "All Thread Groups";
    private static final String ALL_TX = "All Transactions";

    private static JmxCompareDialog instance;
    private static File lastDir;
    private static String lastBasePath = "";
    private static String lastComparePath = "";

    // Top aligned script inputs
    private final JTextField basePathField = new JTextField(20);
    private final JButton baseBrowseBtn = StudioUi.secondaryButton("Browse...");
    private final JCheckBox useLoadedPlanChk = new JCheckBox("Use Loaded Plan", true);

    private final JTextField comparePathField = new JTextField(20);
    private final JButton compareBrowseBtn = StudioUi.secondaryButton("Browse...");

    // Summary & toolbar bar (Compare placed right before Refresh; no Prev/Next Diff)
    private final JLabel countNew = new JLabel("0 New");
    private final JLabel countChanged = new JLabel("0 Changed");
    private final JLabel countRemoved = new JLabel("0 Removed");
    private final JLabel countSame = new JLabel("0 Same");
    private final JLabel diffSummaryBanner = new JLabel("Choose Base Script and Compare Script, then click Compare.");
    private final JCheckBox changesOnlyChk = new JCheckBox("Changes Only", false);
    private final JButton compareBtn = StudioUi.primaryButton("Compare");
    private final JButton refreshBtn = StudioUi.secondaryButton("Refresh");

    // Left = Base Script controls & views
    private final JComboBox<String> baseTgCombo = new JComboBox<String>(new String[]{ALL_GROUPS});
    private final JComboBox<String> baseTxCombo = new JComboBox<String>(new String[]{ALL_TX});
    private final DefaultMutableTreeNode baseRoot = new DefaultMutableTreeNode("Base Script");
    private final DefaultTreeModel baseTreeModel = new DefaultTreeModel(baseRoot);
    private final JTree baseTree = new JTree(baseTreeModel);
    private final JTextPane baseDiffPane = createDiffPane();

    // Right = Compare Script controls & views
    private final JComboBox<String> compareTgCombo = new JComboBox<String>(new String[]{ALL_GROUPS});
    private final JComboBox<String> compareTxCombo = new JComboBox<String>(new String[]{ALL_TX});
    private final DefaultMutableTreeNode compareRoot = new DefaultMutableTreeNode("Compare Script");
    private final DefaultTreeModel compareTreeModel = new DefaultTreeModel(compareRoot);
    private final JTree compareTree = new JTree(compareTreeModel);
    private final JTextPane compareDiffPane = createDiffPane();

    // Bottom bar (Export Changes, Merge to Base)
    private final JLabel mergeScopeLabel = new JLabel("Select a filter or click a highlighted sampler above.");
    private final JButton exportCsvBtn = StudioUi.secondaryButton("Export Changes");
    private final JButton mergeToBaseBtn = StudioUi.primaryButton("Merge to Base");

    // State
    private JmxScript fullBaseScript;
    private JmxScript fullCompareScript;
    private CompareResult fullResult;
    private CompareResult activeResult;
    private File lastBaseFile;
    private boolean baseFromOpenPlan;
    private boolean syncingUi;
    private boolean baseLoading;
    private boolean compareLoading;
    private int baseLoadToken;
    private int compareLoadToken;
    private int compareTaskToken;

    private final Map<SamplerDef, SamplerDiff> diffByBase = new IdentityHashMap<SamplerDef, SamplerDiff>();
    private final Map<SamplerDef, SamplerDiff> diffByCompare = new IdentityHashMap<SamplerDef, SamplerDiff>();

    public static void open() {
        if (GuiPackage.getInstance() == null) return;
        if (instance == null || !instance.isDisplayable()) instance = new JmxCompareDialog();
        instance.refreshOnOpen();
        instance.setVisible(true);
        if ((instance.getExtendedState() & JFrame.ICONIFIED) != 0) {
            instance.setExtendedState(instance.getExtendedState() & ~JFrame.ICONIFIED);
        }
        instance.toFront();
    }

    private JmxCompareDialog() {
        super("Studio - Compare JMX");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setResizable(true);
        java.awt.Frame owner = Gui.frame();
        if (owner != null && !owner.getIconImages().isEmpty()) {
            setIconImages(owner.getIconImages());
        }
        java.awt.Rectangle usable = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int initW = Math.min(1280, Math.max(820, (int) (usable.width * 0.94)));
        int initH = Math.min(800, Math.max(520, (int) (usable.height * 0.92)));
        setSize(initW, initH);
        setMinimumSize(new Dimension(Math.min(820, initW), Math.min(520, initH)));
        setLocationRelativeTo(owner);

        useLoadedPlanChk.setOpaque(false);
        changesOnlyChk.setOpaque(false);

        if (!lastBasePath.isEmpty()) basePathField.setText(lastBasePath);
        if (!lastComparePath.isEmpty()) comparePathField.setText(lastComparePath);

        Dimension browseSize = new Dimension(96, 26);
        baseBrowseBtn.setPreferredSize(browseSize);
        compareBrowseBtn.setPreferredSize(browseSize);

        useLoadedPlanChk.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                updateBaseInputMode(false);
                if (useLoadedPlanChk.isSelected() && useLoadedPlanChk.isEnabled()) {
                    applyLoadedSide(true, fullBaseScript, null, true);
                    tryCompareLoadedScriptsAsync();
                } else {
                    String p1 = basePathField.getText().trim();
                    if (!p1.isEmpty() && !p1.startsWith("[Loaded in JMeter]")) {
                        File bf = new File(p1);
                        if (bf.isFile()) {
                            loadSideAsync(true, bf, true);
                        }
                    }
                }
            }
        });

        baseBrowseBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (chooseJmx(basePathField, true)) {
                    useLoadedPlanChk.setSelected(false);
                    updateBaseInputMode(false);
                    loadSideAsync(true, new File(basePathField.getText().trim()), true);
                }
            }
        });

        compareBrowseBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (chooseJmx(comparePathField, false)) {
                    loadSideAsync(false, new File(comparePathField.getText().trim()), true);
                }
            }
        });

        compareBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                runCompare(true);
            }
        });

        refreshBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                refreshOpenPlanAvailability(false);
                runCompare(false);
            }
        });

        changesOnlyChk.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                recompareAndUpdateTrees();
            }
        });

        // Top aligned script picker card
        JPanel topCard = StudioUi.cardPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(3, 6, 3, 6);
        g.anchor = GridBagConstraints.WEST;

        g.gridx = 0; g.gridy = 0; g.weightx = 0; g.fill = GridBagConstraints.NONE;
        topCard.add(boldLabel("Base Script:"), g);
        g.gridx = 1; g.weightx = 1; g.fill = GridBagConstraints.HORIZONTAL;
        basePathField.setMinimumSize(new Dimension(120, 26));
        topCard.add(basePathField, g);
        g.gridx = 2; g.weightx = 0; g.fill = GridBagConstraints.NONE;
        topCard.add(baseBrowseBtn, g);
        g.gridx = 3;
        topCard.add(useLoadedPlanChk, g);

        g.gridx = 0; g.gridy = 1; g.weightx = 0; g.fill = GridBagConstraints.NONE;
        topCard.add(boldLabel("Compare Script:"), g);
        g.gridx = 1; g.weightx = 1; g.fill = GridBagConstraints.HORIZONTAL;
        comparePathField.setMinimumSize(new Dimension(120, 26));
        topCard.add(comparePathField, g);
        g.gridx = 2; g.weightx = 0; g.fill = GridBagConstraints.NONE;
        topCard.add(compareBrowseBtn, g);
        g.gridx = 3;
        JPanel alignSpacer = new JPanel();
        alignSpacer.setOpaque(false);
        alignSpacer.setPreferredSize(useLoadedPlanChk.getPreferredSize());
        topCard.add(alignSpacer, g);

        // Summary & toolbar bar: keep toolbar controls pinned right and status banner on its own row
        // so buttons are never clipped or pushed off-screen on laptop displays.
        JPanel toolbarRow = new JPanel(new BorderLayout(8, 0));
        toolbarRow.setOpaque(false);

        JPanel dotsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
        dotsPanel.setOpaque(false);
        setupDot(countNew, StudioUi.validDotColor());
        setupDot(countChanged, StudioUi.warnDotColor());
        setupDot(countRemoved, StudioUi.errorDotColor());
        setupDot(countSame, StudioUi.mutedForeground());
        dotsPanel.add(countNew);
        dotsPanel.add(countChanged);
        dotsPanel.add(countRemoved);
        dotsPanel.add(countSame);

        JPanel navPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        navPanel.setOpaque(false);
        navPanel.add(changesOnlyChk);
        navPanel.add(compareBtn);
        navPanel.add(refreshBtn);

        toolbarRow.add(dotsPanel, BorderLayout.WEST);
        toolbarRow.add(navPanel, BorderLayout.EAST);

        diffSummaryBanner.setForeground(StudioUi.mutedForeground());
        diffSummaryBanner.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
        diffSummaryBanner.setMinimumSize(new Dimension(0, 18));

        JPanel summaryBar = new JPanel(new BorderLayout(0, 2));
        summaryBar.setOpaque(false);
        summaryBar.add(toolbarRow, BorderLayout.NORTH);
        summaryBar.add(diffSummaryBanner, BorderLayout.SOUTH);

        JPanel northPanel = new JPanel(new BorderLayout(0, 4));
        northPanel.setOpaque(false);
        northPanel.add(topCard, BorderLayout.CENTER);
        northPanel.add(summaryBar, BorderLayout.SOUTH);

        // Trees & dropdowns
        configureTree(baseTree, true);
        configureTree(compareTree, false);

        baseTgCombo.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (!syncingUi) onBaseThreadGroupChanged();
            }
        });
        baseTxCombo.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (!syncingUi) onBaseTransactionChanged();
            }
        });
        compareTgCombo.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (!syncingUi) onCompareThreadGroupChanged();
            }
        });
        compareTxCombo.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (!syncingUi) onCompareTransactionChanged();
            }
        });

        baseTree.addTreeSelectionListener(new TreeSelectionListener() {
            @Override public void valueChanged(TreeSelectionEvent e) {
                if (!syncingUi) onTreeSelectionChanged(true);
            }
        });
        compareTree.addTreeSelectionListener(new TreeSelectionListener() {
            @Override public void valueChanged(TreeSelectionEvent e) {
                if (!syncingUi) onTreeSelectionChanged(false);
            }
        });
        baseTree.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && baseFromOpenPlan) {
                    TreePath p = baseTree.getSelectionPath();
                    if (p != null) {
                        Object uo = ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject();
                        if (uo instanceof TreeSamplerMeta && ((TreeSamplerMeta) uo).sampler.treeNode != null) {
                            Gui.select(((TreeSamplerMeta) uo).sampler.treeNode);
                        }
                    }
                }
            }
        });

        JScrollPane baseDiffScroll = StudioUi.smoothScroll(baseDiffPane);
        JScrollPane compareDiffScroll = StudioUi.smoothScroll(compareDiffPane);
        compareDiffScroll.getVerticalScrollBar().setModel(baseDiffScroll.getVerticalScrollBar().getModel());
        compareDiffScroll.getHorizontalScrollBar().setModel(baseDiffScroll.getHorizontalScrollBar().getModel());

        JPanel leftColumn = buildScriptColumn(
                "Base Script", baseTgCombo, baseTxCombo, baseTree, baseDiffScroll);
        JPanel rightColumn = buildScriptColumn(
                "Compare Script", compareTgCombo, compareTxCombo, compareTree, compareDiffScroll);

        JSplitPane centerSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftColumn, rightColumn);
        centerSplit.setResizeWeight(0.5);
        centerSplit.setBorder(null);
        centerSplit.setContinuousLayout(true);

        // Bottom clean bar: ONLY Export Changes and Merge to Base
        JPanel bottomBar = new JPanel(new BorderLayout(8, 0));
        bottomBar.setOpaque(false);
        bottomBar.setBorder(BorderFactory.createEmptyBorder(4, 2, 0, 2));
        mergeScopeLabel.setForeground(StudioUi.mutedForeground());
        mergeScopeLabel.setMinimumSize(new Dimension(0, 18));
        bottomBar.add(mergeScopeLabel, BorderLayout.CENTER);

        JPanel actionBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        actionBtns.setOpaque(false);
        actionBtns.add(exportCsvBtn);
        actionBtns.add(mergeToBaseBtn);
        bottomBar.add(actionBtns, BorderLayout.EAST);

        exportCsvBtn.setEnabled(false);
        mergeToBaseBtn.setEnabled(false);

        exportCsvBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) { exportChangesToCsv(); }
        });
        mergeToBaseBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) { mergeFilteredToBase(); }
        });

        JPanel root = new JPanel(new BorderLayout(StudioUi.GAP, StudioUi.GAP));
        root.setBorder(StudioUi.outerBorder());
        root.add(northPanel, BorderLayout.NORTH);
        root.add(centerSplit, BorderLayout.CENTER);
        root.add(bottomBar, BorderLayout.SOUTH);
        setContentPane(root);
    }

    private static JPanel buildScriptColumn(String title, JComboBox<String> tgBox,
            JComboBox<String> txBox, JTree tree, JScrollPane diffScroll) {
        JPanel selectorRow = new JPanel(new GridBagLayout());
        selectorRow.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 3, 2, 3);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0; c.gridy = 0; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        selectorRow.add(boldLabel("Thread Group:"), c);
        c.gridx = 1; c.weightx = 0.45; c.fill = GridBagConstraints.HORIZONTAL;
        selectorRow.add(tgBox, c);
        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        selectorRow.add(boldLabel("Transaction:"), c);
        c.gridx = 3; c.weightx = 0.55; c.fill = GridBagConstraints.HORIZONTAL;
        selectorRow.add(txBox, c);

        JScrollPane treeScroll = StudioUi.smoothScroll(tree);
        treeScroll.setBorder(BorderFactory.createTitledBorder(title + " Structure (Thread Group / Transaction / Samplers)"));
        treeScroll.setPreferredSize(new Dimension(220, 180));
        treeScroll.setMinimumSize(new Dimension(160, 100));

        diffScroll.setBorder(BorderFactory.createTitledBorder(title + " Details (Selected Sampler Diff)"));

        JSplitPane vSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, treeScroll, diffScroll);
        vSplit.setDividerLocation(185);
        vSplit.setResizeWeight(0.35);
        vSplit.setBorder(null);
        vSplit.setContinuousLayout(true);

        JPanel col = new JPanel(new BorderLayout(0, 4));
        col.setOpaque(false);
        col.add(selectorRow, BorderLayout.NORTH);
        col.add(vSplit, BorderLayout.CENTER);
        return col;
    }

    private void configureTree(JTree tree, boolean isBase) {
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setRowHeight(22);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.setCellRenderer(new StructureTreeRenderer(isBase));
    }

    private void refreshOnOpen() {
        refreshOpenPlanAvailability(true);
        boolean openMode = useLoadedPlanChk.isSelected() && useLoadedPlanChk.isEnabled();
        boolean baseFileReady = !openMode && new File(basePathField.getText().trim()).isFile();
        boolean compFileReady = new File(comparePathField.getText().trim()).isFile();

        if (openMode && fullBaseScript != null) {
            applyLoadedSide(true, fullBaseScript, null, true);
        } else if (baseFileReady) {
            loadSideAsync(true, new File(basePathField.getText().trim()), false);
        } else {
            fullBaseScript = null;
            baseFromOpenPlan = false;
            lastBaseFile = null;
            baseRoot.removeAllChildren();
            baseTreeModel.reload();
        }

        if (compFileReady) {
            loadSideAsync(false, new File(comparePathField.getText().trim()), false);
        } else {
            fullCompareScript = null;
            compareRoot.removeAllChildren();
            compareTreeModel.reload();
        }

        if ((!openMode && !baseFileReady) || !compFileReady) {
            fullResult = null;
            activeResult = null;
            diffByBase.clear();
            diffByCompare.clear();
            clearDiffView();
            updateCounts(0, 0, 0, 0);
            diffSummaryBanner.setText(openMode || baseFileReady
                    ? "Base Script loaded. Choose Compare Script to load and compare."
                    : (compFileReady
                        ? "Compare Script loaded. Choose Base Script to load and compare."
                        : "Choose Base Script (or load one in JMeter) and Compare Script."));
        }
    }

    private void refreshOpenPlanAvailability(boolean autoSwitchMode) {
        GuiPackage gp = GuiPackage.getInstance();
        JmxScript open = JmxScript.fromOpenPlan();
        String name = (gp != null && gp.getTestPlanFile() != null)
                ? new File(gp.getTestPlanFile()).getName() : "Current JMeter Plan";
        if (open.samplers.isEmpty()) {
            useLoadedPlanChk.setEnabled(false);
            useLoadedPlanChk.setText("Use Loaded Plan");
            if (autoSwitchMode) useLoadedPlanChk.setSelected(false);
        } else {
            useLoadedPlanChk.setEnabled(true);
            useLoadedPlanChk.setText("Use Loaded Plan");
            if (autoSwitchMode) useLoadedPlanChk.setSelected(true);
        }
        updateBaseInputMode(autoSwitchMode, name, open);
    }

    private void updateBaseInputMode(boolean init) {
        GuiPackage gp = GuiPackage.getInstance();
        JmxScript open = JmxScript.fromOpenPlan();
        String name = (gp != null && gp.getTestPlanFile() != null)
                ? new File(gp.getTestPlanFile()).getName() : "Current JMeter Plan";
        updateBaseInputMode(init, name, open);
    }

    private void updateBaseInputMode(boolean init, String loadedName, JmxScript open) {
        boolean loadedMode = useLoadedPlanChk.isSelected() && useLoadedPlanChk.isEnabled();
        basePathField.setEditable(!loadedMode);
        if (loadedMode) {
            basePathField.setText("[Loaded in JMeter] " + loadedName + " (" + open.samplers.size() + " samplers)");
            fullBaseScript = open;
            baseFromOpenPlan = true;
            lastBaseFile = null;
        } else if (basePathField.getText().startsWith("[Loaded in JMeter]")) {
            basePathField.setText(lastBasePath);
        }
    }

    private boolean chooseJmx(JTextField field, boolean isBase) {
        JFileChooser fc = new JFileChooser(lastDir != null ? lastDir : defaultDir());
        fc.setDialogTitle(isBase ? "Choose Base Script (.jmx)" : "Choose Compare Script (.jmx)");
        fc.setFileFilter(new FileNameExtensionFilter("JMeter Test Plan (*.jmx)", "jmx"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return false;
        File f = fc.getSelectedFile();
        lastDir = f.getParentFile();
        field.setText(f.getAbsolutePath());
        if (isBase) lastBasePath = f.getAbsolutePath();
        else lastComparePath = f.getAbsolutePath();
        return true;
    }

    private static File defaultDir() {
        GuiPackage gp = GuiPackage.getInstance();
        if (gp != null && gp.getTestPlanFile() != null) {
            File p = new File(gp.getTestPlanFile()).getParentFile();
            if (p != null && p.isDirectory()) return p;
        }
        return new File(System.getProperty("user.home"));
    }

    private void loadSideAsync(final boolean isBase, final File file, final boolean triggerCompareWhenReady) {
        if (file == null || !file.isFile()) return;
        final int token = isBase ? ++baseLoadToken : ++compareLoadToken;
        if (isBase) {
            baseLoading = true;
            lastBasePath = file.getAbsolutePath();
        } else {
            compareLoading = true;
            lastComparePath = file.getAbsolutePath();
        }
        // Invalidate stale comparison while reloading one side
        compareTaskToken++;
        fullResult = null;
        activeResult = null;
        diffByBase.clear();
        diffByCompare.clear();
        updateCounts(0, 0, 0, 0);
        updateLoadingStatus();

        SwingWorker<JmxScript, Void> worker = new SwingWorker<JmxScript, Void>() {
            @Override protected JmxScript doInBackground() throws Exception {
                return JmxScript.fromFile(file);
            }

            @Override protected void done() {
                if ((isBase && token != baseLoadToken) || (!isBase && token != compareLoadToken)) {
                    return; // superseded by a newer load
                }
                if (isBase) baseLoading = false;
                else compareLoading = false;

                try {
                    JmxScript loaded = get();
                    applyLoadedSide(isBase, loaded, file, false);
                    if (triggerCompareWhenReady || (fullBaseScript != null && fullCompareScript != null)) {
                        tryCompareLoadedScriptsAsync();
                    } else {
                        updateLoadingStatus();
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String label = isBase ? "Base Script" : "Compare Script";
                    diffSummaryBanner.setText("Failed to load " + label + ".");
                    updateLoadingCursor();
                    Gui.error(JmxCompareDialog.this, "Failed to load " + label + ":\n" + cause.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void applyLoadedSide(boolean isBase, JmxScript script, File sourceFile, boolean fromOpenPlan) {
        if (isBase) {
            fullBaseScript = script;
            lastBaseFile = sourceFile;
            baseFromOpenPlan = fromOpenPlan;
        } else {
            fullCompareScript = script;
        }

        syncingUi = true;
        try {
            if (isBase) {
                String prevTg = selectedCombo(baseTgCombo, ALL_GROUPS);
                String prevTx = selectedCombo(baseTxCombo, ALL_TX);
                populateTgCombo(baseTgCombo, fullBaseScript, prevTg);
                populateTxCombo(baseTxCombo, fullBaseScript, selectedCombo(baseTgCombo, ALL_GROUPS), prevTx);
                buildFilteredTree(baseRoot, baseTreeModel, baseTree,
                        fullBaseScript != null ? fullBaseScript.subset(selectedCombo(baseTgCombo, ALL_GROUPS), selectedCombo(baseTxCombo, ALL_TX)) : null,
                        true);
            } else {
                String prevTg = selectedCombo(compareTgCombo, ALL_GROUPS);
                String prevTx = selectedCombo(compareTxCombo, ALL_TX);
                populateTgCombo(compareTgCombo, fullCompareScript, prevTg);
                populateTxCombo(compareTxCombo, fullCompareScript, selectedCombo(compareTgCombo, ALL_GROUPS), prevTx);
                buildFilteredTree(compareRoot, compareTreeModel, compareTree,
                        fullCompareScript != null ? fullCompareScript.subset(selectedCombo(compareTgCombo, ALL_GROUPS), selectedCombo(compareTxCombo, ALL_TX)) : null,
                        false);
            }
        } finally {
            syncingUi = false;
        }
        updateLoadingStatus();
    }

    private void updateLoadingStatus() {
        updateLoadingCursor();
        if (baseLoading && compareLoading) {
            diffSummaryBanner.setText("Loading Base Script and Compare Script in parallel...");
        } else if (baseLoading) {
            diffSummaryBanner.setText("Loading Base Script...");
        } else if (compareLoading) {
            diffSummaryBanner.setText("Loading Compare Script...");
        } else if (fullBaseScript != null && fullCompareScript == null) {
            diffSummaryBanner.setText("Base Script loaded (" + fullBaseScript.samplers.size() + " samplers). Choose Compare Script to compare.");
        } else if (fullBaseScript == null && fullCompareScript != null) {
            diffSummaryBanner.setText("Compare Script loaded (" + fullCompareScript.samplers.size() + " samplers). Choose Base Script to compare.");
        }
    }

    private void updateLoadingCursor() {
        boolean busy = baseLoading || compareLoading;
        compareBtn.setEnabled(!busy);
        setCursor(busy ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) : Cursor.getDefaultCursor());
    }

    private void runCompare(boolean interactivePrompt) {
        final boolean openMode = useLoadedPlanChk.isSelected() && useLoadedPlanChk.isEnabled();
        File baseFile = null;
        if (openMode) {
            JmxScript openSnapshot = JmxScript.fromOpenPlan();
            if (openSnapshot.samplers.isEmpty()) {
                if (interactivePrompt) Gui.info(this, "No HTTP samplers in Loaded Plan. Browse a Base Script .jmx file.");
                return;
            }
            applyLoadedSide(true, openSnapshot, null, true);
        } else {
            String p1 = basePathField.getText().trim();
            if (p1.isEmpty() || p1.startsWith("[Loaded in JMeter]")) {
                if (interactivePrompt) Gui.info(this, "Please select a Base Script (.jmx) using Browse...");
                return;
            }
            baseFile = new File(p1);
            if (!baseFile.isFile()) {
                if (interactivePrompt) Gui.error(this, "Base Script not found:\n" + p1);
                return;
            }
        }

        String p2 = comparePathField.getText().trim();
        File compareFile = null;
        if (!p2.isEmpty()) {
            compareFile = new File(p2);
            if (!compareFile.isFile()) {
                if (interactivePrompt) Gui.error(this, "Compare Script not found:\n" + p2);
                compareFile = null;
            }
        }

        // Launch both file loads concurrently in parallel; each tree populates as soon as its side finishes.
        if (baseFile != null) {
            loadSideAsync(true, baseFile, true);
        }
        if (compareFile != null) {
            loadSideAsync(false, compareFile, true);
        } else if (interactivePrompt) {
            Gui.info(this, "Please select a Compare Script (.jmx) using Browse...");
        }

        if (openMode && compareFile == null && fullCompareScript != null) {
            tryCompareLoadedScriptsAsync();
        }
    }

    private void tryCompareLoadedScriptsAsync() {
        if (baseLoading || compareLoading || fullBaseScript == null || fullCompareScript == null) {
            updateLoadingStatus();
            return;
        }
        final JmxScript baseSnap = fullBaseScript;
        final JmxScript cmpSnap = fullCompareScript;
        final int token = ++compareTaskToken;

        compareBtn.setEnabled(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        diffSummaryBanner.setText("Comparing scripts...");

        SwingWorker<CompareResult, Void> worker = new SwingWorker<CompareResult, Void>() {
            @Override protected CompareResult doInBackground() {
                return JmxCompare.compare(baseSnap, cmpSnap, compareOptions(false));
            }

            @Override protected void done() {
                if (token != compareTaskToken) return;
                compareBtn.setEnabled(true);
                setCursor(Cursor.getDefaultCursor());
                try {
                    fullResult = get();
                    String prevBaseTg = selectedCombo(baseTgCombo, ALL_GROUPS);
                    String prevBaseTx = selectedCombo(baseTxCombo, ALL_TX);

                    syncingUi = true;
                    try {
                        populateTgCombo(baseTgCombo, fullBaseScript, prevBaseTg);
                        populateTxCombo(baseTxCombo, fullBaseScript, selectedCombo(baseTgCombo, ALL_GROUPS), prevBaseTx);
                        populateTgCombo(compareTgCombo, fullCompareScript, ALL_GROUPS);
                        populateTxCombo(compareTxCombo, fullCompareScript, ALL_GROUPS, ALL_TX);
                        matchCompareFilterToBaseFilter();
                    } finally {
                        syncingUi = false;
                    }
                    recompareAndUpdateTrees();
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    diffSummaryBanner.setText("Comparison failed.");
                    Gui.error(JmxCompareDialog.this, "Failed to compare scripts:\n" + cause.getMessage());
                }
            }
        };
        worker.execute();
    }

    private static Options compareOptions(boolean scopedMode) {
        Options opts = new Options();
        opts.skipCorrelated = true;
        opts.ignoreVolatileHeaders = true;
        opts.includeValueChanges = true;
        opts.ignoreDisabled = false;
        opts.matchByNameWhenUnmatched = scopedMode;
        return opts;
    }

    private void onBaseThreadGroupChanged() {
        if (fullBaseScript == null || fullCompareScript == null) return;
        syncingUi = true;
        try {
            String selTg = selectedCombo(baseTgCombo, ALL_GROUPS);
            populateTxCombo(baseTxCombo, fullBaseScript, selTg, ALL_TX);
            matchCompareFilterToBaseFilter();
        } finally {
            syncingUi = false;
        }
        recompareAndUpdateTrees();
    }

    private void onBaseTransactionChanged() {
        if (fullBaseScript == null || fullCompareScript == null) return;
        syncingUi = true;
        try {
            matchCompareFilterToBaseFilter();
        } finally {
            syncingUi = false;
        }
        recompareAndUpdateTrees();
    }

    private void onCompareThreadGroupChanged() {
        if (fullBaseScript == null || fullCompareScript == null) return;
        syncingUi = true;
        try {
            String selTg = selectedCombo(compareTgCombo, ALL_GROUPS);
            populateTxCombo(compareTxCombo, fullCompareScript, selTg, ALL_TX);
        } finally {
            syncingUi = false;
        }
        recompareAndUpdateTrees();
    }

    private void onCompareTransactionChanged() {
        if (fullBaseScript == null || fullCompareScript == null) return;
        recompareAndUpdateTrees();
    }

    /**
     * Applies user's exact Base -> Compare lookup rules:
     * 1) TG match + TX match -> select matched TG + matched TX in Compare
     * 2) TG match + TX not match (or Base TX is All) -> select matched TG + All Transactions in Compare
     * 3) TG not match + TX match -> find Compare TG containing matched TX, select that TG + matched TX
     * 4) Neither matches -> All Thread Groups + All Transactions in Compare
     */
    private void matchCompareFilterToBaseFilter() {
        if (fullCompareScript == null) return;
        String bTg = selectedCombo(baseTgCombo, ALL_GROUPS);
        String bTx = selectedCombo(baseTxCombo, ALL_TX);

        boolean allBaseTg = ALL_GROUPS.equals(bTg);
        boolean allBaseTx = ALL_TX.equals(bTx);

        if (allBaseTg && allBaseTx) {
            selectComboIfPresent(compareTgCombo, ALL_GROUPS);
            populateTxCombo(compareTxCombo, fullCompareScript, ALL_GROUPS, ALL_TX);
            return;
        }

        String rawBaseTg = stripOccurrenceSuffix(bTg);
        String matchedCmpTg = allBaseTg ? null : findIgnoreCase(fullCompareScript.threadGroupFilters, bTg);
        if (matchedCmpTg == null && !allBaseTg) {
            matchedCmpTg = findIgnoreCase(fullCompareScript.threadGroupFilters, rawBaseTg);
        }
        String matchedCmpTx = allBaseTx ? null : findIgnoreCase(fullCompareScript.transactions, bTx);

        if (matchedCmpTg != null) {
            selectComboIfPresent(compareTgCombo, matchedCmpTg);
            if (matchedCmpTx != null
                    && findIgnoreCase(fullCompareScript.transactionsForThreadGroup(matchedCmpTg), bTx) != null) {
                populateTxCombo(compareTxCombo, fullCompareScript, matchedCmpTg, matchedCmpTx);
            } else {
                // Rule 2: TG matched, TX did not match -> matched TG + All Transactions
                populateTxCombo(compareTxCombo, fullCompareScript, matchedCmpTg, ALL_TX);
            }
        } else if (matchedCmpTx != null) {
            // Rule 3: TG did not match, TX matched -> find TG containing matched TX
            Set<String> tgsContainingTx = new LinkedHashSet<String>();
            for (SamplerDef s : fullCompareScript.samplers) {
                if (s.transaction.equalsIgnoreCase(matchedCmpTx)) {
                    tgsContainingTx.add(fullCompareScript.threadGroupFilterFor(s));
                }
            }
            String chosenTg = tgsContainingTx.size() == 1 ? tgsContainingTx.iterator().next() : ALL_GROUPS;
            selectComboIfPresent(compareTgCombo, chosenTg);
            populateTxCombo(compareTxCombo, fullCompareScript, chosenTg, matchedCmpTx);
        } else {
            // Rule 4: Neither TG nor TX matches
            selectComboIfPresent(compareTgCombo, ALL_GROUPS);
            populateTxCombo(compareTxCombo, fullCompareScript, ALL_GROUPS, ALL_TX);
        }
    }

    private void onTreeSelectionChanged(boolean isBase) {
        JTree tree = isBase ? baseTree : compareTree;
        TreePath path = tree.getSelectionPath();
        if (path == null || fullBaseScript == null || fullCompareScript == null) return;
        Object uo = ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();

        if (uo instanceof TreeSamplerMeta) {
            SamplerDef clicked = ((TreeSamplerMeta) uo).sampler;
            SamplerDiff sd = isBase ? diffByBase.get(clicked) : diffByCompare.get(clicked);
            if (sd != null) {
                showSelectedSamplerDiff(sd, isBase);
            }
            return;
        }

        if (uo instanceof TreeGroupMeta) {
            TreeGroupMeta gm = (TreeGroupMeta) uo;
            syncingUi = true;
            try {
                if (isBase) {
                    if (gm.isTransaction) {
                        selectComboIfPresent(baseTgCombo, gm.threadGroup);
                        populateTxCombo(baseTxCombo, fullBaseScript, selectedCombo(baseTgCombo, ALL_GROUPS), gm.name);
                    } else {
                        selectComboIfPresent(baseTgCombo, gm.name);
                        populateTxCombo(baseTxCombo, fullBaseScript, selectedCombo(baseTgCombo, ALL_GROUPS), ALL_TX);
                    }
                    matchCompareFilterToBaseFilter();
                } else {
                    if (gm.isTransaction) {
                        selectComboIfPresent(compareTgCombo, gm.threadGroup);
                        populateTxCombo(compareTxCombo, fullCompareScript, selectedCombo(compareTgCombo, ALL_GROUPS), gm.name);
                    } else {
                        selectComboIfPresent(compareTgCombo, gm.name);
                        populateTxCombo(compareTxCombo, fullCompareScript, selectedCombo(compareTgCombo, ALL_GROUPS), ALL_TX);
                    }
                }
            } finally {
                syncingUi = false;
            }
            recompareAndUpdateTrees();
        }
    }

    private void recompareAndUpdateTrees() {
        if (fullBaseScript == null || fullCompareScript == null) return;

        String bTg = selectedCombo(baseTgCombo, ALL_GROUPS);
        String bTx = selectedCombo(baseTxCombo, ALL_TX);
        String cTg = selectedCombo(compareTgCombo, ALL_GROUPS);
        String cTx = selectedCombo(compareTxCombo, ALL_TX);

        boolean fullScope = ALL_GROUPS.equals(bTg) && ALL_TX.equals(bTx)
                && ALL_GROUPS.equals(cTg) && ALL_TX.equals(cTx);

        JmxScript baseFiltered = fullBaseScript.subset(bTg, bTx);
        JmxScript cmpFiltered = fullCompareScript.subset(cTg, cTx);

        if (fullScope && fullResult != null) {
            activeResult = fullResult;
        } else {
            activeResult = JmxCompare.compare(baseFiltered, cmpFiltered, compareOptions(true));
        }

        indexActiveDiffs();

        syncingUi = true;
        try {
            // Strictly build trees ONLY for the filtered subset so user isn't distracted by unrelated items!
            buildFilteredTree(baseRoot, baseTreeModel, baseTree, baseFiltered, true);
            buildFilteredTree(compareRoot, compareTreeModel, compareTree, cmpFiltered, false);
        } finally {
            syncingUi = false;
        }

        // Clear bottom detail logs until user clicks a highlighted/sampler node in the tree!
        clearDiffView();
        updateScopeStatusBanner(bTg, bTx, cTg, cTx, fullScope);
        exportCsvBtn.setEnabled(hasExportableChanges(activeResult));
        mergeToBaseBtn.setEnabled(hasMergeableItems(activeResult));
    }

    private void indexActiveDiffs() {
        diffByBase.clear();
        diffByCompare.clear();
        int nNew = 0, nChanged = 0, nRemoved = 0, nSame = 0;

        CompareResult res = activeResult != null ? activeResult : fullResult;
        if (res == null) {
            updateCounts(0, 0, 0, 0);
            return;
        }
        for (SamplerDiff sd : res.diffs) {
            if (sd.enhanced != null && sd.status != Status.DUPLICATE) {
                diffByBase.put(sd.enhanced, sd);
            }
            if (sd.recorded != null) diffByCompare.put(sd.recorded, sd);
            if (sd.status == Status.ADDED || sd.status == Status.DUPLICATE) nNew++;
            else if (sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED) nChanged++;
            else if (sd.status == Status.REMOVED) nRemoved++;
            else nSame++;
        }
        updateCounts(nNew, nChanged, nRemoved, nSame);
    }

    private void buildFilteredTree(DefaultMutableTreeNode root, DefaultTreeModel model,
            JTree tree, JmxScript filteredScript, boolean isBase) {
        root.removeAllChildren();
        if (filteredScript == null) {
            model.reload();
            return;
        }
        boolean onlyChanges = changesOnlyChk.isSelected();
        Map<String, DefaultMutableTreeNode> tgNodes = new LinkedHashMap<String, DefaultMutableTreeNode>();
        Map<String, DefaultMutableTreeNode> txNodes = new LinkedHashMap<String, DefaultMutableTreeNode>();

        for (SamplerDef s : filteredScript.samplers) {
            SamplerDiff sd = isBase ? diffByBase.get(s) : diffByCompare.get(s);
            boolean sideChange = isSideChange(sd, isBase);
            if (onlyChanges && !sideChange) continue;

            String tgKey = filteredScript.threadGroupFilterFor(s);
            DefaultMutableTreeNode tgNode = tgNodes.get(tgKey);
            if (tgNode == null) {
                tgNode = new DefaultMutableTreeNode(new TreeGroupMeta(tgKey, tgKey, false));
                tgNodes.put(tgKey, tgNode);
                root.add(tgNode);
            }
            TreeGroupMeta gm = (TreeGroupMeta) tgNode.getUserObject();
            if (sideChange) gm.changeCount++;

            DefaultMutableTreeNode parent = tgNode;
            if (s.hasExplicitTransaction) {
                String key = tgKey + "::" + s.transaction;
                DefaultMutableTreeNode txNode = txNodes.get(key);
                if (txNode == null) {
                    txNode = new DefaultMutableTreeNode(new TreeGroupMeta(s.transaction, tgKey, true));
                    txNodes.put(key, txNode);
                    tgNode.add(txNode);
                }
                TreeGroupMeta tm = (TreeGroupMeta) txNode.getUserObject();
                if (sideChange) tm.changeCount++;
                parent = txNode;
            }
            parent.add(new DefaultMutableTreeNode(new TreeSamplerMeta(s, sd, isBase)));
        }

        model.reload();
        for (int i = 0; i < tree.getRowCount(); i++) tree.expandRow(i);
    }

    private void showSelectedSamplerDiff(SamplerDiff sd, boolean initiatedFromBase) {
        syncingUi = true;
        try {
            if (!initiatedFromBase && sd.enhanced != null) {
                selectTreeNodeForSampler(baseTree, baseRoot, sd.enhanced);
            } else if (!initiatedFromBase && sd.enhanced == null) {
                baseTree.clearSelection();
            }
            if (initiatedFromBase && sd.recorded != null) {
                selectTreeNodeForSampler(compareTree, compareRoot, sd.recorded);
            } else if (initiatedFromBase && sd.recorded == null) {
                compareTree.clearSelection();
            }
        } finally {
            syncingUi = false;
        }

        Options opts = compareOptions(activeResult != fullResult);
        PairDiff diff = JmxDiffBuilder.buildDiff(sd.enhanced, sd.recorded, opts);
        renderStyledPair(diff.rows);
        baseDiffPane.setCaretPosition(0);
        compareDiffPane.setCaretPosition(0);

        diffSummaryBanner.setText(statusTag(sd) + sd.displayName() + " (" + diff.badgeSummary() + ")");
    }

    private void renderStyledPair(List<DiffRow> rows) {
        boolean dark = GlassPalette.isDarkTheme();
        Color normalBg = baseDiffPane.getBackground();
        Color normalFg = dark ? new Color(228, 232, 240) : new Color(30, 35, 45);
        Color sectionBg = dark ? new Color(46, 52, 68) : new Color(226, 232, 240);
        Color sectionFg = dark ? new Color(180, 205, 255) : new Color(30, 58, 138);
        Color addedBg = dark ? new Color(24, 72, 42) : new Color(214, 248, 224);
        Color addedFg = dark ? new Color(187, 247, 208) : new Color(20, 83, 45);
        Color removedBg = dark ? new Color(92, 32, 36) : new Color(254, 226, 226);
        Color removedFg = dark ? new Color(254, 202, 202) : new Color(153, 27, 27);
        Color changedBg = dark ? new Color(96, 68, 20) : new Color(254, 243, 199);
        Color changedFg = dark ? new Color(253, 230, 138) : new Color(146, 64, 14);
        Color corrBg = normalBg;
        Color corrFg = normalFg;

        baseDiffPane.setText("");
        compareDiffPane.setText("");
        StyledDocument docL = baseDiffPane.getStyledDocument();
        StyledDocument docR = compareDiffPane.getStyledDocument();

        try {
            for (int i = 0; i < rows.size(); i++) {
                DiffRow r = rows.get(i);
                String nl = (i + 1 < rows.size()) ? "\n" : "";
                docL.insertString(docL.getLength(), r.leftText + nl,
                        attrsFor(r.leftHighlight, normalBg, normalFg, sectionBg, sectionFg, addedBg, addedFg, removedBg, removedFg, changedBg, changedFg, corrBg, corrFg));
                docR.insertString(docR.getLength(), r.rightText + nl,
                        attrsFor(r.rightHighlight, normalBg, normalFg, sectionBg, sectionFg, addedBg, addedFg, removedBg, removedFg, changedBg, changedFg, corrBg, corrFg));
            }
        } catch (Exception ignore) { }
    }

    private static SimpleAttributeSet attrsFor(LineHighlight hl,
            Color normalBg, Color normalFg, Color sectionBg, Color sectionFg,
            Color addedBg, Color addedFg, Color removedBg, Color removedFg,
            Color changedBg, Color changedFg, Color corrBg, Color corrFg) {
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        switch (hl) {
            case HEADER_SECTION:
                StyleConstants.setBackground(attrs, sectionBg);
                StyleConstants.setForeground(attrs, sectionFg);
                StyleConstants.setBold(attrs, true);
                break;
            case ADDED:
                StyleConstants.setBackground(attrs, addedBg);
                StyleConstants.setForeground(attrs, addedFg);
                StyleConstants.setBold(attrs, true);
                break;
            case REMOVED:
                StyleConstants.setBackground(attrs, removedBg);
                StyleConstants.setForeground(attrs, removedFg);
                break;
            case CHANGED:
                StyleConstants.setBackground(attrs, changedBg);
                StyleConstants.setForeground(attrs, changedFg);
                StyleConstants.setBold(attrs, true);
                break;
            case CORRELATED:
                StyleConstants.setBackground(attrs, corrBg);
                StyleConstants.setForeground(attrs, corrFg);
                break;
            default:
                if (normalBg != null) StyleConstants.setBackground(attrs, normalBg);
                StyleConstants.setForeground(attrs, normalFg);
                break;
        }
        return attrs;
    }

    private void populateTgCombo(JComboBox<String> combo, JmxScript script, String preferred) {
        combo.removeAllItems();
        combo.addItem(ALL_GROUPS);
        if (script != null) {
            for (String tg : script.threadGroupFilters) combo.addItem(tg);
        }
        selectComboIfPresent(combo, preferred != null ? preferred : ALL_GROUPS);
    }

    private static String stripOccurrenceSuffix(String tgFilter) {
        if (tgFilter == null) return "";
        return tgFilter.replaceFirst("\\s*\\(#\\d+\\)$", "");
    }

    private void populateTxCombo(JComboBox<String> combo, JmxScript script, String tg, String preferred) {
        combo.removeAllItems();
        combo.addItem(ALL_TX);
        if (script != null) {
            for (String tx : script.transactionsForThreadGroup(tg)) combo.addItem(tx);
        }
        selectComboIfPresent(combo, preferred != null ? preferred : ALL_TX);
    }

    private static void selectTreeNodeForSampler(JTree tree, DefaultMutableTreeNode root, SamplerDef target) {
        if (target == null) {
            tree.clearSelection();
            return;
        }
        TreePath path = findSamplerTreePath(root, target);
        if (path != null) {
            tree.setSelectionPath(path);
            tree.scrollPathToVisible(path);
        }
    }

    private static TreePath findSamplerTreePath(DefaultMutableTreeNode node, SamplerDef target) {
        Object uo = node.getUserObject();
        if (uo instanceof TreeSamplerMeta && ((TreeSamplerMeta) uo).sampler == target) {
            return new TreePath(node.getPath());
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            TreePath hit = findSamplerTreePath((DefaultMutableTreeNode) node.getChildAt(i), target);
            if (hit != null) return hit;
        }
        return null;
    }

    private void updateScopeStatusBanner(String bTg, String bTx, String cTg, String cTx, boolean fullScope) {
        String baseDesc = ALL_TX.equals(bTx) ? bTg : (ALL_GROUPS.equals(bTg) ? bTx : bTg + " / " + bTx);
        String cmpDesc = ALL_TX.equals(cTx) ? cTg : (ALL_GROUPS.equals(cTg) ? cTx : cTg + " / " + cTx);
        if (fullScope) {
            diffSummaryBanner.setText("Comparing Full Script — click any highlighted sampler below to view details.");
            mergeScopeLabel.setText("Scope: Full Script  •  Click any sampler to view diff details");
        } else {
            diffSummaryBanner.setText("Filter: Base [" + baseDesc + "] vs Compare [" + cmpDesc + "] — click any sampler to view details.");
            mergeScopeLabel.setText("Scope: [" + baseDesc + "] vs [" + cmpDesc + "]  •  Merge to Base applies this filter");
        }
    }

    private void clearDiffView() {
        String hint = activeResult == null
                ? ""
                : "Click any highlighted sampler ([NEW], [CHANGED], [REMOVED]) in the tree above to view details.";
        baseDiffPane.setText(hint);
        compareDiffPane.setText(hint);
        if (activeResult == null) {
            exportCsvBtn.setEnabled(false);
            mergeToBaseBtn.setEnabled(false);
        }
    }

    private void updateCounts(int nNew, int nChanged, int nRemoved, int nSame) {
        countNew.setText(nNew + " New");
        countChanged.setText(nChanged + " Changed");
        countRemoved.setText(nRemoved + " Removed");
        countSame.setText(nSame + " Same");
    }

    private static boolean hasMergeableItems(CompareResult res) {
        if (res == null) return false;
        for (SamplerDiff sd : res.diffs) {
            if (isMergeableDiff(sd)) return true;
        }
        return false;
    }

    private static boolean hasExportableChanges(CompareResult res) {
        if (res == null) return false;
        for (SamplerDiff sd : res.diffs) {
            if (sd.status != Status.MATCHED) return true;
        }
        return false;
    }

    private void mergeFilteredToBase() {
        CompareResult source = activeResult;
        if (source == null) {
            Gui.info(this, "Run Compare first.");
            return;
        }

        List<SamplerDiff> candidates = new ArrayList<SamplerDiff>();
        for (SamplerDiff sd : source.diffs) {
            if (isMergeableDiff(sd)) candidates.add(sd);
        }

        if (candidates.isEmpty()) {
            Gui.info(this, "No New or Changed items to merge in the current Tree Map filter.");
            return;
        }

        int newCount = 0;
        int updCount = 0;
        boolean needsContainer = false;
        SamplerDef firstNew = null;
        for (SamplerDiff sd : candidates) {
            if (sd.enhanced == null || sd.status == Status.ADDED || sd.status == Status.DUPLICATE) {
                newCount++;
                if (firstNew == null) firstNew = sd.recorded;
                needsContainer = true;
            } else {
                updCount++;
            }
        }

        String bTg = selectedCombo(baseTgCombo, ALL_GROUPS);
        String bTx = selectedCombo(baseTxCombo, ALL_TX);
        String scopeDesc = ALL_GROUPS.equals(bTg) && ALL_TX.equals(bTx)
                ? "All Thread Groups / All Transactions (full script)"
                : bTg + " / " + bTx;
        String msg = "Merge filtered scope [" + scopeDesc + "] to Base Script?\n"
                + "Apply " + newCount + " new sampler(s) and update " + updCount + " changed sampler(s).\n"
                + (baseFromOpenPlan
                ? "(Updates the currently open JMeter Test Plan; Undo Ctrl+Z supported.)"
                : ("Target file: " + lastBaseFile.getAbsolutePath() + "\n(A .bak backup will be saved automatically.)"));
        int ok = JOptionPane.showConfirmDialog(this, msg, "Merge to Base Script", JOptionPane.OK_CANCEL_OPTION);
        if (ok != JOptionPane.OK_OPTION) return;

        CorrelationDictionary dict = CorrelationDictionary.build(
                fullResult != null ? fullResult : source, fullBaseScript);
        ApplyOptions applyOpts = new ApplyOptions();

        try {
            MergeReport report;
            if (baseFromOpenPlan) {
                JMeterTreeNode fallbackParent = needsContainer ? pickContainerForOpenPlan(firstNew, bTg, bTx) : null;
                if (needsContainer && fallbackParent == null) return;
                report = JmxMerger.applyDiffsToOpenPlan(candidates, fallbackParent, applyOpts, dict);
            } else {
                if (lastBaseFile == null || !lastBaseFile.isFile()) {
                    Gui.error(this, "Base Script file not found.");
                    return;
                }
                String targetTg = ALL_GROUPS.equals(bTg) ? null : stripOccurrenceSuffix(bTg);
                String targetTx = (ALL_TX.equals(bTx) || "(No Transaction)".equals(bTx)) ? null : bTx;
                report = JmxMerger.applyDiffsToFile(lastBaseFile, candidates, applyOpts, dict, targetTg, targetTx);
            }
            Gui.info(this, report.summary());
            runCompare(false);
        } catch (Exception ex) {
            Gui.error(this, "Failed to merge into Base Script:\n" + ex.getMessage());
        }
    }

    private static boolean isMergeableDiff(SamplerDiff sd) {
        return sd != null && sd.recorded != null && (sd.status == Status.ADDED || sd.status == Status.DUPLICATE
                || sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED);
    }

    private void exportChangesToCsv() {
        CompareResult toExport = activeResult != null ? activeResult : fullResult;
        if (toExport == null || !hasExportableChanges(toExport)) {
            Gui.info(this, "No changes to export.");
            return;
        }
        JFileChooser fc = new JFileChooser(lastDir != null ? lastDir : defaultDir());
        fc.setDialogTitle("Export Changes to CSV");
        fc.setFileFilter(new FileNameExtensionFilter("CSV File (*.csv)", "csv"));
        fc.setSelectedFile(new File(fc.getCurrentDirectory(), "compare-changes.csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File out = fc.getSelectedFile();
        if (!out.getName().toLowerCase().endsWith(".csv")) {
            out = new File(out.getParentFile(), out.getName() + ".csv");
        }
        lastDir = out.getParentFile();
        try {
            toExport.exportChangesCsv(out);
            Gui.info(this, "Exported changes CSV:\n" + out.getAbsolutePath());
        } catch (Exception ex) {
            Gui.error(this, "Failed to export CSV:\n" + ex.getMessage());
        }
    }

    private JMeterTreeNode pickContainerForOpenPlan(SamplerDef sample, String activeBaseTg, String activeBaseTx) {
        List<JMeterTreeNode> containers = JmxMerger.containerTargets();
        if (containers.isEmpty()) {
            Gui.error(this, "Open a target Thread Group or Controller in JMeter first.");
            return null;
        }
        String rawBaseTg = stripOccurrenceSuffix(activeBaseTg);
        String[] labels = new String[containers.size()];
        int defIdx = 0;
        for (int i = 0; i < containers.size(); i++) {
            JMeterTreeNode n = containers.get(i);
            labels[i] = Gui.path(n);
            if (activeBaseTx != null && !ALL_TX.equals(activeBaseTx) && !"(No Transaction)".equals(activeBaseTx)
                    && activeBaseTx.equalsIgnoreCase(n.getName())) {
                defIdx = i;
            } else if (sample != null && sample.transaction != null && !"(No Transaction)".equals(sample.transaction)
                    && sample.transaction.equalsIgnoreCase(n.getName())) {
                defIdx = i;
            } else if (defIdx == 0 && rawBaseTg != null && !ALL_GROUPS.equals(rawBaseTg)
                    && rawBaseTg.equalsIgnoreCase(n.getName())) {
                defIdx = i;
            } else if (defIdx == 0 && sample != null && sample.threadGroup.equalsIgnoreCase(n.getName())) {
                defIdx = i;
            }
        }
        JComboBox<String> box = new JComboBox<String>(labels);
        box.setSelectedIndex(defIdx);
        int ok = JOptionPane.showConfirmDialog(this,
                new Object[]{"Target container in Base Script if matching controller is absent:", box},
                "Select Target Container", JOptionPane.OK_CANCEL_OPTION);
        return ok == JOptionPane.OK_OPTION ? containers.get(box.getSelectedIndex()) : null;
    }

    private static String selectedCombo(JComboBox<String> box, String fallback) {
        Object sel = box.getSelectedItem();
        return sel != null ? String.valueOf(sel) : fallback;
    }

    private static void selectComboIfPresent(JComboBox<String> box, String target) {
        if (target == null) return;
        String found = containsItemIgnoreCase(box, target);
        if (found != null) {
            box.setSelectedItem(found);
        } else if (box.getItemCount() > 0) {
            box.setSelectedIndex(0);
        }
    }

    private static String containsItemIgnoreCase(JComboBox<String> box, String target) {
        for (int i = 0; i < box.getItemCount(); i++) {
            String item = box.getItemAt(i);
            if (item != null && item.equalsIgnoreCase(target)) return item;
        }
        return null;
    }

    private static String findIgnoreCase(List<String> list, String target) {
        if (list == null || target == null) return null;
        for (String item : list) {
            if (item != null && item.equalsIgnoreCase(target)) return item;
        }
        return null;
    }

    private static boolean isSideChange(SamplerDiff sd, boolean isBase) {
        if (sd == null) return false;
        if (isBase) {
            return sd.status == Status.REMOVED || sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED;
        }
        return sd.status == Status.ADDED || sd.status == Status.DUPLICATE
                || sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED;
    }

    private static String statusTag(SamplerDiff sd) {
        if (sd == null) return "";
        switch (sd.status) {
            case ADDED:
            case DUPLICATE: return "[NEW] ";
            case REMOVED: return "[REMOVED] ";
            case MODIFIED:
            case VALUE_CHANGED: return "[CHANGED] ";
            default: return "[SAME] ";
        }
    }

    private static String statusTagForSide(SamplerDiff sd, boolean isBase) {
        if (sd == null) return "";
        if (isBase) {
            if (sd.status == Status.REMOVED) return "[REMOVED] ";
            if (sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED) return "[CHANGED] ";
            return "[SAME] ";
        } else {
            if (sd.status == Status.ADDED || sd.status == Status.DUPLICATE) return "[NEW] ";
            if (sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED) return "[CHANGED] ";
            return "[SAME] ";
        }
    }

    private static JTextPane createDiffPane() {
        JTextPane pane = new JTextPane();
        pane.setEditable(false);
        pane.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        return pane;
    }

    private static JLabel boldLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        return l;
    }

    private static void setupDot(JLabel label, Color color) {
        label.setForeground(color);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setIcon(StudioUi.dotIcon(color, 9));
        label.setIconTextGap(5);
    }

    private static final class TreeGroupMeta {
        final String name;
        final String threadGroup;
        final boolean isTransaction;
        int changeCount;

        TreeGroupMeta(String name, String threadGroup, boolean isTransaction) {
            this.name = name;
            this.threadGroup = threadGroup;
            this.isTransaction = isTransaction;
        }

        @Override public String toString() {
            return name + (changeCount > 0 ? " (" + changeCount + ")" : "");
        }
    }

    private static final class TreeSamplerMeta {
        final SamplerDef sampler;
        final SamplerDiff diff;
        final boolean isBase;

        TreeSamplerMeta(SamplerDef sampler, SamplerDiff diff, boolean isBase) {
            this.sampler = sampler;
            this.diff = diff;
            this.isBase = isBase;
        }

        @Override public String toString() {
            return statusTagForSide(diff, isBase) + sampler.name + " [" + sampler.displayBaseEndpoint() + "]";
        }
    }

    private static final class StructureTreeRenderer extends DefaultTreeCellRenderer {
        private final boolean isBase;

        StructureTreeRenderer(boolean isBase) {
            this.isBase = isBase;
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean sel,
                boolean expanded, boolean leaf, int row, boolean hasFocus) {
            super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row, hasFocus);
            Object uo = ((DefaultMutableTreeNode) value).getUserObject();
            if (sel) return this;
            if (uo instanceof TreeSamplerMeta) {
                SamplerDiff sd = ((TreeSamplerMeta) uo).diff;
                if (sd == null || sd.status == Status.MATCHED) {
                    setForeground(StudioUi.mutedForeground());
                } else if (!isBase && (sd.status == Status.ADDED || sd.status == Status.DUPLICATE)) {
                    // Green [NEW] ONLY on Compare Script side
                    setForeground(StudioUi.validDotColor());
                    setFont(getFont().deriveFont(Font.BOLD));
                } else if (isBase && sd.status == Status.REMOVED) {
                    // Red [REMOVED] ONLY on Base Script side
                    setForeground(StudioUi.errorDotColor());
                    setFont(getFont().deriveFont(Font.BOLD));
                } else if (sd.status == Status.MODIFIED || sd.status == Status.VALUE_CHANGED) {
                    // Amber/Yellow [CHANGED] on BOTH Base and Compare sides
                    setForeground(StudioUi.warnDotColor());
                    setFont(getFont().deriveFont(Font.BOLD));
                } else {
                    setForeground(StudioUi.mutedForeground());
                }
            } else if (uo instanceof TreeGroupMeta) {
                setFont(getFont().deriveFont(Font.BOLD));
            }
            return this;
        }
    }
}
