package io.github.jukomu.feature.export;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ExportServiceTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void buildsSingleVolumeWhenSplitIsDisabled() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "merged.pdf");

        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 205, 0);

        assertEquals(1, volumes.size());
        assertEquals(0, volumes.get(0).start);
        assertEquals(205, volumes.get(0).end);
        assertSame(output, volumes.get(0).file);
    }

    @Test
    public void heartbeatUsesPageOrTimeThresholdAndAlwaysLogsLastPage() {
        assertFalse(ExportService.shouldLogHeartbeat(1_000_000_000L,
            0L, 10, 1, 100));
        assertTrue(ExportService.shouldLogHeartbeat(1_000_000_000L,
            0L, 26, 1, 100));
        assertTrue(ExportService.shouldLogHeartbeat(5_000_000_000L,
            0L, 10, 1, 100));
        assertTrue(ExportService.shouldLogHeartbeat(1L,
            0L, 100, 99, 100));
    }

    @Test
    public void buildsVolumesFromTheWholeMergedPageRange() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "merged.pdf");

        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 205, 100);

        assertEquals(3, volumes.size());
        assertVolume(volumes.get(0), 0, 100, "merged_001-100.pdf");
        assertVolume(volumes.get(1), 100, 200, "merged_101-200.pdf");
        assertVolume(volumes.get(2), 200, 205, "merged_201-205.pdf");
    }

    @Test
    public void preservesNestedTargetDirectoriesWhenSplittingVolumes() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "merged.pdf");

        List<ExportService.ExportVolume> volumes = ExportService.buildVolumes(
            output, 205, 100, "295852/merged.pdf", "/exports/295852/merged.pdf");

        assertEquals("295852/merged_001-100.pdf", volumes.get(0).targetName);
        assertEquals("295852/merged_101-200.pdf", volumes.get(1).targetName);
        assertEquals("295852/merged_201-205.pdf", volumes.get(2).targetName);
    }

    @Test
    public void buildsArchiveVolumesWithTheirOwnExtension() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "merged.cbz");

        List<ExportService.ExportVolume> volumes = ExportService.buildVolumes(
            output, 205, 100, "merged.cbz", "/exports/merged.cbz", "cbz");

        assertVolume(volumes.get(0), 0, 100, "merged_001-100.cbz");
        assertEquals("merged_001-100.cbz", volumes.get(0).targetName);
        assertEquals("/exports/merged_001-100.cbz", volumes.get(0).displayPath);
    }

    @Test
    public void removesOnlyTheTargetStaleArtifacts() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "merged.pdf");
        File other = new File(temporaryFolder.getRoot(), "other.pdf.tmp");
        File temp = PdfBoxExportWriter.getTempFile(output);
        File workDir = PdfBoxExportWriter.getWorkDirectory(output);
        File chunk = new File(workDir, "chunk-00000.pdf");

        assertTrue(other.createNewFile());
        assertTrue(temp.createNewFile());
        assertTrue(workDir.mkdirs());
        assertTrue(chunk.createNewFile());

        PdfBoxExportWriter.cleanStaleArtifacts(output);

        assertFalse(temp.exists());
        assertFalse(workDir.exists());
        assertTrue(other.exists());
    }

    @Test
    public void estimatesOriginalExportSpaceFromWorstVolumeAndExistingFinalDelta()
        throws Exception {
        File output = new File(temporaryFolder.getRoot(), "merged.pdf");
        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 4, 2);
        Files.write(volumes.get(0).file.toPath(), new byte[1_000]);
        List<PdfBoxExportWriter.ExportImageDescriptor> images = Arrays.asList(
            descriptor(100),
            descriptor(100),
            descriptor(100),
            descriptor(100)
        );

        long requiredBytes = ExportService.estimateRequiredBytesForExport(
            volumes,
            images,
            true
        );

        assertEquals((16L * 1024L * 1024L) + 440L, requiredBytes);
    }

    @Test
    public void estimatesCompressedVolumeSpaceWithLegacyInputByteBaseline() {
        List<PdfBoxExportWriter.ExportImageDescriptor> images = Arrays.asList(
            descriptor(120),
            descriptor(80)
        );

        long requiredBytes = ExportService.estimateRequiredBytesForVolume(images, false);

        assertEquals((16L * 1024L * 1024L) + 400L, requiredBytes);
    }

    @Test
    public void rejectsExistingOutputWithoutOverwritePermission() throws Exception {
        File output = temporaryFolder.newFile("existing.pdf");
        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 10, 0);

        IOException error = assertThrows(IOException.class,
            () -> ExportService.ensureOverwriteAllowed(volumes, false));

        assertTrue(error.getMessage().startsWith("PDF_OUTPUT_EXISTS:"));
        ExportService.ensureOverwriteAllowed(volumes, true);
    }

    @Test
    public void copiesSafDataAndChecksCancellationAfterFixedByteAmount() throws Exception {
        byte[] source = new byte[128 * 1024];
        Arrays.fill(source, (byte) 7);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicInteger checks = new AtomicInteger();

        ExportService.ExportCancelledException error = assertThrows(
            ExportService.ExportCancelledException.class,
            () -> ExportService.copySafData(
                new ByteArrayInputStream(source),
                output,
                () -> {
                    if (checks.incrementAndGet() == 2) {
                        throw new ExportService.ExportCancelledException();
                    }
                }
            )
        );

        assertEquals("导出已取消", error.getMessage());
        assertEquals(2, checks.get());
        assertEquals(64 * 1024, output.size());
    }

    @Test
    public void copiesSafDataNormallyAndFlushesTheOutput() throws Exception {
        byte[] source = new byte[32 * 1024];
        Arrays.fill(source, (byte) 3);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        ExportService.copySafData(
            new ByteArrayInputStream(source), output, () -> {
            }
        );

        assertArrayEquals(source, output.toByteArray());
    }

    @Test
    public void preservesCopyFailureAndClosesTheStreams() {
        IOException failure = new IOException("copy failed");
        TrackingInputStream input = new TrackingInputStream(new byte[1]);
        OutputStream output = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw failure;
            }
        };

        IOException actual = assertThrows(IOException.class,
            () -> ExportService.copySafDestination(null, input, output, () -> {
            }));

        assertSame(failure, actual);
        assertTrue(input.closed);
    }

    @Test
    public void cleansOnlyTheMatchingOwnedPathVolume() throws Exception {
        File volume = temporaryFolder.newFile("volume.pdf");
        File otherVolume = temporaryFolder.newFile("other-volume.pdf");
        Files.write(volume.toPath(), new byte[]{1, 2, 3});
        Files.write(otherVolume.toPath(), new byte[]{4, 5, 6});

        ExportService.cleanupOwnedPathOutput(
            null,
            volume,
            "file:path:" + volume.getCanonicalPath(),
            volume.getCanonicalPath(),
            volume.length(),
            volume.lastModified(),
            new IOException("PDF 导出已取消")
        );

        assertFalse(volume.exists());
        assertTrue(otherVolume.exists());
    }

    @Test
    public void retryRequiresThePersistedChapterAndVolumeLayout() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "retry.pdf");
        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 205, 100);
        ExportService.ensureRetryLayoutUnchanged(
            Arrays.asList(100, 105), volumes, Arrays.asList(100, 105), 205, 100, "pdf");

        IOException pageError = assertThrows(IOException.class,
            () -> ExportService.ensureRetryLayoutUnchanged(
                Arrays.asList(100, 104), volumes, Arrays.asList(100, 105), 205, 100, "pdf"));
        assertTrue(pageError.getMessage().startsWith("PDF_RETRY_LAYOUT_CHANGED:"));
    }

    @Test
    public void retryKeepsThePersistedVolumeNameAndRejectsChangedPageRanges() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "retry.pdf");
        List<ExportService.ExportVolume> volumes =
            ExportService.buildVolumes(output, 205, 100);
        List<ExportService.ExportVolume> persistedVolumes = Arrays.asList(
            volumes.get(0),
            new ExportService.ExportVolume(
                volumes.get(1).start,
                volumes.get(1).end,
                new File(temporaryFolder.getRoot(), "book__name.pdf")),
            volumes.get(2));

        ExportService.ensureRetryLayoutUnchanged(
            Arrays.asList(205), persistedVolumes, Arrays.asList(205), 205, 100, "pdf");
        IOException error = assertThrows(IOException.class,
            () -> ExportService.ensureRetryLayoutUnchanged(
                Arrays.asList(205), persistedVolumes, Arrays.asList(205), 205, 90, "pdf"));

        assertTrue(error.getMessage().startsWith("PDF_RETRY_LAYOUT_CHANGED:"));
    }

    @Test
    public void archiveRetryUsesFormatSpecificLayoutError() throws Exception {
        File output = new File(temporaryFolder.getRoot(), "retry.cbz");
        List<ExportService.ExportVolume> volumes = ExportService.buildVolumes(
            output, 2, 0, "retry.cbz", output.getAbsolutePath(), "cbz");

        IOException error = assertThrows(IOException.class,
            () -> ExportService.ensureRetryLayoutUnchanged(
                Arrays.asList(1), volumes, Arrays.asList(2), 2, 0, "cbz"));

        assertTrue(error.getMessage().startsWith("CBZ_RETRY_LAYOUT_CHANGED:"));
    }

    private static void assertVolume(ExportService.ExportVolume volume, int start, int end,
                                     String fileName) {
        assertEquals(start, volume.start);
        assertEquals(end, volume.end);
        assertEquals(fileName, volume.file.getName());
    }

    private static PdfBoxExportWriter.ExportImageDescriptor descriptor(long fileBytes) {
        return new PdfBoxExportWriter.ExportImageDescriptor(
            new File("image.jpg"),
            "image/jpeg",
            10,
            10,
            fileBytes,
            true
        );
    }

    private static final class TrackingInputStream extends ByteArrayInputStream {
        boolean closed;

        TrackingInputStream(byte[] source) {
            super(source);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
