package com.studio.jmeter.ui;

import com.studio.jmeter.beautify.Beautifier;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.text.Document;
import org.apache.jmeter.gui.util.JSyntaxTextArea;
import org.apache.jmeter.util.JMeterUtils;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LargePayloadOptimizerTest {

    @Test
    void fastLanguageDetectionHandlesHugeJsonInMilliseconds() {
        StringBuilder sb = new StringBuilder(300_000);
        sb.append("{\"items\":[");
        for (int i = 0; i < 6000; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"id\":").append(i).append(",\"val\":\"abcdef\"}");
        }
        sb.append("]}");
        String huge = sb.toString();
        long t0 = System.currentTimeMillis();
        Beautifier.Language lang = Beautifier.detectFast(huge);
        long elapsed = System.currentTimeMillis() - t0;
        assertEquals(Beautifier.Language.JSON, lang);
        assertTrue(elapsed < 200, "detectFast should avoid full parse on large payloads, took " + elapsed + "ms");
    }

    @Test
    void optimizerDisablesSlowWrapAndPlainTextOnLargeSyntaxEditorsAndRestoresOnSmallText() throws Exception {
        if (GraphicsEnvironment.isHeadless()) return;
        File props = new File("C:/Users/sasikala.anandan/Music/apache-jmeter-5.6.3/bin/jmeter.properties");
        if (props.exists() && JMeterUtils.getJMeterProperties() == null) {
            JMeterUtils.setJMeterHome("C:/Users/sasikala.anandan/Music/apache-jmeter-5.6.3");
            JMeterUtils.loadJMeterProperties(props.getAbsolutePath());
            JMeterUtils.initLocale();
        }
        StringBuilder bigLine = new StringBuilder(150_000);
        bigLine.append("{\"data\":\"");
        for (int i = 0; i < 150_000; i++) bigLine.append('x');
        bigLine.append("\"}");
        final String hugeJson = bigLine.toString();

        SwingUtilities.invokeAndWait(new Runnable() {
            @Override public void run() {
                JSyntaxTextArea ta = JSyntaxTextArea.getInstance(20, 40);
                ta.setLineWrap(true);
                ta.setSyntaxEditingStyle("text/plain");
                new JScrollPane(ta).setSize(800, 400);

                LargePayloadOptimizer.optimizeEditor(ta);
                TextUndoSupport.attach(ta);

                long t0 = System.currentTimeMillis();
                ta.setText(hugeJson);
                long elapsed = System.currentTimeMillis() - t0;

                assertFalse(ta.getLineWrap(), "lineWrap must disable automatically for large single-line payloads");
                assertEquals("text/json", ta.getSyntaxEditingStyle());
                assertTrue(elapsed < 3000, "setText took too long: " + elapsed + "ms");

                // Verify Undo/Redo on JSyntaxTextArea continues working cleanly
                try {
                    Document d = ta.getDocument();
                    d.insertString(0, " ", null);
                    assertTrue(TextUndoSupport.canRSyntaxUndo(ta));
                } catch (Exception ex) {
                    fail(ex);
                }

                // Verify restoring original small-payload defaults
                ta.setText("{\"ok\":true}");
                assertTrue(ta.getLineWrap());
                assertEquals("text/plain", ta.getSyntaxEditingStyle());
            }
        });
    }

    @Test
    void asyncWorkCancelsStaleTaskWhenNewRequestArrives() throws Exception {
        if (GraphicsEnvironment.isHeadless()) return;
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch firstExited = new CountDownLatch(1);
        final CountDownLatch secondDone = new CountDownLatch(1);
        final AtomicBoolean firstDelivered = new AtomicBoolean(false);
        final AtomicBoolean firstObservedCancel = new AtomicBoolean(false);
        final AtomicReference<String> secondVal = new AtomicReference<String>();

        SwingUtilities.invokeAndWait(new Runnable() {
            @Override public void run() {
                AsyncWork.run(null, "First task", new AsyncWork.BackgroundTask<String>() {
                    @Override public String run(AsyncWork.CancelToken token) {
                        firstStarted.countDown();
                        try {
                            for (int i = 0; i < 40; i++) {
                                if (token.isCancelled()) {
                                    firstObservedCancel.set(true);
                                    return null;
                                }
                                Thread.sleep(25);
                            }
                        } catch (InterruptedException ie) {
                            firstObservedCancel.set(true);
                            return null;
                        } finally {
                            firstExited.countDown();
                        }
                        return "stale";
                    }
                }, new AsyncWork.Consumer<String>() {
                    @Override public void accept(String value) {
                        firstDelivered.set(true);
                    }
                }, null);
            }
        });

        assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

        SwingUtilities.invokeAndWait(new Runnable() {
            @Override public void run() {
                AsyncWork.run(null, "Second task", new AsyncWork.BackgroundTask<String>() {
                    @Override public String run(AsyncWork.CancelToken token) {
                        return "fresh";
                    }
                }, new AsyncWork.Consumer<String>() {
                    @Override public void accept(String value) {
                        secondVal.set(value);
                        secondDone.countDown();
                    }
                }, null);
            }
        });

        assertTrue(firstExited.await(3, TimeUnit.SECONDS));
        assertTrue(secondDone.await(3, TimeUnit.SECONDS));
        assertEquals("fresh", secondVal.get());
        assertFalse(firstDelivered.get(), "Stale task must never deliver result after switch");
        assertTrue(firstObservedCancel.get(), "Cancelled task must observe cancellation token");
    }

    @Test
    void selectedNodePayloadSizeDetectsHeavyResponseAndBodyArguments() {
        org.apache.jmeter.config.Arguments args = new org.apache.jmeter.config.Arguments();
        StringBuilder body = new StringBuilder(100_000);
        for (int i = 0; i < 100_000; i++) body.append('a');
        args.addArgument("body", body.toString());

        org.apache.jmeter.testelement.TestElement sampler = new org.apache.jmeter.config.ConfigTestElement();
        sampler.setProperty("RESPONSE_DATA", body.toString());
        sampler.setProperty(new org.apache.jmeter.testelement.property.TestElementProperty("HTTPsampler.Arguments", args));

        org.apache.jmeter.gui.tree.JMeterTreeNode node = new org.apache.jmeter.gui.tree.JMeterTreeNode(sampler, null);
        long size = LargePayloadOptimizer.selectedNodePayloadSize(new javax.swing.tree.TreePath(node));
        assertEquals(200_000L, size);
    }

    @Test
    void cancelByUserRunsRevertHookWhileSwitchingNodesDoesNot() {
        final AtomicBoolean reverted = new AtomicBoolean(false);
        long gen1 = AsyncWork.nextGeneration();
        AsyncWork.showProgress(null, "Loading A", gen1, new Runnable() {
            @Override public void run() {
                reverted.set(true);
            }
        }, 500);

        // Switching to another node (nextGeneration / cancelCurrent) must NOT trigger revert hook
        long gen2 = AsyncWork.nextGeneration();
        assertFalse(reverted.get(), "Switching to another node must not revert tree selection");

        AsyncWork.showProgress(null, "Loading B", gen2, new Runnable() {
            @Override public void run() {
                reverted.set(true);
            }
        }, 500);

        // Explicit user Cancel MUST run the revert hook
        AsyncWork.cancelByUser();
        assertTrue(reverted.get(), "Explicit user Cancel must run the revert hook");
    }

    @Test
    void preEnableFastModeDisablesLineWrapBeforeSetText() throws Exception {
        if (GraphicsEnvironment.isHeadless()) return;
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override public void run() {
                javax.swing.JTextArea area = new javax.swing.JTextArea();
                area.setLineWrap(true);
                JScrollPane sp = new JScrollPane(area);
                sp.setSize(800, 400);
                sp.doLayout();

                StringBuilder hugeSingleLine = new StringBuilder(1_600_000);
                for (int i = 0; i < 1_600_000; i++) hugeSingleLine.append('x');
                String huge = hugeSingleLine.toString();

                LargePayloadOptimizer.preEnableFastModeForContainer(area);
                assertFalse(area.getLineWrap(), "lineWrap must be disabled BEFORE setText runs");

                long t0 = System.currentTimeMillis();
                area.setText(huge);
                sp.validate();
                area.getPreferredSize();
                long elapsed = System.currentTimeMillis() - t0;
                assertTrue(elapsed < 1500, "FastPlainView must keep 1.6M single-line layout fast, took " + elapsed + "ms");
                assertEquals(1_600_000, area.getDocument().getLength());

                // Small text restores wrapping cleanly
                area.setText("short");
                assertTrue(area.getLineWrap());
            }
        });
    }

    @Test
    void optimizeEditorBeforeHugeSetTextDoesNotThrowCaretNpe() throws Exception {
        if (GraphicsEnvironment.isHeadless()) return;
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override public void run() {
                javax.swing.JTextArea area = new javax.swing.JTextArea();
                area.setLineWrap(true);
                // Simulates JMeter Load opening a script with a large sampler BEFORE container display
                LargePayloadOptimizer.optimizeEditor(area);
                StringBuilder huge = new StringBuilder(120_000);
                for (int i = 0; i < 120_000; i++) huge.append('a');
                area.setText(huge.toString());
                assertEquals(120_000, area.getDocument().getLength());
            }
        });
    }
}
