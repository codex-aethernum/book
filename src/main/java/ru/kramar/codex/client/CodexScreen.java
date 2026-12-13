package ru.kramar.codex.client;

import net.minecraft.ChatFormatting;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import ru.kramar.codex.book.Book;
import ru.kramar.codex.book.Chapter;
import ru.kramar.codex.book.Quest;
import ru.kramar.codex.book.Reward;
import ru.kramar.codex.book.Section;
import ru.kramar.codex.book.Task;
import ru.kramar.codex.compat.Jei;
import ru.kramar.codex.progress.Rules;
import ru.kramar.codex.progress.Tracker;
import net.minecraft.core.registries.BuiltInRegistries;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Оглавление, карта и чтение используют одну область, не перекрывая друг друга. */
public final class CodexScreen extends Screen {

    private static final Map<String, float[]> VIEWS = new HashMap<>();

    private static final int SIDE_W = 184;
    private int topHeight = 76;
    private int listContentHeight;
    private String tooltipKey = "";
    private int tooltipScroll, tooltipMaxScroll;
    private boolean scrollDragging;
    private boolean sidebarVisible = true;
    private boolean overview;
    private Button mapsButton, fitButton, overviewButton, nextButton, coverButton, backButton, closeButton, previousPage, nextPage, zoomIn, zoomOut;
    private final List<Quest> searchMatches = new ArrayList<>();
    private int matchIndex = -1;
    private int sideWidth() { return 0; }
    private boolean detailVisible() { return selected != null || overview; }
    private int detailWidth() { return Math.min(760, width0); }
    private int graphWidth() { return width0; }
    private int graphHeight() { return BookLayout.graphHeight(height0 - topHeight, legendHeight(graphWidth())); }
    private int detailX() { return left + (width0 - detailWidth()) / 2; }
    private void clearSelection() { selected = null; overview = false; detailScroll = 0; hits.clear(); hoverHits.clear(); tooltipKey = ""; }
    private Button control(String key, Runnable action) {
        return addRenderableWidget(Draw.button(Component.translatable(key), b -> action.run(), 0, 0, 40, 28));
    }

    private final List<Row> rows = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private Chapter chapter;
    private Quest selected;

    private EditBox search;
    private String filter = "";

    private int listScroll;
    private int listMaxScroll;
    private int detailScroll;
    private int detailMaxScroll;

    private final GraphViewport view = new GraphViewport();
    private boolean dragging;

    private int left;
    private int top;
    private int width0;
    private int height0;

    private final String requestedMap;
    private final String readingContext = ReadingPlace.context();

    public CodexScreen() { this(null); }

    public CodexScreen(String requestedMap) {
        super(Component.translatable("codex.title"));
        this.requestedMap = requestedMap;
    }

    private Book book() {
        return Tracker.book();
    }

    @Override
    protected void init() {
        left = 6;
        top = 6;
        width0 = this.width - 12;
        height0 = this.height - 12;


        search = new EditBox(this.font, left + 10, top + 9, SIDE_W - 20, 16, Component.translatable("codex.ui.search"));
        search.setHint(Component.translatable("codex.ui.search").withColor(Theme.TEXT_FAINT));
        search.setBordered(false);
        search.setTextColor(Theme.TEXT);
        search.setMaxLength(64);
        search.setValue(filter);
        search.setResponder(v -> {
            filter = v.toLowerCase(Locale.ROOT);
            listScroll = 0;
            rebuildRows();
        });
        addRenderableWidget(search);
        mapsButton = control("codex.ui.contents", () -> { sidebarVisible = true; hits.clear(); hoverHits.clear(); });
        fitButton = control("codex.ui.fit", () -> { clearSelection(); fitView(); });
        overviewButton = control("codex.ui.overview", () -> { clearSelection(); overview = true; });
        nextButton = control("codex.ui.next_match", this::nextMatch);
        coverButton = control("codex.ui.cover", () -> { remember(); this.minecraft.setScreen(new CodexWelcomeScreen()); });
        backButton = control("codex.ui.back", this::back);
        closeButton = control("codex.ui.close", this::onClose);
        previousPage = control("codex.ui.previous_page", () -> turnPage(-1));
        nextPage = control("codex.ui.next_page", () -> turnPage(1));
        zoomIn = control("codex.ui.zoom_in", () -> zoom(1));
        zoomOut = control("codex.ui.zoom_out", () -> zoom(-1));

        rebuildRows();

        if (chapter == null) {
            var place = ReadingPlace.current();
            String wanted = requestedMap != null ? requestedMap : place == null ? null : place.map;
            Chapter want = wanted == null ? null : book().map(wanted);
            if (want == null && !book().maps().isEmpty()) want = book().maps().get(0);
            if (want != null) openChapter(want);
            if (requestedMap == null) {
                var saved = ReadingPlace.current();
                if (saved != null) {
                    Chapter old = book().map(saved.map);
                    if (old != null) openChapter(old);
                    Quest page = book().quest(saved.page);
                    if (page != null && chapter != null && chapter.quests.contains(page)) selected = page;
                    detailScroll = Math.max(0, saved.scroll);
                    sidebarVisible = saved.contents;
                }
            } else sidebarVisible = false;
        }
    }

    // ------------------------------------------------------------------ данные

    private record Row(Section section, Chapter chapter) {
        boolean isHeader() {
            return chapter == null;
        }
    }

    /** Строка цели или предмет награды на панели описания: по ним показывается подсказка, как это получить. */
    private record HoverHit(int x, int y, int w, int h, ItemStack stack, Task task) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private final List<HoverHit> hoverHits = new ArrayList<>();

    /** Кликабельная область на панели описания. */
    private record Hit(int x, int y, int w, int h, Runnable left, Runnable right) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private void rebuildRows() {
        rows.clear();
        searchMatches.clear();
        matchIndex = -1;
        if (!filter.isEmpty()) for (Chapter map : book().maps()) for (Quest q : map.quests)
            if (matchesQuest(q)) searchMatches.add(q);
        for (Section s : book().sections()) {
            List<Chapter> in = new ArrayList<>();
            for (Chapter c : book().maps()) {
                if (!c.sectionId.equals(s.id)) continue;
                if (!matches(c)) continue;
                in.add(c);
            }
            if (in.isEmpty()) continue;
            if (in.size() > 1 || !in.get(0).title.equals(s.title)) rows.add(new Row(s, null));
            for (Chapter c : in) rows.add(new Row(s, c));
        }
        measureRows();
        listScroll = Math.min(listScroll, listMaxScroll);
    }

    private boolean matchesQuest(Quest q) {
        if (filter.isEmpty()) return false;
        if (tr(q.title).toLowerCase(Locale.ROOT).contains(filter)) return true;
        for (Task t : q.tasks) if (t.id.toLowerCase(Locale.ROOT).contains(filter)) return true;
        return false;
    }

    private void nextMatch() {
        if (searchMatches.isEmpty()) return;
        matchIndex = (matchIndex + 1) % searchMatches.size();
        jumpTo(searchMatches.get(matchIndex));
    }

    private void jumpTo(Quest q) {
        Chapter source = book().chapter(q.chapterId);
        if (source == null) return;
        Chapter target = book().map(source.mapId);
        if (target == null) return;
        if (chapter != target) openChapter(target);
        selected = q;
        overview = false;
        detailScroll = 0;
        hits.clear();
        sidebarVisible = false;
    }

    private Quest dependency(Quest q, String dep) {
        return book().quest(dep.contains("/") ? dep : q.chapterId + "/" + dep);
    }

    private boolean matches(Chapter c) {
        if (filter.isEmpty()) return true;
        if (tr(c.title).toLowerCase(Locale.ROOT).contains(filter)) return true;
        if (tr(c.subtitle).toLowerCase(Locale.ROOT).contains(filter)) return true;
        for (Quest q : c.quests) {
            if (matchesQuest(q)) return true;
        }
        return false;
    }

    private void openChapter(Chapter c) {
        if (chapter != null) VIEWS.put(chapter.id, new float[]{view.panX, view.panY, view.zoom});
        chapter = c;
        clearSelection();
        float[] v = VIEWS.get(c.id);
        if (v != null) {
            view.panX = v[0];
            view.panY = v[1];
            view.zoom = v[2];
        } else {
            fitView();
        }
    }

    private void fitView() {
        if (chapter == null || chapter.quests.isEmpty()) { view.panX = 0; view.panY = 0; return; }
        int minX = chapter.quests.stream().mapToInt(q -> q.x).min().orElse(0);
        int maxX = chapter.quests.stream().mapToInt(q -> q.x).max().orElse(0);
        int minY = chapter.quests.stream().mapToInt(q -> q.y).min().orElse(0);
        int maxY = chapter.quests.stream().mapToInt(q -> q.y).max().orElse(0);
        view.fit(minX, minY, maxX, maxY, Theme.GRID, graphWidth(), graphHeight());
    }

    // -------------------------------------------------------------- отрисовка

    /** Общая иллюстрация рисуется первой; стандартное размытие книге не требуется. */
    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // вызывается только явно из render()
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        Draw.artwork(g, width, height);
        Draw.frame(g, left, top, width0, height0, Theme.BORDER_LIGHT);

        hits.clear();
        hoverHits.clear();
        layoutControls();
        renderHeader(g, left, top, width0);
        int graphY = top + topHeight;
        int graphH = Math.max(1, height0 - topHeight);
        if (sidebarVisible) renderSidebar(g, mouseX, mouseY);
        else if (detailVisible()) {
            if (selected != null) renderDetail(g, detailX(), graphY, detailWidth(), graphH, mouseX, mouseY);
            else renderOverview(g, detailX(), graphY, detailWidth(), graphH);
        } else renderGraph(g, left, graphY, graphWidth(), graphH);
        for (Renderable r : this.renderables) r.render(g, mouseX, mouseY, partial);
        if (!sidebarVisible && !detailVisible()) renderHoverTooltip(g, left, graphY, graphWidth(), graphH, mouseX, mouseY);
        if (!sidebarVisible) renderItemTooltip(g, graphY, graphH, mouseX, mouseY);
    }

    private String heading() {
        return sidebarVisible ? tr("codex.ui.contents") : chapter == null ? tr("codex.ui.not_loaded")
                : tr(chapter.title) + (selected == null ? "" : "  ·  " + (chapter.quests.indexOf(selected) + 1) + "/" + chapter.quests.size());
    }

    private void layoutControls() {
        int y = top + 8 + Draw.wrappedHeight(font, heading(), width0 - 20) + 6;
        int x = left + 6;
        boolean map = !sidebarVisible && !detailVisible();
        coverButton.visible = width >= 480 || sidebarVisible;
        mapsButton.visible = !sidebarVisible;
        fitButton.visible = overviewButton.visible = zoomIn.visible = zoomOut.visible = map;
        previousPage.visible = nextPage.visible = !sidebarVisible && selected != null;
        nextButton.visible = sidebarVisible && !filter.isEmpty();
        nextButton.active = !searchMatches.isEmpty();
        if (selected != null && chapter != null) {
            previousPage.active = chapter.quests.indexOf(selected) > 0;
            nextPage.active = chapter.quests.indexOf(selected) + 1 < chapter.quests.size();
        }
        Button[] controls = {backButton, mapsButton, previousPage, nextPage, fitButton, overviewButton, zoomOut, zoomIn, nextButton, coverButton, closeButton};
        for (Button b : controls) {
            b.active = b.visible && b.active;
            if (!b.visible) continue;
            int w = Math.max(44, font.width(b.getMessage()) + (width < 480 ? 16 : 20));
            if (x + w > left + width0 - 6) { x = left + 6; y += 32; }
            b.setPosition(x, y); b.setWidth(w); b.setHeight(28); x += w + 4;
        }
        // Visibility can change as a page or the contents opens.
        for (Button b : new Button[]{mapsButton, fitButton, overviewButton, zoomIn, zoomOut, coverButton}) b.active = b.visible;
        search.visible = search.active = sidebarVisible;
        if (sidebarVisible) {
            y += 34;
            search.setPosition(left + 12, y + 6); search.setWidth(width0 - 36); search.setHeight(18);
            y += 30;
        } else search.setFocused(false);
        topHeight = y + 34 - top;
        if (sidebarVisible) topHeight -= 26;
        measureRows();
    }

    private void turnPage(int direction) {
        if (selected == null || chapter == null) return;
        int next = chapter.quests.indexOf(selected) + direction;
        if (next >= 0 && next < chapter.quests.size()) jumpTo(chapter.quests.get(next));
    }

    private void zoom(int direction) {
        float next = stepZoom(view.zoom, direction);
        view.zoomAt(next, left + width0 / 2d, top + topHeight + graphHeight() / 2d,
                left + width0 / 2f, top + topHeight + graphHeight() / 2f);
    }

    private void back() {
        if (sidebarVisible) { sidebarVisible = false; return; }
        if (detailVisible()) { clearSelection(); return; }
        onClose();
    }

    private void remember() {
        if (chapter != null) ReadingPlace.save(readingContext, chapter.id, selected == null ? "" : selected.globalId(), detailScroll, sidebarVisible);
    }

    /** Подсказка о цели или награде: что это, откуда берётся и как получить. */
    private void renderItemTooltip(GuiGraphics g, int graphY, int graphH, int mouseX, int mouseY) {
        if (!ClientOptions.get().itemTooltips || !detailVisible() || selected == null) return;
        if (mouseX < detailX() || mouseX > detailX() + detailWidth() || mouseY < graphY || mouseY > graphY + graphH) return;
        for (HoverHit hit : hoverHits) {
            if (!hit.contains(mouseX, mouseY)) continue;
            List<Component> lines = hit.task() == null || hit.task().kind == Task.Kind.ITEM
                    ? itemTooltip(hit.stack()) : taskTooltip(hit.task());
            if (!lines.isEmpty()) renderBoundedTooltip(g, lines, mouseX, mouseY);
            return;
        }
    }

    private List<Component> itemTooltip(ItemStack stack) {
        List<Component> lines = new ArrayList<>();
        if (stack.isEmpty()) return lines;
        lines.addAll(getTooltipFromItem(minecraft, stack));
        String mod = modName(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        // JEI и подобные моды уже дописывают название мода в подсказку предмета — не дублируем.
        if (lines.stream().noneMatch(c -> c.getString().equalsIgnoreCase(mod)))
            lines.add(Component.literal(mod).withStyle(ChatFormatting.BLUE, ChatFormatting.ITALIC));
        List<Component> sources = Hints.lines(stack.getItem());
        lines.add(Component.translatable(sources.isEmpty() ? "codex.hint.none" : "codex.hint.obtain").withStyle(ChatFormatting.GOLD));
        lines.addAll(sources);
        lines.add(Component.translatable("codex.ui.jei_hint").withStyle(ChatFormatting.DARK_GRAY));
        return lines;
    }

    /** Достижение: официальные название и описание из самого мода; измерение и биом — их имена; ручная цель — критерий. */
    private List<Component> taskTooltip(Task t) {
        List<Component> lines = new ArrayList<>();
        switch (t.kind) {
            case ADVANCEMENT -> {
                if (!t.note.isEmpty()) lines.add(Component.translatable(t.note).withStyle(ChatFormatting.WHITE));
                lines.add(Component.translatable("codex.hint.advancement").withStyle(ChatFormatting.GOLD));
                AdvancementHolder holder = minecraft.player == null ? null
                        : minecraft.player.connection.getAdvancements().get(t.location());
                List<Component> described = Hints.advancement(t.id);
                if (holder != null && holder.value().display().isPresent()) {
                    var display = holder.value().display().get();
                    described = List.of(display.getTitle(), display.getDescription());
                }
                if (described.isEmpty()) {
                    lines.add(Component.literal(" ▸ " + t.id).withStyle(ChatFormatting.DARK_GRAY));
                } else {
                    lines.add(Component.literal(" ▸ ").append(described.get(0)).withStyle(ChatFormatting.GRAY));
                    if (described.size() > 1) lines.add(Component.literal("   ").append(described.get(1)).withStyle(ChatFormatting.DARK_GRAY));
                }
                lines.add(Component.literal(modName(t.id)).withStyle(ChatFormatting.BLUE, ChatFormatting.ITALIC));
            }
            case BIOME -> {
                ResourceLocation id = t.location();
                lines.add(Component.translatable("codex.hint.biome", id == null ? t.id
                        : Component.translatable("biome." + id.getNamespace() + "." + id.getPath()).getString()).withStyle(ChatFormatting.WHITE));
                if (!t.note.isEmpty()) lines.add(Component.translatable(t.note).withStyle(ChatFormatting.GRAY));
                lines.add(Component.literal(modName(t.id)).withStyle(ChatFormatting.BLUE, ChatFormatting.ITALIC));
            }
            case DIMENSION -> {
                lines.add(Component.translatable("codex.hint.dimension", t.id.substring(t.id.indexOf(':') + 1).replace('_', ' ')).withStyle(ChatFormatting.WHITE));
                if (!t.note.isEmpty()) lines.add(Component.translatable(t.note).withStyle(ChatFormatting.GRAY));
                lines.add(Component.literal(modName(t.id)).withStyle(ChatFormatting.BLUE, ChatFormatting.ITALIC));
            }
            case CHECK -> {
                lines.add(Component.translatable("codex.hint.check").withStyle(ChatFormatting.GOLD));
                if (!t.note.isEmpty()) lines.add(Component.translatable(t.note).withStyle(ChatFormatting.GRAY));
            }
            case PONDER -> lines.add(Component.translatable("codex.hint.ponder").withStyle(ChatFormatting.GRAY));
            default -> { }
        }
        return lines;
    }

    private static String modName(String id) {
        String namespace = id.contains(":") ? id.substring(0, id.indexOf(':')) : "minecraft";
        return ModList.get().getModContainerById(namespace).map(c -> c.getModInfo().getDisplayName()).orElse(namespace);
    }

    private int rowHeight(Row row) {
        return Math.max(row.isHeader() ? 26 : 36,
                Draw.wrappedHeight(font, tr(row.isHeader() ? row.section.title : row.chapter.title), width0 - 104) + 16);
    }

    private void measureRows() {
        listContentHeight = rows.stream().mapToInt(this::rowHeight).sum();
        listMaxScroll = Math.max(0, listContentHeight - (height0 - topHeight - 8));
        listScroll = Math.max(0, Math.min(listScroll, listMaxScroll));
    }

    private void renderSidebar(GuiGraphics g, int mouseX, int mouseY) {
        int x = left, listY = top + topHeight, listH = height0 - topHeight;
        Draw.panel(g, x, listY, width0, listH, Theme.PANEL, Theme.BORDER);
        Draw.frame(g, x + 6, search.getY() - 6, width0 - 12, 30, search.isFocused() ? Theme.TURQUOISE : Theme.BORDER);
        g.enableScissor(x + 2, listY + 1, x + width0 - 10, listY + listH - 1);
        int dy = listY + 4 - listScroll;
        for (Row row : rows) {
            int rh = rowHeight(row);
            if (dy + rh >= listY && dy < listY + listH) {
                if (row.isHeader()) {
                    g.fill(x + 2, dy, x + width0 - 10, dy + rh, Theme.PANEL_ALT);
                    Draw.wrapped(g, font, tr(row.section.title), x + 10, dy + 8, width0 - 104, Theme.TURQUOISE);
                } else {
                    Chapter c = row.chapter;
                    boolean active = chapter != null && chapter.id.equals(c.id);
                    boolean hover = mouseX >= x && mouseX < x + width0 - 10 && mouseY >= dy && mouseY < dy + rh;
                    if (active || hover) g.fill(x + 2, dy, x + width0 - 10, dy + rh, active ? Theme.ROW_ACTIVE : Theme.ROW_HOVER);
                    Draw.item(g, Draw.stack(c.icon), x + 10, dy + 10, 1f);
                    Draw.wrapped(g, font, tr(c.title), x + 34, dy + 10, width0 - 104, active ? Theme.ACCENT : Theme.TEXT);
                    String frac = Tracker.chapterDone(c) + "/" + c.quests.size();
                    g.drawString(font, frac, x + width0 - 20 - font.width(frac), dy + 12, Theme.TEXT_DIM, false);
                }
            }
            dy += rh;
        }
        if (rows.isEmpty()) Draw.wrapped(g, font, tr("codex.ui.no_results"), x + 12, listY + 12, width0 - 24, Theme.TEXT_DIM);
        g.disableScissor();
        scrollbar(g, x + width0 - 9, listY + 2, listH - 4, listScroll, listMaxScroll);
    }

    private void renderHeader(GuiGraphics g, int x, int y, int w) {
        Draw.panel(g, x, y, w, topHeight, Theme.PANEL, Theme.BORDER);
        Draw.wrapped(g, font, heading(), x + 10, y + 8, w - 20, Theme.ACCENT);
    }

    private void renderGraph(GuiGraphics g, int x, int y, int w, int h) {
        int legend = legendHeight(w);
        int contentHeight = BookLayout.graphHeight(h, legend);
        g.fill(x, y, x + w, y + h, Theme.ATLAS);
        Draw.frame(g, x, y, w, h, Theme.BORDER);
        Draw.corners(g, x + 4, y + 4, w - 8, h - 8, Theme.BORDER_LIGHT);
        if (chapter == null) return;

        g.enableScissor(x + 1, y + 1, x + w - 1, y + contentHeight);
        int cx = x + w / 2;
        int cy = y + contentHeight / 2;
        for (int gx = x + 28; gx < x + w; gx += 48)
            for (int gy = y + 28; gy < y + h - legend; gy += 48)
                g.fill(gx, gy, gx + 1, gy + 1, Theme.ATLAS_GRID);

        if (chapter.quests.isEmpty()) {
            int ty = y + 12;
            for (String p : chapter.intro) ty += Draw.wrapped(g, font, tr(p), x + 10, ty, w - 20, Theme.TEXT_DIM) + 6;
            g.disableScissor();
            return;
        }

        for (Quest q : chapter.quests) {
            for (boolean any : new boolean[]{false, true}) for (String dep : any ? q.anyDeps : q.deps) {
                Quest p = dependency(q, dep);
                if (p == null || !chapter.quests.contains(p)) continue;
                int[] a = screenPos(cx, cy, p);
                int[] b = screenPos(cx, cy, q);
                int color = Tracker.completed(p) ? Theme.LINK_DONE : any ? Theme.LINK_ANY : Theme.LINK;
                if (any) Draw.dashedConnector(g, a[0], a[1], b[0], b[1], color);
                else Draw.connector(g, a[0], a[1], b[0], b[1], color, view.zoom >= 1f ? 2 : 1);
            }
        }

        for (Quest q : chapter.quests) {
            int[] p = screenPos(cx, cy, q);
            int size = Math.max(4, (int) (nodeSize(q) * view.zoom));
            int nx = p[0] - size / 2;
            int ny = p[1] - size / 2;
            if (nx > x + w || ny > y + h || nx + size < x || ny + size < y) continue;

            boolean done = Tracker.completed(q);
            boolean open = Tracker.unlocked(q);
            boolean claimable = Tracker.claimable(q);
            int border = done ? Theme.DONE : claimable ? Theme.CLAIM : open ? Theme.READY : Theme.LOCKED;
            int back = done ? Theme.NODE_DONE_BG : open ? Theme.NODE_READY_BG : Theme.NODE_LOCKED_BG;

            g.fill(nx - 2, ny - 2, nx + size + 2, ny + size + 2, 0x8007151F);
            g.fillGradient(nx, ny, nx + size, ny + size, back, Theme.PANEL_DEEP);
            Draw.thickFrame(g, nx, ny, size, size, border, Math.max(1, Math.min(size / 3, q.shape == Quest.Shape.BIG ? 3 : 2)));
            if (Tracker.PROGRESS.pinned.contains(q.globalId())) {
                Draw.thickFrame(g, nx - 2, ny - 2, size + 4, size + 4, Theme.PINNED, 1);
            }
            if (selected == q) Draw.corners(g, nx - 5, ny - 5, size + 10, size + 10, Theme.ACCENT);

            if (matchesQuest(q)) Draw.thickFrame(g, nx - 3, ny - 3, size + 6, size + 6, Theme.SEARCH, 2);
            float iconScale = Math.min(iconScale(q), Math.max(0.05f, (size - 4) / 16f));
            int icon = (int) (16 * iconScale);
            int pad = (size - icon) / 2;
            Draw.item(g, Draw.stack(q.icon), nx + pad, ny + pad, iconScale);
            if (!open) Draw.shade(g, nx + 1, ny + 1, size - 2, size - 2, Theme.NODE_LOCK_VEIL);
            if (q.optional && size >= 16) g.drawString(font, "◇", nx - 4, ny - 5, Theme.TEXT_DIM, false);
            if (done && size >= 14) g.drawString(font, "✔", nx + size - 8, ny + size - 9, Theme.DONE, true);
            else if (claimable && size >= 14) g.drawString(font, "!", nx + size - 6, ny + size - 10, Theme.CLAIM, true);
        }
        g.disableScissor();
        g.fill(x + 1, y + h - legend, x + w - 1, y + h - 1, Theme.PANEL_DEEP);
        Draw.wrapped(g, font, tr("codex.ui.legend"), x + 6, y + h - legend + 3, w - 12, Theme.TEXT_DIM);
    }

    private int legendHeight(int w) {
        return Draw.wrappedHeight(font, tr("codex.ui.legend"), w - 12) + 6;
    }

    private void renderOverview(GuiGraphics g, int x, int y, int w, int h) {
        Draw.panel(g, x, y, w, h, Theme.PANEL, Theme.BORDER);
        if (chapter == null) return;
        g.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
        int dy = y + 8 - detailScroll;
        dy += Draw.wrapped(g, font, tr(chapter.title), x + 8, dy, w - 16, Theme.ACCENT) + 8;
        if (!chapter.sectionId.equals("family"))
            dy += Draw.wrapped(g, font, tr("codex.family.legacy"), x + 8, dy, w - 16, Theme.ACCENT_DIM) + 8;
        dy += Draw.wrapped(g, font, tr("codex.ui.navigation"), x + 8, dy, w - 16, Theme.TEXT_DIM) + 10;
        dy += Draw.wrapped(g, font, tr("codex.ui.inventory_rules"), x + 8, dy, w - 16, Theme.TEXT_DIM) + 12;
        for (Chapter source : book().chapters()) {
            if (!source.mapId.equals(chapter.id)) continue;
            dy += Draw.wrapped(g, font, tr(source.title), x + 8, dy, w - 16, Theme.ACCENT_DIM) + 5;
            for (String paragraph : source.intro)
                dy += Draw.wrapped(g, font, tr(paragraph), x + 8, dy, w - 16, Theme.TEXT) + 6;
            dy += 6;
        }
        detailMaxScroll = Math.max(0, dy + detailScroll - y - h + 12);
        g.disableScissor();
        renderDetailScrollbar(g, x, y, w, h);
    }

    private void renderDetailScrollbar(GuiGraphics g, int x, int y, int w, int h) {
        detailScroll = Math.clamp(detailScroll, 0, detailMaxScroll);
        scrollbar(g, left + width0 - 9, y + 2, h - 4, detailScroll, detailMaxScroll);
    }

    private void scrollbar(GuiGraphics g, int x, int y, int h, int scroll, int max) {
        if (max <= 0) return;
        int thumb = Math.max(20, h * h / (h + max));
        int at = y + (h - thumb) * scroll / max;
        g.fill(x, y, x + 7, y + h, Theme.PANEL_DEEP);
        g.fill(x, at, x + 7, at + thumb, Theme.TURQUOISE);
    }

    private void renderBoundedTooltip(GuiGraphics g, List<Component> lines, int mx, int my) {
        String key = lines.toString();
        if (!key.equals(tooltipKey)) { tooltipKey = key; tooltipScroll = 0; }
        int tw = Math.min(340, width - 32);
        var wrapped = lines.stream().flatMap(c -> font.split(c, tw - 16).stream()).toList();
        int contentHeight = wrapped.size() * (font.lineHeight + 2);
        boolean overflowing = contentHeight + 16 > height - 24;
        int th = Math.min(height - 24, contentHeight + 16);
        int tx = Math.clamp(mx + 12, 8, width - tw - 8);
        int ty = Math.clamp(my - th / 2, 8, height - th - 8);
        tooltipMaxScroll = Math.max(0, contentHeight - (th - (overflowing ? 26 : 16)));
        tooltipScroll = Math.clamp(tooltipScroll, 0, tooltipMaxScroll);
        g.pose().pushPose(); g.pose().translate(0, 0, 500);
        Draw.panel(g, tx, ty, tw, th, Theme.PANEL_DEEP, Theme.TURQUOISE);
        g.enableScissor(tx + 4, ty + 4, tx + tw - 4, ty + th - (tooltipMaxScroll > 0 ? 18 : 4));
        int y = ty + 8 - tooltipScroll;
        for (var line : wrapped) { g.drawString(font, line, tx + 8, y, Theme.TEXT, false); y += font.lineHeight + 2; }
        g.disableScissor();
        if (tooltipMaxScroll > 0) g.drawString(font, Component.translatable("codex.ui.tooltip_scroll"), tx + 8, ty + th - 12, Theme.TEXT_DIM, false);
        g.pose().popPose();
    }

    private void renderHoverTooltip(GuiGraphics g, int x, int y, int w, int h, int mouseX, int mouseY) {
        if (chapter == null || detailVisible() && mouseX >= detailX()) return;
        if (mouseX < x || mouseX > x + w || mouseY < y || mouseY > y + h) return;
        Quest q = questAt(x, y, w, h, mouseX, mouseY);
        if (q == null) return;
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable(q.title).withStyle(
                Tracker.completed(q) ? ChatFormatting.GREEN
                        : Tracker.claimable(q) ? ChatFormatting.AQUA
                        : Tracker.unlocked(q) ? ChatFormatting.GOLD : ChatFormatting.GRAY));
        for (Task t : q.tasks) {
            lines.add(Component.literal(" • " + taskLabel(q, t))
                    .withStyle(Tracker.taskDone(q, t) ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        }
        if (Tracker.claimable(q)) lines.add(Component.translatable("codex.ui.tip.claim").withStyle(ChatFormatting.AQUA));
        if (q.optional) lines.add(Component.translatable("codex.ui.optional").withStyle(ChatFormatting.GRAY));
        if (!Tracker.unlocked(q)) {
            lines.add(Component.translatable("codex.ui.tip.locked").withStyle(ChatFormatting.GRAY));
            for (String dep : q.deps) {
                Quest required = dependency(q, dep);
                if (required != null && !Tracker.completed(required) && Rules.enforced(Tracker.book(), Tracker.PROGRESS, q, dep))
                    lines.add(Component.literal(" • " + tr(required.title)).withStyle(ChatFormatting.RED));
            }
            List<String> alternatives = q.anyDeps.stream().filter(dep -> Rules.enforced(Tracker.book(), Tracker.PROGRESS, q, dep)).toList();
            if (!alternatives.isEmpty() && alternatives.stream().map(dep -> dependency(q, dep)).noneMatch(p -> p != null && Tracker.completed(p))) {
                lines.add(Component.translatable("codex.ui.requires_any").withStyle(ChatFormatting.GOLD));
                for (String dep : alternatives) {
                    Quest required = dependency(q, dep);
                    if (required != null) lines.add(Component.literal(" • " + tr(required.title)).withStyle(ChatFormatting.RED));
                }
            }
        }
        renderBoundedTooltip(g, lines, mouseX, mouseY);
    }

    private void renderDetail(GuiGraphics g, int x, int y, int w, int h, int mouseX, int mouseY) {
        Quest q = selected;
        hits.clear();
        detailScroll = Math.min(detailScroll, detailMaxScroll > 0 ? detailMaxScroll : detailScroll);
        Draw.panel(g, x, y, w, h, Theme.PANEL, Theme.BORDER);
        g.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);

        int inner = w - 16;
        int dy = y + 8 - detailScroll;

        Draw.item(g, Draw.stack(q.icon), x + 8, dy, 1f);
        int titleH = Draw.wrapped(g, font, tr(q.title), x + 28, dy + 2, inner - 20, Theme.ACCENT);
        dy += Math.max(18, titleH) + 6;

        boolean done = Tracker.completed(q);
        boolean claimable = Tracker.claimable(q);
        boolean reference = q.tasks.isEmpty() && q.reward.isEmpty();
        String state = tr(done ? (reference ? "codex.ui.read"
                : Tracker.claimed(q) ? "codex.ui.state.done_claimed" : "codex.ui.state.done")
                : claimable ? "codex.ui.state.claimable"
                : Tracker.unlocked(q) ? "codex.ui.state.open" : "codex.ui.state.locked");
        int stateColor = done ? Theme.DONE : claimable ? Theme.CLAIM
                : Tracker.unlocked(q) ? Theme.READY : Theme.TEXT_FAINT;
        dy += Draw.wrapped(g, font, state, x + 8, dy, inner, stateColor) + 3;

        g.fill(x + 8, dy, x + w - 8, dy + 1, Theme.BORDER);
        dy += 6;

        if (q.optional) dy += Draw.wrapped(g, font, tr("codex.ui.optional"), x + 8, dy, inner, Theme.TEXT_DIM) + 5;
        if (!chapter.sectionId.equals("family"))
            dy += Draw.wrapped(g, font, tr("codex.family.legacy"), x + 8, dy, inner, Theme.ACCENT_DIM) + 8;
        dy = renderPrerequisites(g, q, x, dy, inner);
        for (String p : q.text) dy += Draw.wrapped(g, font, tr(p), x + 8, dy, inner, Theme.TEXT) + 9;

        if (!q.recipes.isEmpty()) {
            dy += Draw.wrapped(g, font, tr("codex.family.recipes"), x + 8, dy, inner, Theme.ACCENT_DIM) + 5;
            for (String id : q.recipes) {
                ItemStack stack = Draw.stack(id);
                Draw.item(g, stack, x + 8, dy, 1f);
                int rowHeight = Math.max(28, Draw.wrapped(g, font, stack.getHoverName().getString(),
                        x + 30, dy + 3, inner - 24, Theme.TEXT) + 5);
                hits.add(new Hit(x + 8, dy, inner, rowHeight,
                        () -> Jei.showRecipe(stack), () -> Jei.showUsage(stack)));
                hoverHits.add(new HoverHit(x + 8, dy, inner, rowHeight, stack, null));
                dy += rowHeight;
            }
        }

        if (!q.tasks.isEmpty()) {
            dy += 2;
            g.drawString(font, tr("codex.ui.tasks"), x + 8, dy, Theme.ACCENT_DIM, true);
            dy += 11;
            for (Task t : q.tasks) {
                boolean tdone = Tracker.taskDone(q, t);
                int rowTop = dy;
                int tx = x + 14;
                if (t.kind == Task.Kind.ITEM) {
                    ItemStack stack = Draw.stack(t.id);
                    Draw.item(g, stack, x + 8, dy - 1, 0.7f);
                    tx = x + 22;
                } else if (t.kind == Task.Kind.CHECK) {
                    String key = q.globalId() + "#" + t.progressKey();
                    boolean on = Tracker.PROGRESS.manual.contains(key);
                    g.drawString(font, on ? "[✔]" : "[ ]", x + 8, dy, on ? Theme.DONE : Theme.TEXT_DIM, true);
                    tx = x + 28;
                }
                g.drawString(font, tdone ? "✔" : "✖", x + w - 16, dy, tdone ? Theme.DONE : Theme.TEXT_FAINT, true);
                int used = Draw.wrapped(g, font, taskLabel(q, t), tx, dy, w - (tx - x) - 22,
                        tdone ? Theme.DONE : Theme.TEXT);
                int rowHeight = Math.max(28, used + 8);
                if (t.kind == Task.Kind.ITEM) {
                    ItemStack stack = Draw.stack(t.id);
                    hits.add(new Hit(x + 8, rowTop - 2, inner, rowHeight, () -> Jei.showRecipe(stack), () -> Jei.showUsage(stack)));
                } else if (t.kind == Task.Kind.CHECK) {
                    String key = q.globalId() + "#" + t.progressKey();
                    hits.add(new Hit(x + 8, rowTop - 2, inner, rowHeight, () -> Tracker.toggleFlag(key), null));
                }
                hoverHits.add(new HoverHit(x + 8, rowTop - 2, inner, rowHeight,
                        t.kind == Task.Kind.ITEM ? Draw.stack(t.id) : ItemStack.EMPTY, t));
                dy = rowTop + rowHeight;
            }
        } else {
            dy += 2;
            boolean read = Tracker.PROGRESS.manual.contains(q.globalId());
            String label = tr(read ? "codex.ui.read" : "codex.ui.mark_read");
            g.drawString(font, label, x + 8, dy, read ? Theme.DONE : Theme.TEXT_DIM, true);
            hits.add(new Hit(x + 8, dy - 6, Math.max(font.width(label), 160), 28,
                    () -> Tracker.toggleFlag(q.globalId()), null));
            dy += 30;
        }

        Reward r = q.reward;
        if (!r.isEmpty()) {
            dy += 4;
            g.drawString(font, tr("codex.ui.reward"), x + 8, dy, Theme.ACCENT_DIM, true);
            dy += 11;
            for (Reward.Stack s : r.items) {
                ItemStack stack = Draw.stack(s.id());
                Draw.item(g, stack, x + 8, dy - 1, 0.7f);
                String name = Draw.itemExists(s.id()) ? stack.getHoverName().getString() : s.id();
                int rowHeight = Math.max(28, Draw.wrapped(g, font, name + " ×" + s.count(), x + 22, dy, w - 36, Theme.TEXT) + 8);
                hits.add(new Hit(x + 8, dy - 2, inner, rowHeight, () -> Jei.showRecipe(stack), () -> Jei.showUsage(stack)));
                hoverHits.add(new HoverHit(x + 8, dy - 2, inner, rowHeight, stack, null));
                dy += rowHeight;
            }
            if (r.xp > 0) dy += Draw.wrapped(g, font, I18n.get("codex.ui.xp", r.xp), x + 8, dy, inner, Theme.TEXT) + 3;
            for (String t : r.text) dy += Draw.wrapped(g, font, "• " + tr(t), x + 8, dy, inner, Theme.TEXT_DIM) + 3;
        }

        if (claimable) {
            dy += 6;
            String label = tr(q.consumes() ? "codex.ui.claim_consume" : "codex.ui.claim");
            int bw = w - 16;
            int bh = Math.max(28, Draw.wrappedHeight(font, label, bw - 8) + 12);
            boolean hover = mouseX >= x + 8 && mouseX <= x + 8 + bw && mouseY >= dy && mouseY <= dy + bh;
            g.fill(x + 8, dy, x + 8 + bw, dy + bh, hover ? Theme.CLAIM_BTN_HOVER : Theme.CLAIM_BTN);
            Draw.frame(g, x + 8, dy, bw, bh, Theme.CLAIM);
            List<net.minecraft.util.FormattedCharSequence> ls = font.split(Component.literal(label), bw - 6);
            int ty = dy + (bh - ls.size() * font.lineHeight) / 2 + 1;
            for (var line : ls) {
                g.drawString(font, line, x + 8 + (bw - font.width(line)) / 2, ty, Theme.TEXT, true);
                ty += font.lineHeight;
            }
            hits.add(new Hit(x + 8, dy, bw, bh, () -> Tracker.claim(q), null));
            dy += bh + 4;
            if (!Tracker.serverMode()) {
                dy += Draw.wrapped(g, font, tr("codex.ui.local_notice"),
                        x + 8, dy, inner, Theme.TEXT_FAINT) + 3;
            }
        }

        List<Quest> successors = book().successors(q);
        if (!successors.isEmpty()) {
            dy += Draw.wrapped(g, font, tr("codex.ui.opens_next"), x + 8, dy + 6, inner, Theme.ACCENT_DIM) + 10;
            for (Quest next : successors) dy = questLink(g, next, x + 8, dy, inner);
        }
        if (Jei.available()) {
            dy += 6;
            dy += Draw.wrapped(g, font, tr("codex.ui.jei_hint"),
                    x + 8, dy, inner, Theme.TEXT_FAINT) + 3;
        }

        g.disableScissor();
        detailMaxScroll = Math.max(0, (dy + detailScroll) - (y + h) + 12);
        renderDetailScrollbar(g, x, y, w, h);
    }

    private int renderPrerequisites(GuiGraphics g, Quest q, int x, int dy, int inner) {
        for (boolean any : new boolean[]{false, true}) {
            List<String> deps = any ? q.anyDeps : q.deps;
            if (deps.isEmpty()) continue;
            String heading = Tracker.PROGRESS.order != ru.kramar.codex.progress.Progress.Order.STRICT ? "codex.ui.related_steps"
                    : any ? "codex.ui.requires_any" : "codex.ui.requires_all";
            dy += Draw.wrapped(g, font, tr(heading), x + 8, dy, inner, Theme.ACCENT_DIM) + 4;
            for (String dep : deps) {
                Quest target = dependency(q, dep);
                if (target != null) dy = questLink(g, target, x + 8, dy, inner);
            }
            dy += 5;
        }
        return dy;
    }

    private int questLink(GuiGraphics g, Quest target, int x, int y, int w) {
        int h = Math.max(28, Draw.wrapped(g, font, (Tracker.completed(target) ? "✔ " : "→ ") + tr(target.title),
                x, y, w, Tracker.completed(target) ? Theme.DONE : Theme.PINNED) + 8);
        hits.add(new Hit(x, y, w, h, () -> jumpTo(target), null));
        return y + h + 4;
    }

    private String taskLabel(Quest q, Task t) {
        if (!t.note.isEmpty() && t.kind != Task.Kind.ITEM) return tr(t.note);
        return switch (t.kind) {
            case ITEM -> {
                String name = Draw.itemExists(t.id) ? Draw.stack(t.id).getHoverName().getString() : t.id;
                int have = ru.kramar.codex.progress.Rules.taskProgress(Tracker.PROGRESS, t);
                String base = t.count > 1 ? name + " — " + have + "/" + t.count : name;
                String note = t.note.isEmpty() ? "" : " (" + tr(t.note) + ")";
                yield (t.consume ? I18n.get("codex.ui.task.consume", base) : base) + note;
            }
            case ADVANCEMENT -> I18n.get("codex.ui.task.advancement", advancementTitle(t.id, q));
            case DIMENSION -> I18n.get("codex.ui.task.dimension", dimensionName(t.id));
            case BIOME -> I18n.get("codex.ui.task.biome", biomeName(t.id));
            case CHECK -> tr("codex.ui.task.check");
            case PONDER -> I18n.get("codex.ui.task.ponder",
                    Draw.itemExists(t.id) ? Draw.stack(t.id).getHoverName().getString() : t.id);
        };
    }

    private static String advancementTitle(String id, Quest q) {
        ResourceLocation loc = ResourceLocation.tryParse(id);
        Minecraft mc = Minecraft.getInstance();
        if (loc != null && mc.getConnection() != null) {
            AdvancementHolder h = mc.getConnection().getAdvancements().get(loc);
            if (h != null && h.value().display().isPresent()) {
                return h.value().display().get().getTitle().getString();
            }
        }
        return tr(q.title);
    }

    /** Перевод ключа; отсутствующий ключ показывается как есть. */
    static String tr(String key) {
        return key == null || key.isEmpty() ? "" : I18n.get(key);
    }

    private static String biomeName(String id) {
        ResourceLocation loc = ResourceLocation.tryParse(id);
        if (loc == null) return id;
        String key = "biome." + loc.getNamespace() + "." + loc.getPath();
        return I18n.exists(key) ? I18n.get(key) : dimensionName(id);
    }

    private static String dimensionName(String id) {
        ResourceLocation loc = ResourceLocation.tryParse(id);
        if (loc == null) return id;
        String path = loc.getPath().replace('_', ' ');
        return Character.toUpperCase(path.charAt(0)) + path.substring(1);
    }

    // ------------------------------------------------------------------ ввод

    private float iconScale(Quest q) {
        float s = (q.shape == Quest.Shape.BIG ? 2f : 1f) * view.zoom;
        if (s >= 3f) return 3f;
        if (s >= 2f) return 2f;
        if (s >= 1.5f) return 1.5f;
        if (s >= 1f) return 1f;
        if (s >= 0.75f) return 0.75f;
        return 0.5f;
    }

    private static float stepZoom(float current, int direction) {
        float[] steps = Theme.ZOOM_STEPS;
        if (direction > 0) {
            for (float step : steps) if (step > current + 0.001f) return step;
        } else {
            for (int i = steps.length - 1; i >= 0; i--) if (steps[i] < current - 0.001f) return steps[i];
        }
        return current;
    }

    private int nodeSize(Quest q) {
        return switch (q.shape) {
            case BIG -> Theme.NODE_BIG;
            case LORE -> Theme.NODE_LORE;
            default -> Theme.NODE;
        };
    }

    private int[] screenPos(int cx, int cy, Quest q) {
        return view.position(cx, cy, q.x, q.y, Theme.GRID);
    }

    private Quest questAt(int x, int y, int w, int h, double mx, double my) {
        int contentHeight = BookLayout.graphHeight(h, legendHeight(w));
        if (chapter == null || mx < x + 1 || mx >= x + w - 1 || my < y + 1 || my >= y + contentHeight) return null;
        int cx = x + w / 2;
        int cy = y + contentHeight / 2;
        int[][] centers = new int[chapter.quests.size()][];
        int[] sizes = new int[centers.length];
        for (int i = 0; i < centers.length; i++) {
            Quest q = chapter.quests.get(i);
            centers[i] = screenPos(cx, cy, q);
            sizes[i] = Math.max(18, (int) (nodeSize(q) * view.zoom));
        }
        int nearest = BookLayout.nearest(centers, sizes, mx, my);
        return nearest < 0 ? null : chapter.quests.get(nearest);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;

        int listY = top + topHeight;
        if (my < listY || my >= top + height0) return true;
        if (mx >= left + width0 - 12 && button == 0 && (sidebarVisible || detailVisible())) {
            scrollDragging = true; scrollTo(my); return true;
        }
        if (sidebarVisible) {
            int rowY = listY + 4 - listScroll;
            for (Row row : rows) {
                int rh = rowHeight(row);
                if (my >= rowY && my < rowY + rh && !row.isHeader()) {
                    openChapter(row.chapter); sidebarVisible = false; fitView(); return true;
                }
                rowY += rh;
            }
            return true;
        }

        int graphX = left + sideWidth();
        int graphY = top + topHeight;
        int graphW = graphWidth();
        int graphH = height0 - topHeight;

        if (detailVisible()) {
            for (Hit hit : hits) {
                if (!hit.contains(mx, my)) continue;
                if (button == 1 && hit.right() != null) hit.right().run();
                else if (button == 0 && hit.left() != null) hit.left().run();
                return true;
            }
            return true;
        }

        if (mx >= graphX && mx <= graphX + graphW && my >= graphY && my < graphY + graphHeight()) {
            Quest q = questAt(graphX, graphY, graphW, graphH, mx, my);
            if (q != null) {
                if (button == 1) Tracker.togglePin(q.globalId());
                else {
                    Quest target = selected == q ? null : q;
                    clearSelection();
                    selected = target;
                }
                return true;
            }
            if (button == 0) {
                dragging = true;
                return true;
            }
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (scrollDragging && button == 0) { scrollTo(my); return true; }
        if (dragging && button == 0) {
            view.panX += dx / view.zoom;
            view.panY += dy / view.zoom;
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        dragging = false;
        scrollDragging = false;
        return super.mouseReleased(mx, my, button);
    }

    private void scrollTo(double my) {
        int max = sidebarVisible ? listMaxScroll : detailMaxScroll;
        int value = BookLayout.scrollAt(my, top + topHeight, height0 - topHeight, max);
        if (sidebarVisible) listScroll = value; else detailScroll = value;
        hits.clear(); hoverHits.clear();
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (dy == 0) return false;
        if (mx < left || mx >= left + width0 || my < top + topHeight || my >= top + height0) return super.mouseScrolled(mx, my, dx, dy);
        if (!sidebarVisible && tooltipMaxScroll > 0 && (detailVisible()
                ? hoverHits.stream().anyMatch(hit -> hit.contains(mx, my))
                : questAt(left, top + topHeight, graphWidth(), height0 - topHeight, mx, my) != null)) {
            tooltipScroll = BookLayout.scroll(tooltipScroll, tooltipMaxScroll, dy, 24); return true;
        }
        if (sidebarVisible) { listScroll = BookLayout.scroll(listScroll, listMaxScroll, dy, 32); return true; }
        if (detailVisible()) {
            detailScroll = BookLayout.scroll(detailScroll, detailMaxScroll, dy, 28);
            hits.clear(); hoverHits.clear(); return true;
        }
        if (my >= top + topHeight + graphHeight()) return false;
        float next = stepZoom(view.zoom, dy > 0 ? 1 : -1);
        view.zoomAt(next, mx, my, left + graphWidth() / 2f, top + topHeight + graphHeight() / 2f);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_F3 || key == GLFW.GLFW_KEY_ENTER && search.isFocused()) {
            nextMatch();
            return true;
        }
        if (search != null && search.isFocused() && key != GLFW.GLFW_KEY_ESCAPE) {
            return super.keyPressed(key, scan, mods);
        }
        if (CodexClient.OPEN_KEY.matches(key, scan)) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_HOME) {
            clearSelection();
            fitView();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            back();
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_DOWN || key == GLFW.GLFW_KEY_PAGE_UP) {
            int by = key == GLFW.GLFW_KEY_PAGE_DOWN ? 1 : -1;
            if (sidebarVisible) listScroll = Math.clamp(listScroll + by * (height0 - topHeight - 28), 0, listMaxScroll);
            else if (detailVisible()) detailScroll = Math.clamp(detailScroll + by * (height0 - topHeight - 28), 0, detailMaxScroll);
            hits.clear(); hoverHits.clear(); return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void onClose() {
        if (chapter != null) VIEWS.put(chapter.id, new float[]{view.panX, view.panY, view.zoom});
        remember();
        Tracker.PROGRESS.saveNow();
        super.onClose();
    }

    @Override
    public void removed() {
        remember();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
