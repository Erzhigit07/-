package kz.servicecenter;

import kz.servicecenter.model.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RepairOrderTest {
    private RepairOrder order() {
        return RepairOrder.create(new Client("Айдар", "+7 700 123 45 67"),
                new Device(DeviceType.LAPTOP, "Lenovo", "ThinkPad", "SN-1"), "Не включается");
    }

    @Test
    void cannotIssueUnfinishedRepair() {
        var order = order();
        assertThrows(IllegalArgumentException.class, () -> order.changeStatus(RepairStatus.ISSUED));
        assertEquals(RepairStatus.ACCEPTED, order.getStatus());
    }

    @Test
    void completesRepairAndPreventsReopening() {
        var order = order();
        order.changeStatus(RepairStatus.DIAGNOSTICS);
        order.changeStatus(RepairStatus.IN_REPAIR);
        order.changeStatus(RepairStatus.READY);
        order.changeStatus(RepairStatus.ISSUED);
        assertThrows(IllegalArgumentException.class, () -> order.changeStatus(RepairStatus.IN_REPAIR));
        assertEquals(RepairStatus.ISSUED, order.getStatus());
    }

    @Test
    void cancellationIsTerminal() {
        var order = order();
        order.changeStatus(RepairStatus.CANCELLED);
        assertThrows(IllegalArgumentException.class, () -> order.changeStatus(RepairStatus.DIAGNOSTICS));
    }

    @Test
    void rejectsBlankClientAndProblem() {
        assertThrows(IllegalArgumentException.class, () -> new Client("  ", "123"));
        assertThrows(IllegalArgumentException.class, () -> RepairOrder.create(order().getClient(), order().getDevice(), " "));
    }
}
