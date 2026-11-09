package kz.servicecenter;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.security.TestSessions;
import kz.servicecenter.service.*;
import kz.servicecenter.ui.*;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

/** Optional desktop check, always uses its own database under target/category-ui. */
public final class CategoryUiSmoke {
    private static Stage stage;
    private static TableView<Part> table;
    public static void main(String[] args) throws Exception {
        Path output = Path.of("target/category-ui"); Files.createDirectories(output);
        var db = new Database(output.resolve("ui-" + UUID.randomUUID() + ".db"));
        db.initialize();
        var repository = new SqlitePartRepository(db);
        var gpu = repository.insert(new Part(0, "GPU-RTX", "Видеокарта RTX", new BigDecimal("150000"), PartCategory.GRAPHICS_CARD));
        repository.insert(new Part(0, "RAM-DDR4", "Память DDR4", new BigDecimal("25000"), PartCategory.MEMORY));
        repository.insert(new Part(0, "CASE-ATX", "Корпус ATX", new BigDecimal("35000"), PartCategory.CASE));
        var session = TestSessions.admin();
        var parts = new PartService(session, repository);
        var clients = new SqliteClientRepository(db);
        var orders = new SqliteRepairOrderRepository(db);
        var technicians = new SqliteTechnicianRepository(db);
        var orderService = new RepairOrderService(session, orders, technicians);
        var order = orderService.createOrder(new Client("UI fixture", "100"), new Device(DeviceType.DESKTOP, "Brand", "PC", ""), "Repair");
        orderService.addItem(order.getId(), ItemType.PART, gpu.name(), 1, gpu.unitPrice());
        var snapshots = orderService.getOrder(order.getId()).getItems();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            fx(() -> {
                stage = new Stage();
                var admin = new OrdersView(orderService, new TechnicianService(session, technicians),
                        new ClientService(session, clients, orders), parts, null);
                stage.setScene(new Scene(admin, 1250, 760)); stage.show();
                if (!((Button) stage.getScene().lookup("#open-parts")).getText().equals("Комплектующие")) throw new AssertionError("Section title");
                stage.setScene(new Scene(new PartsView(parts), 1100, 760)); stage.sizeToScene();
                stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
                @SuppressWarnings("unchecked") var actual = (TableView<Part>) stage.getScene().lookup("#parts-table");
                table = actual;
                requireRows(3);
                filter(PartCategory.MEMORY); requireRows(1);
                field("part-search", "GPU"); requireRows(0);
                click("part-clear-filters"); requireRows(3);
                filter(PartCategory.GRAPHICS_CARD); requireRows(1);
                table.getSelectionModel().selectFirst();
                category().setValue(PartCategory.MEMORY);
                click("part-save");
                requireRows(3); // Saving an item outside the filter must reveal it.
                var saved = repository.findById(gpu.id()).orElseThrow();
                if (saved.category() != PartCategory.MEMORY || !saved.unitPrice().equals(gpu.unitPrice())) throw new AssertionError("Category edit");
                if (table.getSelectionModel().getSelectedItem().id() != gpu.id()) throw new AssertionError("Selection lost");
                category().setValue(PartCategory.CASE); click("part-cancel");
                if (category().getValue() != PartCategory.MEMORY) throw new AssertionError("Cancel category");
                click("part-create");
                field("part-sku", "NEW-CPU"); field("part-name", "Процессор");
                field("part-price", "501,68"); category().setValue(PartCategory.PROCESSOR); click("part-save");
                requireRows(4);
                filter(PartCategory.PROCESSOR); field("part-search", "new"); requireRows(1);
                if (!table.getItems().getFirst().unitPrice().equals(new BigDecimal("501.68"))) throw new AssertionError("Price changed");
                click("part-clear-filters"); requireRows(4);
                if (!snapshots.equals(orderService.getOrder(order.getId()).getItems())) throw new AssertionError("Order snapshot changed");
                screenshot(output.resolve("components.png"));
                return null;
            });
            System.out.println("UI PASS: section name, combined filters, category editing, reveal after save, cancel, create, order snapshots.");
        } finally { fx(() -> { if (stage != null) stage.close(); return null; }); Platform.exit(); }
    }
    private static void filter(PartCategory value) {
        var box = (ComboBox<?>) stage.getScene().lookup("#part-category-filter");
        for (int i = 0; i < box.getItems().size(); i++) if (box.getItems().get(i).toString().equals(value.toString())) {
            box.getSelectionModel().select(i); return;
        }
        throw new AssertionError("Category option missing");
    }
    @SuppressWarnings("unchecked") private static ComboBox<PartCategory> category() {
        return (ComboBox<PartCategory>) stage.getScene().lookup("#part-category");
    }
    private static void requireRows(int count) { if (table.getItems().size() != count) throw new AssertionError("Expected " + count + " rows"); }
    private static void field(String id, String value) { ((TextInputControl) stage.getScene().lookup("#" + id)).setText(value); }
    private static void click(String id) { ((Button) stage.getScene().lookup("#" + id)).fire(); }
    private static <T> T fx(Callable<T> work) throws Exception {
        var result = new CompletableFuture<T>();
        Platform.runLater(() -> { try { result.complete(work.call()); } catch (Throwable e) { result.completeExceptionally(e); } });
        return result.get(30, TimeUnit.SECONDS);
    }
    private static void screenshot(Path path) throws Exception {
        stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
        var image = stage.getScene().snapshot(null);
        var output = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++) for (int x = 0; x < output.getWidth(); x++) output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        ImageIO.write(output, "png", path.toFile());
    }
}
