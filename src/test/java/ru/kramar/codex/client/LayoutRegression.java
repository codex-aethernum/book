package ru.kramar.codex.client;

/** Узлы после «Вписать» должны оставаться над легендой, в области клика. */
public final class LayoutRegression {
    private LayoutRegression() { }

    public static void run() {
        for (int[] size : new int[][]{{308, 139, 33}, {415, 198, 24}, {628, 331, 15}}) {
            int height = BookLayout.graphHeight(size[1], size[2]);
            GraphViewport view = new GraphViewport();
            view.fit(-10, -10, 10, 10, 34, size[0], height);
            for (int x : new int[]{-10, 10}) for (int y : new int[]{-10, 10}) {
                int[] point = view.position(size[0] / 2, height / 2, x, y, 34);
                if (point[0] < 2 || point[0] >= size[0] - 2 || point[1] < 2 || point[1] >= height - 2)
                    throw new AssertionError("Узел после fit вышел в легенду или за карту");
            }
            // Zoom кнопкой в центре не сдвигает этот центр.
            float before = view.panY;
            view.zoomAt(0.5f, size[0] / 2f, height / 2f, size[0] / 2f, height / 2f);
            if (Math.abs(view.panY - before) > 0.0001f) throw new AssertionError("Zoom сдвинул центр карты");
        }
    }
}
