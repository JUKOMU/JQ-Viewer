package io.github.jukomu.feature.download.notification;

import android.graphics.Bitmap;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

public class DownloadNotificationCoverInstrumentedTest {
    @Test
    public void buildingTaskNotificationReadsCoverOnceEvenOnCacheMiss() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var reads = new AtomicInteger();
        var notifications = new DownloadNotificationHelper(context) {
            @Override
            Bitmap loadCover(String url) {
                reads.incrementAndGet();
                return null;
            }
        };
        notifications.registerTask("1_2");
        notifications.showVerifying(1, "1_2", "作品", "2", "章节", "https://old.test/media/albums/1.jpg");
        assertEquals(1, reads.get());
    }
}
