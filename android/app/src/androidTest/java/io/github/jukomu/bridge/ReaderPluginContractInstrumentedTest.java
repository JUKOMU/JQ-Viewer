package io.github.jukomu.bridge;

import android.content.pm.ActivityInfo;
import android.view.Display;
import android.view.KeyEvent;
import android.view.WindowManager;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.getcapacitor.JSObject;
import io.github.jukomu.MainActivity;
import io.github.jukomu.bridge.handler.ReaderPluginHandler;
import io.github.jukomu.feature.settings.SettingsService;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.Assert.*;

public class ReaderPluginContractInstrumentedTest {

    private static final float REFRESH_RATE_TOLERANCE_HZ = 0.1f;

    private JqViewerPlugin plugin;
    private FakeSettingsService settingsService;
    private ReaderPluginHandler readerHandler;
    private JSObject volumeEvent;
    private JSObject launchRouteEvent;

    @Before
    public void setUp() throws Exception {
        plugin = new JqViewerPlugin();
        settingsService = new FakeSettingsService();
        readerHandler = new ReaderPluginHandler(
            () -> null,
            () -> null,
            () -> settingsService,
            event -> volumeEvent = event,
            event -> launchRouteEvent = event);
        injectReaderHandler(plugin, readerHandler);
        ReaderPluginHandler.setPendingLaunchRoute(null);
    }

    @After
    public void tearDown() {
        if (readerHandler != null) {
            readerHandler.destroy();
        }
        ReaderPluginHandler.setPendingLaunchRoute(null);
    }

    @Test
    public void requiredArgumentsUseCurrentMessages() {
        RecordingPluginCall display = call("setReaderDisplayMode", "mode", "paged");
        RecordingPluginCall orientation = call("setReaderScreenOrientation");
        RecordingPluginCall brightness = call("setReaderBrightness");
        RecordingPluginCall keepScreenOn = call("setReaderKeepScreenOn");
        RecordingPluginCall volume = call("setReaderVolumeNavigation");
        RecordingPluginCall toolbar = call("setReaderAutoShowToolbarAtEnd");
        RecordingPluginCall autoPlayInterval = call("setReaderAutoPlayInterval");
        RecordingPluginCall autoPlayActive = call("setReaderAutoPlayActive");
        RecordingPluginCall fullscreen = call("setReaderFullscreen");
        RecordingPluginCall state = call("setReaderState", "isActive", true);

        plugin.setReaderDisplayMode(display);
        plugin.setReaderScreenOrientation(orientation);
        plugin.setReaderBrightness(brightness);
        plugin.setReaderKeepScreenOn(keepScreenOn);
        plugin.setReaderVolumeNavigation(volume);
        plugin.setReaderAutoShowToolbarAtEnd(toolbar);
        plugin.setReaderAutoPlayInterval(autoPlayInterval);
        plugin.setReaderAutoPlayActive(autoPlayActive);
        plugin.setReaderFullscreen(fullscreen);
        plugin.setReaderState(state);

        assertRejected(display, "mode must be vertical or horizontal");
        assertRejected(orientation, "orientation is required");
        assertRejected(brightness, "brightness is required");
        assertRejected(keepScreenOn, "enabled is required");
        assertRejected(volume, "enabled is required");
        assertRejected(toolbar, "enabled is required");
        assertRejected(autoPlayInterval, "seconds is required");
        assertRejected(autoPlayActive, "enabled is required");
        assertRejected(fullscreen, "enabled is required");
        assertRejected(state, "isActive and isVertical are required");
    }

    @Test
    public void settingsCallsResolveSuccessPayloads() {
        RecordingPluginCall display = call("setReaderDisplayMode", "mode", "horizontal");
        RecordingPluginCall orientation = call(
            "setReaderScreenOrientation", "orientation", "landscape");
        RecordingPluginCall brightness = call("setReaderBrightness", "brightness", 0.4f);
        RecordingPluginCall keepScreenOn = call("setReaderKeepScreenOn", "enabled", false);
        RecordingPluginCall volume = call("setReaderVolumeNavigation", "enabled", true);
        RecordingPluginCall toolbar = call(
            "setReaderAutoShowToolbarAtEnd", "enabled", false);
        RecordingPluginCall autoPlayInterval = call("setReaderAutoPlayInterval", "seconds", -1.8);

        plugin.setReaderDisplayMode(display);
        plugin.setReaderScreenOrientation(orientation);
        plugin.setReaderBrightness(brightness);
        plugin.setReaderKeepScreenOn(keepScreenOn);
        plugin.setReaderVolumeNavigation(volume);
        plugin.setReaderAutoShowToolbarAtEnd(toolbar);
        plugin.setReaderAutoPlayInterval(autoPlayInterval);

        assertEquals("horizontal", settingsService.displayMode);
        assertEquals("landscape", settingsService.orientation);
        assertEquals(0.4f, settingsService.brightness, 0f);
        assertFalse(settingsService.keepScreenOn);
        assertTrue(settingsService.volumeNavigation);
        assertFalse(settingsService.autoShowToolbarAtEnd);
        assertEquals(-1.8, settingsService.autoPlayInterval, 0.0001);
        assertSuccess(display, orientation, brightness, keepScreenOn, volume, toolbar, autoPlayInterval);
    }

    @Test
    public void settingsFailureRejectsWithSameException() {
        IllegalStateException failure = new IllegalStateException("settings failed");
        settingsService.failure = failure;
        RecordingPluginCall call = call("setReaderDisplayMode", "mode", "vertical");

        plugin.setReaderDisplayMode(call);

        assertEquals("settings failed", call.rejectionMessage);
        assertSame(failure, call.rejectionException);
    }

    @Test
    public void readerWidthAcceptsIntegerOrNull() {
        RecordingPluginCall save = call("setReaderWidthPercent", "value", 0);
        RecordingPluginCall missing = call("setReaderWidthPercent");
        RecordingPluginCall wrongType = call("setReaderWidthPercent", "value", "45");
        RecordingPluginCall reset = call("setReaderWidthPercent", "value", JSONObject.NULL);

        plugin.setReaderWidthPercent(save);
        assertSuccess(save);
        assertEquals(Integer.valueOf(0), settingsService.readerWidthPercent);

        plugin.setReaderWidthPercent(wrongType);
        assertRejected(wrongType, "value must be an integer or null");
        assertEquals(Integer.valueOf(0), settingsService.readerWidthPercent);

        plugin.setReaderWidthPercent(reset);
        assertSuccess(reset);
        assertNull(settingsService.readerWidthPercent);

        plugin.setReaderWidthPercent(call("setReaderWidthPercent", "value", 45));
        plugin.setReaderWidthPercent(missing);
        assertSuccess(missing);
        assertNull(settingsService.readerWidthPercent);
    }

    @Test
    public void stateQueriesAndVolumeEventUseExpectedPayload() {
        settingsService.volumeNavigation = true;
        RecordingPluginCall state = call(
            "setReaderState", "isActive", true, "isVertical", false);

        plugin.setReaderState(state);
        plugin.notifyVolumeKey("down");

        assertTrue(plugin.isReaderActive());
        assertFalse(plugin.isReaderVertical());
        assertTrue(plugin.isVolumeNavigationEnabled());
        assertTrue(state.resolvedData.getBool("success"));
        assertNotNull(volumeEvent);
        assertEquals("down", volumeEvent.getString("direction"));

        RecordingPluginCall autoPlay = call("setReaderAutoPlayActive", "enabled", true);
        plugin.setReaderAutoPlayActive(autoPlay);
        assertTrue(plugin.isReaderAutoPlayActive());
        assertSuccess(autoPlay);

        RecordingPluginCall inactive = call(
            "setReaderState", "isActive", false, "isVertical", false);
        plugin.setReaderState(inactive);
        assertFalse(plugin.isReaderAutoPlayActive());
    }

    @Test
    public void launchRoutesPublishAndAreConsumedInOrder() {
        ReaderPluginHandler.setPendingLaunchRoute("/download");
        ReaderPluginHandler.setPendingLaunchRoute("/about");
        plugin.notifyLaunchRoute("/about");
        RecordingPluginCall first = call("consumeLaunchRoute");
        RecordingPluginCall second = call("consumeLaunchRoute");
        RecordingPluginCall third = call("consumeLaunchRoute");

        plugin.consumeLaunchRoute(first);
        plugin.consumeLaunchRoute(second);
        plugin.consumeLaunchRoute(third);

        assertEquals("/about", launchRouteEvent.getString("route"));
        assertEquals("/download", first.resolvedData.getString("route"));
        assertEquals("/about", second.resolvedData.getString("route"));
        assertEquals(0, third.resolvedData.length());
        assertEquals(1, first.completionCount);
        assertEquals(1, second.completionCount);
        assertEquals(1, third.completionCount);
    }

    @Test
    public void realActivityAppliesWindowStateAndRoutesVolumeKey() throws Exception {
        readerHandler.destroy();
        readerHandler = null;

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Throwable[] failure = new Throwable[1];
            scenario.onActivity(activity -> {
                try {
                    JqViewerPlugin activePlugin = JqViewerPlugin.getInstance();
                    assertNotNull(activePlugin);

                    RecordingPluginCall orientation = call(
                        "setReaderScreenOrientation", "orientation", "portrait");
                    RecordingPluginCall brightness = call(
                        "setReaderBrightness", "brightness", 0.35f);
                    RecordingPluginCall keepScreenOn = call(
                        "setReaderKeepScreenOn", "enabled", true);
                    RecordingPluginCall volume = call(
                        "setReaderVolumeNavigation", "enabled", true);
                    RecordingPluginCall fullscreen = call(
                        "setReaderFullscreen", "enabled", true);
                    RecordingPluginCall state = call(
                        "setReaderState", "isActive", true, "isVertical", true);

                    activePlugin.setReaderScreenOrientation(orientation);
                    activePlugin.setReaderBrightness(brightness);
                    activePlugin.setReaderKeepScreenOn(keepScreenOn);
                    activePlugin.setReaderVolumeNavigation(volume);
                    activePlugin.setReaderFullscreen(fullscreen);
                    activePlugin.setReaderState(state);

                    assertSuccess(
                        orientation, brightness, keepScreenOn, volume, fullscreen, state);
                    assertEquals(
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                        activity.getRequestedOrientation());
                    assertEquals(
                        0.35f,
                        activity.getWindow().getAttributes().screenBrightness,
                        0f);
                    assertTrue((activity.getWindow().getAttributes().flags
                        & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);
                    assertTrue(activity.dispatchKeyEvent(
                        new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)));

                    RecordingPluginCall volumeNavigationOff = call(
                        "setReaderVolumeNavigation", "enabled", false);
                    RecordingPluginCall autoPlay = call("setReaderAutoPlayActive", "enabled", true);
                    ReaderPluginHandler activeHandler = readerHandler(activePlugin);
                    float originalRate = activity.getWindow().getAttributes().preferredRefreshRate;
                    float playbackRate = expectedPlaybackRate(activity, originalRate);
                    activePlugin.setReaderVolumeNavigation(volumeNavigationOff);
                    activePlugin.setReaderAutoPlayActive(autoPlay);
                    assertSuccess(volumeNavigationOff, autoPlay);
                    assertEquals(playbackRate, submittedWindowRate(activity), 0f);
                    assertTrue(activity.dispatchKeyEvent(
                        new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)));

                    // 重复同步不能覆盖进入播放前的偏好，前后台切换保留播放状态。
                    activePlugin.setReaderAutoPlayActive(call("setReaderAutoPlayActive", "enabled", true));
                    activeHandler.setHostResumed(false);
                    assertEquals(originalRate, submittedWindowRate(activity), 0f);
                    assertTrue(activePlugin.isReaderAutoPlayActive());
                    activeHandler.setHostResumed(true);
                    assertEquals(playbackRate, submittedWindowRate(activity), 0f);
                    activePlugin.setReaderState(call(
                        "setReaderState", "isActive", true, "isVertical", false));
                    assertEquals(originalRate, submittedWindowRate(activity), 0f);
                    activePlugin.setReaderState(call(
                        "setReaderState", "isActive", true, "isVertical", true));
                    assertEquals(playbackRate, submittedWindowRate(activity), 0f);

                    RecordingPluginCall stopAutoPlay = call(
                        "setReaderAutoPlayActive", "enabled", false);
                    activePlugin.setReaderAutoPlayActive(stopAutoPlay);
                    assertSuccess(stopAutoPlay);
                    assertEquals(originalRate, submittedWindowRate(activity), 0f);

                    assertNotNull(field(activeHandler, "readerInsetsContainer"));

                    RecordingPluginCall exitFullscreen = call(
                        "setReaderFullscreen", "enabled", false);
                    RecordingPluginCall exitState = call(
                        "setReaderState", "isActive", false, "isVertical", false);
                    RecordingPluginCall resetOrientation = call(
                        "setReaderScreenOrientation", "orientation", "auto");
                    RecordingPluginCall resetBrightness = call(
                        "setReaderBrightness", "brightness", -1f);
                    RecordingPluginCall clearKeepScreenOn = call(
                        "setReaderKeepScreenOn", "enabled", false);
                    RecordingPluginCall clearVolume = call(
                        "setReaderVolumeNavigation", "enabled", false);

                    activePlugin.setReaderFullscreen(exitFullscreen);
                    activePlugin.setReaderAutoPlayActive(call("setReaderAutoPlayActive", "enabled", true));
                    assertEquals(playbackRate, submittedWindowRate(activity), 0f);
                    activePlugin.setReaderState(exitState);
                    assertEquals(originalRate, submittedWindowRate(activity), 0f);
                    activePlugin.setReaderScreenOrientation(resetOrientation);
                    activePlugin.setReaderBrightness(resetBrightness);
                    activePlugin.setReaderKeepScreenOn(clearKeepScreenOn);
                    activePlugin.setReaderVolumeNavigation(clearVolume);

                    assertSuccess(
                        exitFullscreen,
                        exitState,
                        resetOrientation,
                        resetBrightness,
                        clearKeepScreenOn,
                        clearVolume);

                    activeHandler.destroy();
                    assertFalse(activeHandler.isReaderActive());
                    assertNull(field(activeHandler, "readerInsetsContainer"));
                } catch (Throwable error) {
                    failure[0] = error;
                }
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            if (failure[0] != null) {
                throw new AssertionError(failure[0]);
            }
        }
    }

    // 检查 WindowManager 更新给已挂载窗口的布局参数，实际面板刷新率由系统调度。
    private static float submittedWindowRate(MainActivity activity) {
        WindowManager.LayoutParams params =
            (WindowManager.LayoutParams) activity.getWindow().getDecorView().getLayoutParams();
        return params.preferredRefreshRate;
    }

    private static float expectedPlaybackRate(MainActivity activity, float original) {
        Display display = activity.getWindow().getDecorView().getDisplay();
        Display.Mode current = display.getMode();
        float highest = (float) Arrays.stream(display.getSupportedModes())
            .filter(mode -> mode.getPhysicalWidth() == current.getPhysicalWidth()
                && mode.getPhysicalHeight() == current.getPhysicalHeight())
            .mapToDouble(Display.Mode::getRefreshRate)
            .filter(rate -> rate > 60f + REFRESH_RATE_TOLERANCE_HZ)
            .max().orElse(original);
        return Math.abs(highest - original) <= REFRESH_RATE_TOLERANCE_HZ ? original : highest;
    }

    private static RecordingPluginCall call(String methodName, Object... values) {
        JSObject data = new JSObject();
        for (int index = 0; index < values.length; index += 2) {
            data.put((String) values[index], values[index + 1]);
        }
        return new RecordingPluginCall(methodName, data);
    }

    private static void assertSuccess(RecordingPluginCall... calls) {
        for (RecordingPluginCall call : calls) {
            assertEquals(1, call.completionCount);
            assertNotNull(call.resolvedData);
            assertTrue(call.resolvedData.getBool("success"));
        }
    }

    private static void assertRejected(RecordingPluginCall call, String message) {
        assertEquals(message, call.rejectionMessage);
        assertEquals(1, call.completionCount);
        assertNull(call.resolvedData);
    }

    private static void injectReaderHandler(JqViewerPlugin plugin,
                                            ReaderPluginHandler handler) throws Exception {
        Field field = JqViewerPlugin.class.getDeclaredField("readerHandler");
        field.setAccessible(true);
        field.set(plugin, handler);
    }

    private static ReaderPluginHandler readerHandler(JqViewerPlugin plugin) throws Exception {
        return (ReaderPluginHandler) field(plugin, "readerHandler");
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static final class FakeSettingsService extends SettingsService {

        private String displayMode;
        private Integer readerWidthPercent;
        private String orientation;
        private float brightness;
        private boolean keepScreenOn;
        private boolean volumeNavigation;
        private boolean autoShowToolbarAtEnd;
        private double autoPlayInterval;
        private RuntimeException failure;

        private FakeSettingsService() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public void setReaderDisplayMode(String mode) {
            failIfNeeded();
            displayMode = mode;
        }

        @Override
        public void setReaderWidthPercent(Integer value) {
            failIfNeeded();
            readerWidthPercent = value;
        }

        @Override
        public void setReaderScreenOrientation(String value) {
            failIfNeeded();
            orientation = value;
        }

        @Override
        public void setReaderBrightness(float value) {
            failIfNeeded();
            brightness = value;
        }

        @Override
        public void setReaderKeepScreenOn(boolean enabled) {
            failIfNeeded();
            keepScreenOn = enabled;
        }

        @Override
        public void setReaderVolumeNavigation(boolean enabled) {
            failIfNeeded();
            volumeNavigation = enabled;
        }

        @Override
        public boolean getReaderVolumeNavigation() {
            return volumeNavigation;
        }

        @Override
        public void setReaderAutoShowToolbarAtEnd(boolean enabled) {
            failIfNeeded();
            autoShowToolbarAtEnd = enabled;
        }

        @Override
        public void setReaderAutoPlayInterval(double seconds) {
            failIfNeeded();
            autoPlayInterval = seconds;
        }

        private void failIfNeeded() {
            if (failure != null) {
                throw failure;
            }
        }
    }
}
