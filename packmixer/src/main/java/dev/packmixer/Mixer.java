package dev.packmixer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;

/** Собирает из нескольких ресурспаков один. Не зависит от классов игры. */
public final class Mixer {
    public static final String OUTPUT = "packmixer_result";

    public enum Category {
        SWORDS("Swords", "textures/item/\\w+_sword.*|(items|models/item)/\\w+_sword.*"),
        ARMOR("Armor", "textures/item/\\w+_(helmet|chestplate|leggings|boots).*|(items|models/item)/\\w+_(helmet|chestplate|leggings|boots).*|textures/entity/equipment/.*|equipment/.*|textures/models/armor/.*"),
        MACE("Mace", "(textures/item|items|models/item)/mace[._].*"),
        TOTEM("Totem", "(textures/item|items|models/item)/totem_of_undying.*"),
        APPLES("Apples", "(textures/item|items|models/item)/(enchanted_)?golden_apple.*"),
        ITEMS("Other Items", "(textures/item|items|models/item)/.*"),
        GLINT("Enchant Glint", "textures/misc/enchanted_glint.*"),
        FIRE("Fire", "textures/block/(soul_)?fire_.*"),
        GUI("GUI", "textures/gui/.*"),
        FONTS("Fonts", "font/.*|textures/font/.*"),
        PARTICLES("Particles", "particles/.*|textures/particle/.*"),
        SKY("Sun, Moon, Clouds", "textures/environment/.*");

        public final String title;
        private final Pattern pattern;

        Category(String title, String regex) {
            this.title = title;
            this.pattern = Pattern.compile(regex);
        }

        /** Путь вида assets/<namespace>/... Первая подходящая категория забирает файл. */
        public static Category of(String path) {
            String[] p = path.split("/", 3);
            if (p.length < 3 || !p[0].equals("assets")) return null;
            for (Category c : values()) if (c.pattern.matcher(p[2]).matches()) return c;
            return null;
        }
    }

    private static final Pattern ITEM = Pattern.compile("assets/minecraft/(?:items|models/item|textures/item)/([a-z0-9_]+)\\.(?:json|png)");
    private static final Pattern STRING = Pattern.compile("\"([a-z0-9_.\\-]+:)?([a-z0-9_./\\-]+)\"");

    /** Открытый пак: папка или zip. */
    public static final class Pack implements AutoCloseable {
        public final String name;
        private final FileSystem zip;
        public final Map<String, Path> files = new TreeMap<>();

        public Pack(Path source) throws IOException {
            name = source.getFileName().toString();
            zip = Files.isDirectory(source) ? null : FileSystems.newFileSystem(source);
            Path root = zip == null ? source : zip.getPath("/");
            Path assets = root.resolve("assets");
            if (!Files.isDirectory(assets)) return;
            try (Stream<Path> walk = Files.walk(assets)) {
                walk.filter(Files::isRegularFile).forEach(f ->
                    files.put(root.relativize(f).toString().replace('\\', '/'), f));
            }
        }

        public Set<String> items() {
            Set<String> out = new TreeSet<>();
            for (String f : files.keySet()) {
                Matcher m = ITEM.matcher(f);
                if (m.matches()) out.add(m.group(1));
            }
            return out;
        }

        @Override public void close() throws IOException {
            if (zip != null) zip.close();
        }
    }

    public static List<Path> findPacks(Path dir) throws IOException {
        try (Stream<Path> list = Files.list(dir)) {
            return list.filter(p -> !p.getFileName().toString().equals(OUTPUT))
                .filter(p -> p.toString().toLowerCase(Locale.ROOT).endsWith(".zip")
                    || Files.exists(p.resolve("pack.mcmeta")))
                .sorted().toList();
        }
    }

    /** Ключи выбора: "cat.SWORDS" или "item.diamond_sword", значение: имя пака. */
    public static int build(Path packsDir, Properties choices) throws IOException {
        Map<String, Pack> packs = new LinkedHashMap<>();
        try {
            for (Path p : findPacks(packsDir)) {
                try {
                    Pack pack = new Pack(p);
                    packs.put(pack.name, pack);
                } catch (Exception e) {
                    System.err.println("[packmixer] пропущен пак " + p + ": " + e);
                }
            }
            Map<String, Path> result = new TreeMap<>();
            for (Category c : Category.values()) {
                Pack pack = packs.get(choices.getProperty("cat." + c.name(), ""));
                if (pack == null) continue;
                for (String f : pack.files.keySet()) if (Category.of(f) == c) add(pack, f, result);
            }
            // выбор отдельного предмета важнее выбора категории
            for (String key : choices.stringPropertyNames()) {
                if (!key.startsWith("item.")) continue;
                Pack pack = packs.get(choices.getProperty(key));
                if (pack == null) continue;
                String id = key.substring(5);
                List<String> own = List.of("assets/minecraft/items/" + id + ".json",
                    "assets/minecraft/models/item/" + id + ".json",
                    "assets/minecraft/textures/item/" + id + ".png",
                    "assets/minecraft/textures/item/" + id + ".png.mcmeta");
                own.forEach(result::remove);
                for (String f : own) if (pack.files.containsKey(f)) add(pack, f, result);
            }
            write(packsDir.resolve(OUTPUT), result);
            return result.size();
        } finally {
            for (Pack p : packs.values()) p.close();
        }
    }

    /** Добавляет файл и всё, на что он ссылается внутри того же пака. */
    private static void add(Pack pack, String file, Map<String, Path> result) throws IOException {
        Path source = pack.files.get(file);
        if (source == null || source.equals(result.put(file, source))) return;
        if (file.endsWith(".png")) add(pack, file + ".mcmeta", result);
        if (!file.endsWith(".json")) return;
        Matcher m = STRING.matcher(new String(Files.readAllBytes(source), StandardCharsets.UTF_8));
        while (m.find()) {
            String ns = m.group(1) == null ? "minecraft" : m.group(1).substring(0, m.group(1).length() - 1);
            String base = "assets/" + ns + "/", ref = m.group(2);
            add(pack, base + "models/" + ref + ".json", result);
            add(pack, base + "textures/" + ref + ".png", result);
            add(pack, base + "textures/" + ref, result);
            add(pack, base + "font/" + ref, result);
        }
    }

    private static void write(Path out, Map<String, Path> files) throws IOException {
        if (Files.exists(out)) {
            try (Stream<Path> walk = Files.walk(out)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
        Files.createDirectories(out);
        Files.writeString(out.resolve("pack.mcmeta"),
            "{\"pack\":{\"pack_format\":46,\"description\":\"Pack Mixer\"}}");
        Path root = out.toAbsolutePath().normalize();
        for (Map.Entry<String, Path> e : files.entrySet()) {
            Path target = root.resolve(e.getKey()).normalize();
            if (!target.startsWith(root)) continue;
            Files.createDirectories(target.getParent());
            Files.copy(e.getValue(), target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
