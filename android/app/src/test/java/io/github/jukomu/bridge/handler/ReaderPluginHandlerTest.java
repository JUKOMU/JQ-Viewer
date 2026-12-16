package io.github.jukomu.bridge.handler;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ReaderPluginHandlerTest {

    @Test
    public void standardRefreshRateWithRoundingNoiseKeepsSystemDefault() {
        assertFalse(ReaderPluginHandler.shouldRequestWindowRefreshRate(60.000004f, 0f));
        assertFalse(ReaderPluginHandler.shouldRequestWindowRefreshRate(60.06f, 0f));
    }

    @Test
    public void highRefreshRateOnlyNeedsARequestWhenPreferenceDiffers() {
        assertFalse(ReaderPluginHandler.shouldRequestWindowRefreshRate(120.00001f, 120f));
        assertFalse(ReaderPluginHandler.shouldRequestWindowRefreshRate(119.94f, 120f));
        assertTrue(ReaderPluginHandler.shouldRequestWindowRefreshRate(119.88f, 60f));
    }
}
