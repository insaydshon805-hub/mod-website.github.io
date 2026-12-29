package dev.packmixer;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.resource.ResourcePackManager;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

public class MixerScreen extends Screen {
    private static final int BG = 0x60505058, PANEL = 0x28FFFFFF, HOVER = 0x50FFFFFF,
        ACCENT = 0xFFF29A38, WHITE = 0xFFFFFFFF, GRAY = 0xFFC0C0C0;
    private static final int SIDE = 108, INFO = 108, MAX_CARD_W = 76, COLUMNS = 3, CARD_H = 62, GAP = 6;

    private record Preview(Identifier id, int width, int height) {}
    /** value: имя пака или id предмета; пустое = стандарт. */
    private record Card(String label, String value) {}

    private final Properties choices = new Properties();
    private final Map<String, Mixer.Pack> packs = new LinkedHashMap<>();
    private final Map<Mixer.Category, List<String>> byCategory = new EnumMap<>(Mixer.Category.class);
    private final Map<String, List<String>> byItem = new TreeMap<>();
    private final Map<String, Preview> previews = new HashMap<>();
    private Mixer.Category selected = Mixer.Category.SWORDS; // null = отдельные предметы
    private String lastItem;
    private int scroll, textureCount;
    private boolean loaded;
    private String error = "";

    public MixerScreen() {
        super(Text.literal("Pack Mixer"));
    }

    private Path config() {
        return client.runDirectory.toPath().resolve("config/packmixer.properties");
    }

    @Override
    protected void init() {
        release();
        if (!loaded && Files.exists(config())) {
            try (Reader r = Files.newBufferedReader(config())) {
                choices.load(r);
            } catch (IOException e) {
                error = e.toString();
            }
        }
        loaded = true; // при изменении размера окна не теряем выбор
        try {
            for (Path path : Mixer.findPacks(client.getResourcePackDir())) {
                try {
                    Mixer.Pack pack = new Mixer.Pack(path);
                    packs.put(pack.name, pack);
                    pack.files.keySet().stream().map(Mixer.Category::of).filter(Objects::nonNull).distinct()
                        .forEach(c -> byCategory.computeIfAbsent(c, k -> new ArrayList<>()).add(pack.name));
                    pack.items().forEach(i -> byItem.computeIfAbsent(i, k -> new ArrayList<>()).add(pack.name));
                } catch (Exception e) {
                    error = "Cannot read: " + path.getFileName();
                }
            }
        } catch (IOException e) {
            error = e.toString();
        }
    }

    private void release() {
        previews.values().forEach(p -> {
            if (p != null) client.getTextureManager().destroyTexture(p.id());
        });
        previews.clear();
        packs.values().forEach(p -> {
            try {
                p.close();
            } catch (IOException ignored) {
            }
        });
        packs.clear();
        byCategory.clear();
        byItem.clear();
    }

    @Override
    public void removed() {
        release();
    }

    /** Картинка для карточки: текстура из категории или предмета, иначе null. */
    private Preview preview(String packName, Mixer.Category category, String item) {
        Mixer.Pack pack = packs.get(packName);
        if (pack == null) return null;
        String key = packName + "|" + category + "|" + item;
        if (previews.containsKey(key)) return previews.get(key);
        Path file = item != null ? pack.files.get("assets/minecraft/textures/item/" + item + ".png")
            : pack.files.entrySet().stream()
                .filter(e -> e.getKey().endsWith(".png") && Mixer.Category.of(e.getKey()) == category)
                // сначала алмазные и незеритовые предметы
                .sorted(Comparator.comparingInt((Map.Entry<String, Path> e) ->
                    e.getKey().contains("diamond") || e.getKey().contains("netherite") ? 0 : 1))
                .map(Map.Entry::getValue).findFirst().orElse(null);
        Preview result = null;
        if (file != null) {
            try (InputStream in = Files.newInputStream(file)) {
                NativeImage image = NativeImage.read(in);
                Identifier id = Identifier.of("packmixer", "preview/" + textureCount++);
                client.getTextureManager().registerTexture(id, new NativeImageBackedTexture(image));
                result = new Preview(id, image.getWidth(), image.getHeight());
            } catch (IOException e) {
                System.err.println("[packmixer] нет превью " + file + ": " + e);
            }
        }
        previews.put(key, result);
        return result;
    }

    private void drawPreview(DrawContext ctx, Preview p, int x, int y, int size) {
        if (p == null) {
            ctx.drawCenteredTextWithShadow(textRenderer, "vanilla", x + size / 2, y + size / 2 - 4, GRAY);
            return;
        }
        // у анимированных текстур берём только первый кадр
        int side = Math.min(p.width(), p.height());
        ctx.drawTexture(RenderLayer::getGuiTextured, p.id(), x, y, 0, 0, size, size,
            side, side, p.width(), p.height());
    }

    private static void rounded(DrawContext ctx, int x1, int y1, int x2, int y2, int color) {
        ctx.fill(x1 + 2, y1, x2 - 2, y2, color);
        ctx.fill(x1, y1 + 2, x1 + 2, y2 - 2, color);
        ctx.fill(x2 - 2, y1 + 2, x2, y2 - 2, color);
    }

    private static boolean inside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private int cardWidth() {
        return Math.min(MAX_CARD_W, (width - SIDE - INFO - 24 - COLUMNS * GAP) / COLUMNS);
    }

    private int panelWidth() {
        return SIDE + INFO + 24 + COLUMNS * (cardWidth() + GAP);
    }

    /** Левый край окна: оно стоит по центру экрана. */
    private int left() {
        return (width - panelWidth()) / 2;
    }

    private int visibleRows() {
        return Math.max(1, (height - 40) / (CARD_H + GAP));
    }

    private int sideStep() {
        return Math.min(18, (height - 40) / (Mixer.Category.values().length + 1));
    }

    private String shorten(String s, int max) {
        return textRenderer.getWidth(s) <= max ? s : textRenderer.trimToWidth(s, max - 8) + "…";
    }

    private List<Card> cards() {
        List<Card> list = new ArrayList<>();
        if (selected == null) {
            byItem.keySet().forEach(i -> list.add(new Card(i, i)));
        } else {
            list.add(new Card("Default", ""));
            byCategory.getOrDefault(selected, List.of()).forEach(p -> list.add(new Card(p, p)));
        }
        return list;
    }

    /** Только размытие, без затемнения: мир виден сквозь меню. */
    @Override
    public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
        if (client.world == null) renderPanoramaBackground(ctx, delta);
        applyBlur();
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        int left = left(), right = left + panelWidth(), cardW = cardWidth();
        rounded(ctx, left + 6, 6, right - 6, height - 6, BG);
        ctx.drawTextWithShadow(textRenderer, "Pack Mixer", left + 14, 14, ACCENT);
        ctx.drawTextWithShadow(textRenderer, selected == null ? "Per Item" : selected.title,
            left + SIDE + 14, 14, WHITE);

        Mixer.Category[] cats = Mixer.Category.values();
        int step = sideStep();
        for (int i = 0; i <= cats.length; i++) {
            Mixer.Category c = i < cats.length ? cats[i] : null;
            int y = 30 + i * step;
            if (c == selected) rounded(ctx, left + 10, y, left + SIDE, y + step - 1, ACCENT);
            else if (inside(mouseX, mouseY, left + 10, y, SIDE - 10, step)) rounded(ctx, left + 10, y, left + SIDE, y + step - 1, HOVER);
            ctx.drawTextWithShadow(textRenderer, shorten(c == null ? "Per Item" : c.title, SIDE - 18),
                left + 14, y + (step - 8) / 2, WHITE);
        }

        List<Card> cards = cards();
        int cols = COLUMNS;
        for (int n = 0; n < cols * visibleRows() && n + scroll * cols < cards.size(); n++) {
            Card card = cards.get(n + scroll * cols);
            int x = left + SIDE + 10 + n % cols * (cardW + GAP);
            int y = 30 + n / cols * (CARD_H + GAP);
            String chosen = selected == null ? choices.getProperty("item." + card.value())
                : choices.getProperty("cat." + selected.name(), "");
            boolean active = selected == null ? chosen != null : chosen.equals(card.value());
            if (active) rounded(ctx, x - 1, y - 1, x + cardW + 1, y + CARD_H + 1, ACCENT);
            rounded(ctx, x, y, x + cardW, y + CARD_H,
                inside(mouseX, mouseY, x, y, cardW, CARD_H) ? HOVER : PANEL);
            Preview p = selected == null
                ? preview(chosen != null ? chosen : byItem.get(card.value()).get(0), null, card.value())
                : preview(card.value(), selected, null);
            drawPreview(ctx, p, x + (cardW - 40) / 2, y + 6, 40);
            ctx.drawCenteredTextWithShadow(textRenderer, shorten(card.label(), cardW - 6),
                x + cardW / 2, y + CARD_H - 11, WHITE);
        }

        int ix = right - INFO - 6, center = ix + INFO / 2 - 2;
        rounded(ctx, ix, 30, right - 12, height - 38, PANEL);
        ctx.drawTextWithShadow(textRenderer, "Selected", ix + 6, 36, GRAY);
        String pack = selected != null ? choices.getProperty("cat." + selected.name(), "")
            : lastItem == null ? "" : choices.getProperty("item." + lastItem, "");
        if (selected != null || lastItem != null) {
            drawPreview(ctx, preview(pack, selected, selected == null ? lastItem : null), center - 32, 52, 64);
            ctx.drawCenteredTextWithShadow(textRenderer,
                shorten(pack.isEmpty() ? "Default" : pack, INFO - 14), center, 124, WHITE);
        }

        rounded(ctx, ix, height - 32, right - 12, height - 12, ACCENT);
        ctx.drawCenteredTextWithShadow(textRenderer, "Done", center, height - 26, WHITE);
        ctx.drawTextWithShadow(textRenderer, shorten(error, panelWidth() - SIDE - INFO - 30),
            left + SIDE + 10, height - 18, 0xFFFF6666);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (inside(mx, my, left() + panelWidth() - INFO - 6, height - 32, INFO - 6, 20)) {
            apply();
            return true;
        }
        Mixer.Category[] cats = Mixer.Category.values();
        for (int i = 0; i <= cats.length; i++) {
            if (inside(mx, my, left() + 10, 30 + i * sideStep(), SIDE - 10, sideStep())) {
                selected = i < cats.length ? cats[i] : null;
                scroll = 0;
                return true;
            }
        }
        List<Card> cards = cards();
        int cols = COLUMNS;
        for (int n = 0; n < cols * visibleRows() && n + scroll * cols < cards.size(); n++) {
            if (!inside(mx, my, left() + SIDE + 10 + n % cols * (cardWidth() + GAP), 30 + n / cols * (CARD_H + GAP),
                    cardWidth(), CARD_H)) continue;
            String value = cards.get(n + scroll * cols).value();
            if (selected == null) cycle(value);
            else choices.setProperty("cat." + selected.name(), value);
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    private void cycle(String item) {
        List<String> names = byItem.get(item);
        int next = names.indexOf(choices.getProperty("item." + item)) + 1;
        if (next < names.size()) choices.setProperty("item." + item, names.get(next));
        else choices.remove("item." + item);
        lastItem = item;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double horizontal, double vertical) {
        int max = Math.max(0, (cards().size() + COLUMNS - 1) / COLUMNS - visibleRows());
        scroll = Math.max(0, Math.min(max, scroll - (int) Math.signum(vertical)));
        return true;
    }

    private void apply() {
        try {
            Files.createDirectories(config().getParent());
            try (Writer w = Files.newBufferedWriter(config())) {
                choices.store(w, "Pack Mixer");
            }
            ResourcePackManager manager = client.getResourcePackManager();
            Mixer.build(client.getResourcePackDir(), choices);
            manager.scanPacks();
            String id = "file/" + Mixer.OUTPUT;
            List<String> enabled = new ArrayList<>(manager.getEnabledIds());
            enabled.remove(id);
            enabled.add(id); // последний = самый высокий приоритет
            manager.setEnabledProfiles(enabled);
            client.options.resourcePacks.remove(id);
            client.options.resourcePacks.add(id);
            client.options.write();
            client.setScreen(null);
            client.reloadResources();
        } catch (Exception e) {
            error = "Error: " + e.getMessage();
            e.printStackTrace();
        }
    }
}
