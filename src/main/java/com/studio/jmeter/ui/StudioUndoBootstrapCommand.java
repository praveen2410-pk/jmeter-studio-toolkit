package com.studio.jmeter.ui;

import java.awt.GraphicsEnvironment;
import java.awt.event.ActionEvent;
import java.util.Collections;
import java.util.Set;
import org.apache.jmeter.gui.action.Command;
import org.apache.jmeter.util.JMeterUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Early JMeter Command discovered during {@code ActionRouter.populateCommandMap()}
 * before {@code UndoHistory} and {@code JMeterToolBar} initialize.
 * Applies an in-memory default of {@code undo.history.size=5} when unset, without
 * ever reading or modifying the user's {@code bin/user.properties} file.
 * Any explicit value set by the user (including {@code 0} to disable) is respected.
 */
public final class StudioUndoBootstrapCommand implements Command {
    private static final Logger log = LoggerFactory.getLogger(StudioUndoBootstrapCommand.class);

    public static final String PROP_UNDO_SIZE = "undo.history.size";
    public static final int DEFAULT_UNDO_SIZE = 5;

    private static volatile boolean bootstrappedInJvm;

    public interface PropertyApplier {
        void apply(String key, String value);
    }

    public StudioUndoBootstrapCommand() {
        ensureBootstrapped();
    }

    @Override
    public void doAction(ActionEvent e) {
        // Bootstrap runs once during Command discovery; no interactive action needed.
    }

    @Override
    public Set<String> getActionNames() {
        return Collections.emptySet();
    }

    public static void ensureBootstrapped() {
        if (bootstrappedInJvm || GraphicsEnvironment.isHeadless()) return;
        if (JMeterUtils.getJMeterProperties() == null) return;
        bootstrappedInJvm = true;
        try {
            String current = JMeterUtils.getProperty(PROP_UNDO_SIZE);
            bootstrap(current, new PropertyApplier() {
                @Override public void apply(String key, String value) {
                    JMeterUtils.setProperty(key, value);
                }
            });
        } catch (Throwable t) {
            log.debug("Could not bootstrap {}: {}", PROP_UNDO_SIZE, t.getMessage());
        }
    }

    /**
     * Applies default {@code undo.history.size=5} in memory if and only if the property
     * is unset/blank. Any explicit value configured by the user (including {@code 0}) is preserved.
     * Never reads or writes {@code user.properties}.
     */
    public static int bootstrap(String currentPropValue, PropertyApplier applier) {
        if (currentPropValue != null && !currentPropValue.trim().isEmpty()) {
            return parseIntOrZero(currentPropValue);
        }
        if (applier != null) {
            applier.apply(PROP_UNDO_SIZE, String.valueOf(DEFAULT_UNDO_SIZE));
        }
        return DEFAULT_UNDO_SIZE;
    }

    private static int parseIntOrZero(String raw) {
        if (raw == null) return 0;
        String s = raw.trim();
        if (s.isEmpty()) return 0;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
