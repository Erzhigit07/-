package kz.servicecenter.model;

import java.util.List;

public enum RepairStatus {
    ACCEPTED("Принят"), DIAGNOSTICS("Диагностика"), IN_REPAIR("Ремонт"),
    READY("Готов"), ISSUED("Выдан"), CANCELLED("Отменён");

    private final String label;

    RepairStatus(String label) { this.label = label; }

    public List<RepairStatus> allowedNext() {
        return switch (this) {
            case ACCEPTED -> List.of(DIAGNOSTICS, CANCELLED);
            case DIAGNOSTICS -> List.of(IN_REPAIR, CANCELLED);
            case IN_REPAIR -> List.of(READY, CANCELLED);
            case READY -> List.of(ISSUED);
            case ISSUED, CANCELLED -> List.of();
        };
    }

    @Override
    public String toString() { return label; }
}
