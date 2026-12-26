package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;

import java.util.ArrayList;
import java.util.List;

/**
 * The cells an enchant takes up on an item's grid, from its "shape:" line: rows split by "/",
 * an x is a cell and a space a gap ("xxx/x x/xxx" is a ring). Cells are (column, row) from the top left.
 */
public record Shape(int width, int height, List<int[]> cells) {

    public static Shape parse(String text) {
        List<int[]> cells = new ArrayList<>();
        String[] rows = text.split("/");
        int width = 0;
        for (int y = 0; y < rows.length; y++) {
            String row = rows[y];
            for (int x = 0; x < row.length(); x++) {
                if (row.charAt(x) != ' ') {
                    cells.add(new int[]{x, y});
                    width = Math.max(width, x + 1);
                }
            }
        }
        if (cells.isEmpty()) cells.add(new int[]{0, 0});
        return normalize(cells);
    }

    /** an enchant's shape (one cell if it doesn't have one) */
    public static Shape of(String enchantment) {
        Object text = SkriptBridge.get("-ce::" + enchantment + "::shape");
        return parse(text instanceof String shape ? shape : "x");
    }

    /** turned a quarter clockwise {@code turns} times */
    public Shape rotate(int turns) {
        turns = Math.floorMod(turns, 4);
        Shape shape = this;
        for (int i = 0; i < turns; i++) {
            List<int[]> turned = new ArrayList<>();
            for (int[] cell : shape.cells) turned.add(new int[]{shape.height - 1 - cell[1], cell[0]});
            shape = normalize(turned);
        }
        return shape;
    }

    /** the same for the same shape: kept with an enchant's spot, to tell when its shape changed since */
    public int signature() {
        long bits = 0;
        for (int[] cell : cells) bits |= 1L << (cell[1] * 8 + cell[0]);
        return Long.hashCode(bits * 31 + width);
    }

    public int size() {
        return cells.size();
    }

    /** rows of squares for lore: {@code on} colors a cell, {@code off} a gap (same width either way) */
    public List<String> rows(String on, String off) {
        boolean[][] filled = new boolean[height][width];
        for (int[] cell : cells) filled[cell[1]][cell[0]] = true;
        List<String> rows = new ArrayList<>();
        for (boolean[] row : filled) {
            StringBuilder line = new StringBuilder();
            for (boolean cell : row) line.append(cell ? on : off).append("■");
            rows.add(line.toString());
        }
        return rows;
    }

    private static Shape normalize(List<int[]> cells) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = 0, maxY = 0;
        for (int[] cell : cells) {
            minX = Math.min(minX, cell[0]);
            minY = Math.min(minY, cell[1]);
        }
        List<int[]> moved = new ArrayList<>();
        for (int[] cell : cells) {
            int[] at = {cell[0] - minX, cell[1] - minY};
            maxX = Math.max(maxX, at[0]);
            maxY = Math.max(maxY, at[1]);
            moved.add(at);
        }
        return new Shape(maxX + 1, maxY + 1, moved);
    }
}
