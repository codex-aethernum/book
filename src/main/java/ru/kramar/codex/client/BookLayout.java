package ru.kramar.codex.client;

/** Общая геометрия прокрутки в GUI-пикселях, без зависимости от игрового окна. */
public final class BookLayout {
    private BookLayout() { }

    public static int graphHeight(int height, int legendHeight) {
        return Math.max(1, height - legendHeight);
    }

    public static int scroll(int current, int max, double delta, int step) {
        return (int) Math.clamp(Math.round(current - delta * step), 0L, Math.max(0, max));
    }

    public static int scrollAt(double mouseY, int top, int height, int max) {
        return (int) Math.round(Math.clamp((mouseY - top) / Math.max(1, height), 0d, 1d) * Math.max(0, max));
    }

    /** Расширенные области не должны перехватывать точный клик по соседнему узлу. */
    public static int nearest(int[][] centers, int[] sizes, double mx, double my) {
        int best = -1;
        double distance = Double.POSITIVE_INFINITY;
        for (int i = 0; i < centers.length; i++) {
            double dx = mx - centers[i][0], dy = my - centers[i][1];
            if (Math.abs(dx) > sizes[i] / 2d || Math.abs(dy) > sizes[i] / 2d) continue;
            double d = dx * dx + dy * dy;
            if (d <= distance) { best = i; distance = d; }
        }
        return best;
    }
}
