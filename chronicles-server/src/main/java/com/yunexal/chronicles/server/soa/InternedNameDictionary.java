package com.yunexal.chronicles.server.soa;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Compact integer-interned dictionary for procedural Ukrainian/lore citizen first names and dynasty houses.
 */
public final class InternedNameDictionary {
    private static final String[] DEFAULT_FIRST_NAMES = {
            "Яромир", "Всеволод", "Богдан", "Святослав", "Радомир", "Мстислав", "Олесь", "Тарас",
            "Зоряна", "Соломія", "Мирослава", "Лада", "Оксана", "Ярина", "Роксолана", "Дарина",
            "Корвин", "Альрік", "Торвальд", "Северин", "Кассіан", "Люціан", "Оріон", "Варфоломій",
            "Астрід", "Ізольда", "Фрея", "Селена", "Веста", "Ліра", "Елеонора", "Гелена"
    };

    private static final String[] DEFAULT_DYNASTIES = {
            "Залізнорукі", "Сірокам'яні", "Соколині", "Громовиці", "Чорноліські", "Золотоколосі",
            "Срібнокрилі", "Вогнеборці", "Буревісні", "Крем'яні", "Зорепадні", "Темноводні",
            "Біловезькі", "Яснозорі", "Крутоярські", "Вітрогони", "Мечоносці", "Скельні",
            "Туманні", "Багряні", "Попелясті", "Криголами", "Сонцестоячі", "Вартові"
    };

    private final CopyOnWriteArrayList<String> firstNames = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Integer> firstIndex = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<String> dynasties = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Integer> dynastyIndex = new ConcurrentHashMap<>();

    public InternedNameDictionary() {
        for (String fn : DEFAULT_FIRST_NAMES) internFirstName(fn);
        for (String dn : DEFAULT_DYNASTIES) internDynasty(dn);
    }

    public int internFirstName(String name) {
        return firstIndex.computeIfAbsent(name, k -> {
            firstNames.add(k);
            return firstNames.size() - 1;
        });
    }

    public int internDynasty(String dynasty) {
        return dynastyIndex.computeIfAbsent(dynasty, k -> {
            dynasties.add(k);
            return dynasties.size() - 1;
        });
    }

    public String getFirstName(int id) {
        return (id >= 0 && id < firstNames.size()) ? firstNames.get(id) : "Мандрівник";
    }

    public String getDynasty(int id) {
        return (id >= 0 && id < dynasties.size()) ? dynasties.get(id) : "Безрідні";
    }

    public int firstNamePoolSize() {
        return firstNames.size();
    }

    public int dynastyPoolSize() {
        return dynasties.size();
    }

    public String formatShortTagName(int firstId, int dynastyId, int agentId) {
        String latin = transliterateUkToAscii(getFirstName(firstId));
        // Vanilla GameProfile name limit is 16 chars
        String suffix = "_" + (agentId % 1000);
        int maxBase = Math.max(1, 16 - suffix.length());
        if (latin.length() > maxBase) {
            latin = latin.substring(0, maxBase);
        }
        return latin + suffix;
    }

    private static String transliterateUkToAscii(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            String rep = switch (Character.toLowerCase(c)) {
                case 'а' -> "a"; case 'б' -> "b"; case 'в' -> "v"; case 'г' -> "h";
                case 'ґ' -> "g"; case 'д' -> "d"; case 'е' -> "e"; case 'є' -> "ye";
                case 'ж' -> "zh"; case 'з' -> "z"; case 'и' -> "y"; case 'і' -> "i";
                case 'ї' -> "yi"; case 'й' -> "y"; case 'к' -> "k"; case 'л' -> "l";
                case 'м' -> "m"; case 'н' -> "n"; case 'о' -> "o"; case 'п' -> "p";
                case 'р' -> "r"; case 'с' -> "s"; case 'т' -> "t"; case 'у' -> "u";
                case 'ф' -> "f"; case 'х' -> "kh"; case 'ц' -> "ts"; case 'ч' -> "ch";
                case 'ш' -> "sh"; case 'щ' -> "shch"; case 'ю' -> "yu"; case 'я' -> "ya";
                case 'ь', '\'' -> "";
                default -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ? String.valueOf(c) : "";
            };
            if (!rep.isEmpty() && Character.isUpperCase(c)) {
                rep = Character.toUpperCase(rep.charAt(0)) + rep.substring(1);
            }
            out.append(rep);
        }
        return out.isEmpty() ? "Citizen" : out.toString();
    }

    public String formatFullDisplayName(int firstId, int dynastyId) {
        return getFirstName(firstId) + " з роду " + getDynasty(dynastyId);
    }
}
