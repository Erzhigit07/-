package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlite.PartDatasetImporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class PartCategoryTest {
    @TempDir Path directory;
    @Test void mapsDatasetLabelsAndKeepsUnknownValuesExplicit() {
        assertEquals(PartCategory.GRAPHICS_CARD, PartCategory.fromDataset(" Tarjetas GRÁFICAS "));
        assertEquals(PartCategory.SOUND_CARD, PartCategory.fromDataset("Tarjetas de Sonido"));
        assertEquals(PartCategory.SOUND_CARD, PartCategory.fromDataset("Tarjetas de sonido"));
        assertEquals(PartCategory.OTHER, PartCategory.fromDataset("unknown"));
        assertEquals(PartCategory.OTHER, PartCategory.fromDataset(null));
        assertThrows(IllegalArgumentException.class, () -> new Part(0, "SKU", "Name", BigDecimal.ONE, null));
    }
    @Test void searchAndCategoryAreCombinedAndAllCategoriesRemainsAvailable() {
        var gpu = new Part(1, "RTX-1", "Graphics", BigDecimal.ONE, PartCategory.GRAPHICS_CARD);
        assertTrue(new PartFilter(" rTx ", PartCategory.GRAPHICS_CARD).test(gpu));
        assertFalse(new PartFilter("RTX", PartCategory.MEMORY).test(gpu));
        assertFalse(new PartFilter("RAM", PartCategory.GRAPHICS_CARD).test(gpu));
        assertTrue(new PartFilter("", null).test(gpu));
        assertTrue(new PartFilter("graphics", null).test(gpu));
    }
    @Test void csvUsesTheLatestCategoryAlongWithLatestProductData() throws Exception {
        Path csv = directory.resolve("categories.csv");
        Files.writeString(csv, """
                timestamp,name,product_number,price,category
                1,Old,X,1,Memoria RAM
                3,Latest,X,2,Tarjetas graficas
                2,Earlier,X,3,Torres
                4,Unknown,Y,4,New category
                """);
        var source = PartDatasetImporter.prepare(csv, new BigDecimal("501.68"));
        assertEquals(2, source.parts().size());
        assertEquals(PartCategory.GRAPHICS_CARD, source.parts().getFirst().category());
        assertEquals(new BigDecimal("1003.36"), source.parts().getFirst().unitPrice());
        assertEquals(PartCategory.OTHER, source.parts().getLast().category());
    }
}
