package kz.servicecenter.repository;

import kz.servicecenter.model.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** Shared fictional fixtures. Every returned list and its values are immutable. */
public final class DemoDataset {
    private DemoDataset() { }

    public static List<Client> clients() {
        var names = List.of("Айдар Нурланов", "Алия Сейтова", "Данияр Омаров", "Аружан Касымова",
                "Тимур Ибраев", "Анастасия Волкова", "Ерлан Смагулов", "Мария Соколова",
                "Нурсултан Ахметов", "Диана Ким", "Айдар Нурланов", "София Орлова");
        var result = new ArrayList<Client>();
        for (int i = 0; i < names.size(); i++) {
            result.add(new Client(names.get(i) + " (демо)", "+7 (000) 000-00-" + String.format(java.util.Locale.ROOT, "%02d", i + 1)));
        }
        return List.copyOf(result);
    }

    public static List<Technician> technicians() {
        return List.of(
                new Technician(0, "Марат Садыков (демо)", "+7 (000) 100-00-01", "Ноутбуки и накопители"),
                new Technician(0, "Елена Смирнова (демо)", "+7 (000) 100-00-02", "Диагностика и настройка ОС"),
                new Technician(0, "Руслан Алимов (демо)", "+7 (000) 100-00-03", "Настольные ПК и память"),
                new Technician(0, "Алия Турсунова (демо)", "+7 (000) 100-00-04", "Питание и аккумуляторы"),
                new Technician(0, "Сергей Петров (демо)", "+7 (000) 100-00-05", "Материнские платы"),
                new Technician(0, "Дамир Исаков (демо)", "+7 (000) 100-00-06", "Охлаждение и периферия"));
    }

    private static Part part(String sku, String name, String price, PartCategory category) {
        return new Part(0, sku, name, new BigDecimal(price), category);
    }

    public static List<Part> parts() {
        return List.of(
                part("DEMO-SSD-SATA-512", "SSD SATA 512 ГБ", "18500.00", PartCategory.STORAGE),
                part("DEMO-SSD-NVME-1TB", "SSD NVMe 1 ТБ", "34000.00", PartCategory.STORAGE),
                part("DEMO-RAM-DDR4-8", "Память DDR4 8 ГБ", "12500.00", PartCategory.MEMORY),
                part("DEMO-RAM-DDR4-16", "Память DDR4 16 ГБ", "21000.00", PartCategory.MEMORY),
                part("DEMO-BATTERY-LT", "Аккумулятор ноутбука", "26500.00", PartCategory.OTHER),
                part("DEMO-PSU-500", "Блок питания 500 Вт", "28000.00", PartCategory.POWER_SUPPLY),
                part("DEMO-FAN-80", "Вентилятор 80 мм", "4500.00", PartCategory.COOLING),
                part("DEMO-PASTE-4G", "Термопаста 4 г", "3500.50", PartCategory.COOLING),
                part("DEMO-KEYBOARD-LT", "Клавиатура ноутбука", "15000.00", PartCategory.OTHER),
                part("DEMO-WIFI-AC", "Модуль Wi-Fi AC", "7500.00", PartCategory.ACCESSORY),
                part("DEMO-SATA-CABLE", "Кабель SATA", "1200.00", PartCategory.ACCESSORY),
                part("DEMO-CMOS-2032", "Батарейка CMOS CR2032", "650.00", PartCategory.OTHER));
    }

    public record OrderSeed(int client, int technician, DeviceType type, String brand, String model,
                             String problem, RepairStatus status, int part, int quantity, String work, String workPrice) { }

    public static List<OrderSeed> orders() {
        return List.of(
                new OrderSeed(0, 0, DeviceType.LAPTOP, "Lenovo", "ThinkPad T480", "Медленная загрузка системы", RepairStatus.ISSUED, 0, 1, "Установка SSD и перенос системы", "8000.00"),
                new OrderSeed(1, 1, DeviceType.LAPTOP, "ASUS", "VivoBook 15", "Накопитель не определяется", RepairStatus.ISSUED, 1, 1, "Замена накопителя", "5000.00"),
                new OrderSeed(2, 2, DeviceType.DESKTOP, "HP", "ProDesk 400", "Не хватает оперативной памяти", RepairStatus.ISSUED, 2, 2, "Установка и проверка памяти", "3000.00"),
                new OrderSeed(0, 2, DeviceType.DESKTOP, "Dell", "OptiPlex 7080", "Ошибки памяти", RepairStatus.READY, 3, 1, "Замена модуля памяти", "3000.00"),
                new OrderSeed(3, 3, DeviceType.LAPTOP, "Acer", "Aspire 5", "Быстро разряжается", RepairStatus.READY, 4, 1, "Замена аккумулятора", "4000.00"),
                new OrderSeed(4, 4, DeviceType.DESKTOP, "Lenovo", "ThinkCentre M720", "Не включается после скачка напряжения", RepairStatus.READY, 5, 1, "Замена блока питания", "5000.00"),
                new OrderSeed(5, 5, DeviceType.DESKTOP, "ASUS", "ExpertCenter D5", "Шум при работе", RepairStatus.IN_REPAIR, 6, 1, "Замена вентилятора", "2500.00"),
                new OrderSeed(6, 0, DeviceType.LAPTOP, "HP", "Pavilion 15", "Перегрев и выключение", RepairStatus.IN_REPAIR, 7, 1, "Чистка системы охлаждения", "6500.00"),
                new OrderSeed(7, 5, DeviceType.LAPTOP, "Lenovo", "IdeaPad 3", "Не работают клавиши", RepairStatus.IN_REPAIR, 8, 1, "Замена клавиатуры", "4500.00"),
                new OrderSeed(8, 1, DeviceType.LAPTOP, "Dell", "Latitude 5420", "Пропадает беспроводная сеть", RepairStatus.IN_REPAIR, 9, 1, "Установка и настройка Wi-Fi", "3500.00"),
                new OrderSeed(9, 2, DeviceType.DESKTOP, "Acer", "Veriton X", "Пропадает второй диск", RepairStatus.IN_REPAIR, 10, 1, "Замена кабеля и проверка диска", "2000.00"),
                new OrderSeed(10, 4, DeviceType.DESKTOP, "HP", "EliteDesk 800", "Сбрасываются дата и настройки BIOS", RepairStatus.IN_REPAIR, 11, 1, "Замена батарейки и настройка BIOS", "2500.00"),
                new OrderSeed(0, 0, DeviceType.LAPTOP, "Lenovo", "ThinkPad T480", "Проверка разъёма зарядки", RepairStatus.DIAGNOSTICS, -1, 0, "Диагностика цепей питания", "2500.00"),
                new OrderSeed(1, 1, DeviceType.LAPTOP, "ASUS", "VivoBook 15", "Периодические зависания", RepairStatus.DIAGNOSTICS, -1, 0, "Проверка программного обеспечения", "1500.00"),
                new OrderSeed(2, 5, DeviceType.DESKTOP, "HP", "ProDesk 400", "Клиент отказался от ремонта после осмотра", RepairStatus.CANCELLED, -1, 0, "Первичный осмотр", "0.00"),
                new OrderSeed(3, -1, DeviceType.LAPTOP, "Acer", "Aspire 5", "Повреждён корпус", RepairStatus.ACCEPTED, -1, 0, null, null),
                new OrderSeed(4, -1, DeviceType.DESKTOP, "Lenovo", "ThinkCentre M720", "Нет изображения", RepairStatus.ACCEPTED, -1, 0, null, null),
                new OrderSeed(5, -1, DeviceType.LAPTOP, "MSI", "Modern 14", "Требуется диагностика звука", RepairStatus.ACCEPTED, -1, 0, null, null));
    }
}
