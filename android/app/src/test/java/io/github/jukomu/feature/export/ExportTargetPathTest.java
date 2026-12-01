package io.github.jukomu.feature.export;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ExportTargetPathTest {

    @Test
    public void normalizesSeparatorsAndKeepsNestedSegments() {
        assertEquals("295852/book.pdf", ExportTargetPath.normalize("295852\\book.pdf"));
        assertEquals(Arrays.asList("295852", "book.pdf"),
            ExportTargetPath.segments("295852/book.pdf"));
        assertEquals("295852/book_001-100.pdf",
            ExportTargetPath.withVolumeSuffix("295852/book.pdf", 1, 100));
    }

    @Test
    public void replacesInvalidCharactersAndKeepsTheExtension() {
        assertEquals("chapter_name.pdf", ExportTargetPath.normalize("chapter?:name.pdf"));
        assertEquals(".pdf", ExportTargetPath.normalize("???.pdf"));
        assertEquals("book/chapter_name.pdf",
            ExportTargetPath.normalize("book/??chapter:name??.pdf"));
    }

    @Test
    public void truncatesOnUtf8BoundariesAndKeepsVolumeRanges() {
        String title = "长标题🍀".repeat(120) + ".pdf";
        String name = ExportTargetPath.normalize(title);
        String volume = ExportTargetPath.withVolumeSuffix(name, 1000, 1010);

        assertTrue(volume.endsWith("_1000-1010.pdf"));
        assertTrue(volume.getBytes(StandardCharsets.UTF_8).length <= 255);
        assertEquals(volume, new String(volume.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        assertArrayEquals(new String[]{"series__one", "book__title.pdf"},
            ExportTargetPath.validatedSegments("series__one/book__title.pdf"));
    }

    @Test
    public void rejectsAbsoluteAndUnsafeSegments() {
        String[] invalid = {
            "/book.pdf", "\\book.pdf", "C:/book.pdf", "book.pdf/",
            "book//chapter.pdf", "./book.pdf", "../book.pdf", "book/../chapter.pdf",
        };
        for (String value : invalid) {
            assertThrows(IllegalArgumentException.class, () -> ExportTargetPath.segments(value));
        }
    }
}
