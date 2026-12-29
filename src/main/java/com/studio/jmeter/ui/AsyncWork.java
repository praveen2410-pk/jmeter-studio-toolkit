package com.studio.jmeter.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.concurrent.atomic.AtomicLong;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JToolBar;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import org.apache.jmeter.gui.GuiPackage;
import org.apache.jmeter.gui.util.JMeterToolBar;

/**
 * Coordinates cancelable background work ({@link SwingWorker}) with a non-blocking progress banner.
 * Starting a new selection/request or clicking Cancel immediately invalidates stale work so accidental
 * clicks on large payloads never block switching to the next selection.
 */
public final class AsyncWork {
    public interface CancelToken {
        boolean isCancelled();
    }

    public interface BackgroundTask<T> {
        T run(CancelToken token) throws Exception;
    }

    public interface Consumer<T> {
        void accept(T value);
    }

    private static final AtomicLong GEN = new AtomicLong(0L);
    private static SwingWorker<?, ?> activeWorker;
    private static Runnable activeCancelHook;
    private static JPanel toolbarSlot;
    private static JLabel toolbarLabel;
    private static JWindow fallbackBanner;
    private static JLabel fallbackLabel;
    private static Timer showDelayTimer;
    private static long bannerGen;

    private AsyncWork() { }

    public static long currentGeneration() {
        return GEN.get();
    }

    public static synchronized long nextGeneration() {
        activeCancelHook = null;
        cancelInFlightOnly();
        return GEN.incrementAndGet();
    }

    /** Cancels any active background task or pending heavy load and hides the progress banner (without running user-revert hook). */
    public static synchronized void cancelCurrent() {
        activeCancelHook = null;
        cancelInFlightOnly();
        GEN.incrementAndGet();
        hideBannerNow();
    }

    /** Called when the user explicitly clicks the Cancel button: cancels work and runs the revert hook. */
    public static synchronized void cancelByUser() {
        cancelInFlightOnly();
        GEN.incrementAndGet();
        hideBannerNow();
    }

    private static void cancelInFlightOnly() {
        if (showDelayTimer != null) {
            showDelayTimer.stop();
            showDelayTimer = null;
        }
        if (activeWorker != null) {
            activeWorker.cancel(true);
            activeWorker = null;
        }
        if (activeCancelHook != null) {
            Runnable r = activeCancelHook;
            activeCancelHook = null;
            try {
                r.run();
            } catch (RuntimeException ignore) { }
        }
    }

    /**
     * Runs {@code task} in the background while showing a non-blocking progress indicator, cancelling
     * any prior in-flight task. Stale completions are ignored automatically.
     */
    public static <T> void run(final Component anchor, final String message,
            final BackgroundTask<T> task, final Consumer<T> onSuccess, final Consumer<Exception> onError) {
        final long myGen = nextGeneration();
        showProgress(anchor, message, myGen, null, 80);

        SwingWorker<T, Void> worker = new SwingWorker<T, Void>() {
            private volatile Exception failure;

            @Override
            protected T doInBackground() {
                try {
                    return task.run(new CancelToken() {
                        @Override public boolean isCancelled() {
                            return isDone() || SwingWorker.StateValue.DONE == getState()
                                    || Thread.currentThread().isInterrupted()
                                    || GEN.get() != myGen;
                        }
                    });
                } catch (Exception ex) {
                    failure = ex;
                    return null;
                }
            }

            @Override
            protected void done() {
                synchronized (AsyncWork.class) {
                    if (activeWorker == this) {
                        activeWorker = null;
                    }
                }
                hideProgress(myGen);
                if (isCancelled() || GEN.get() != myGen) {
                    return;
                }
                try {
                    if (failure != null) {
                        if (onError != null) onError.accept(failure);
                        return;
                    }
                    T val = get();
                    if (onSuccess != null) onSuccess.accept(val);
                } catch (Exception ex) {
                    if (onError != null) onError.accept(ex);
                }
            }
        };

        synchronized (AsyncWork.class) {
            if (GEN.get() != myGen) return;
            activeWorker = worker;
        }
        worker.execute();
    }

    /**
     * Displays the non-blocking progress pill after {@code delayMs} milliseconds (or immediately if 0)
     * as long as {@code gen} is still the active generation.
     */
    public static synchronized void showProgress(final Component anchor, final String message,
            final long gen, final Runnable onCancel, int delayMs) {
        activeCancelHook = onCancel;
        if (showDelayTimer != null) {
            showDelayTimer.stop();
            showDelayTimer = null;
        }
        if (delayMs <= 0) {
            if (SwingUtilities.isEventDispatchThread()) {
                if (GEN.get() == gen) showBannerOnEdt(anchor, message, gen);
            } else {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override public void run() {
                        if (GEN.get() == gen) showBannerOnEdt(anchor, message, gen);
                    }
                });
            }
            return;
        }
        showDelayTimer = new Timer(delayMs, new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                if (GEN.get() == gen) {
                    showBannerOnEdt(anchor, message, gen);
                }
            }
        });
        showDelayTimer.setRepeats(false);
        showDelayTimer.start();
    }

    public static synchronized void hideProgress(final long gen) {
        if (showDelayTimer != null && (gen <= 0 || gen == bannerGen || GEN.get() == gen)) {
            showDelayTimer.stop();
            showDelayTimer = null;
        }
        if (gen <= 0 || bannerGen == gen) {
            SwingUtilities.invokeLater(new Runnable() {
                @Override public void run() {
                    hideBannerNow();
                }
            });
        }
    }

    private static synchronized void showBannerOnEdt(Component anchor, String message, long gen) {
        if (GEN.get() != gen) return;
        Window owner = resolveWindow(anchor);
        if (owner == null || !owner.isShowing()) return;
        bannerGen = gen;

        String msg = message != null ? message : "Working...";
        GuiPackage gp = GuiPackage.getInstance();
        Window mainWin = gp != null ? gp.getMainFrame() : null;
        if (mainWin != null && owner == mainWin) {
            JToolBar tb = findJMeterToolBar(mainWin);
            if (tb != null) {
                ensureToolbarSlot(tb);
                toolbarLabel.setText(msg);
                toolbarSlot.setVisible(true);
                tb.revalidate();
                tb.repaint();
                return;
            }
        }

        if (fallbackBanner == null || fallbackBanner.getOwner() != owner) {
            if (fallbackBanner != null) fallbackBanner.dispose();
            fallbackBanner = new JWindow(owner);
            fallbackBanner.setFocusableWindowState(false);
            fallbackLabel = new JLabel(msg);
            fallbackBanner.setContentPane(buildProgressCard(fallbackLabel));
        } else {
            fallbackLabel.setText(msg);
        }

        fallbackBanner.pack();
        Point p = owner.getLocationOnScreen();
        int x = p.x + Math.max(12, (owner.getWidth() - fallbackBanner.getWidth()) / 2);
        int y = p.y + 42;
        fallbackBanner.setLocation(x, y);
        fallbackBanner.setVisible(true);
    }

    private static void ensureToolbarSlot(JToolBar tb) {
        if (toolbarSlot != null && toolbarSlot.getParent() == tb) return;
        toolbarLabel = new JLabel("Working...");
        toolbarSlot = buildProgressCard(toolbarLabel);
        toolbarSlot.setMaximumSize(new Dimension(440, 30));
        toolbarSlot.setVisible(false);

        int insertIdx = tb.getComponentCount();
        for (int i = 0; i < tb.getComponentCount(); i++) {
            Component c = tb.getComponent(i);
            if (c instanceof javax.swing.AbstractButton
                    && "help".equalsIgnoreCase(((javax.swing.AbstractButton) c).getActionCommand())) {
                insertIdx = i + 1;
                break;
            }
        }
        tb.add(toolbarSlot, insertIdx);
    }

    private static JPanel buildProgressCard(JLabel label) {
        JPanel card = new JPanel(new BorderLayout(8, 0));
        card.setBackground(StudioUi.surfaceBackground());
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(120, 140, 165), 1),
                BorderFactory.createEmptyBorder(2, 8, 2, 6)));

        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setPreferredSize(new Dimension(95, 14));

        label.setFont(label.getFont().deriveFont(Font.PLAIN, 12f));

        JButton cancelBtn = new JButton("Cancel");
        cancelBtn.setFocusable(false);
        cancelBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        cancelBtn.setFont(cancelBtn.getFont().deriveFont(Font.PLAIN, 11f));
        cancelBtn.setMargin(new java.awt.Insets(1, 6, 1, 6));
        cancelBtn.addActionListener(new ActionListener() {
            @Override public void actionPerformed(ActionEvent e) {
                cancelByUser();
            }
        });

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.setOpaque(false);
        right.add(bar);
        right.add(cancelBtn);

        card.add(label, BorderLayout.CENTER);
        card.add(right, BorderLayout.EAST);
        return card;
    }

    private static JToolBar findJMeterToolBar(Container root) {
        if (root == null) return null;
        for (Component c : root.getComponents()) {
            if (c instanceof JMeterToolBar) return (JToolBar) c;
            if (c instanceof Container) {
                JToolBar found = findJMeterToolBar((Container) c);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static synchronized void hideBannerNow() {
        if (toolbarSlot != null && toolbarSlot.isVisible()) {
            toolbarSlot.setVisible(false);
            Container p = toolbarSlot.getParent();
            if (p != null) {
                p.revalidate();
                p.repaint();
            }
        }
        if (fallbackBanner != null && fallbackBanner.isVisible()) {
            fallbackBanner.setVisible(false);
        }
    }

    private static Window resolveWindow(Component anchor) {
        if (anchor instanceof Window) return (Window) anchor;
        if (anchor != null) {
            Window w = SwingUtilities.getWindowAncestor(anchor);
            if (w != null) return w;
        }
        return Gui.frame();
    }
}
