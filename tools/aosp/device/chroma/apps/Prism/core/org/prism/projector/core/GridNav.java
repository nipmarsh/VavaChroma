package org.prism.projector.core;

/** Arrow keys over rows of different lengths (plain Java): LEFT/RIGHT wrap to the previous/next row, UP/DOWN keep the column. */
public final class GridNav {
    private GridNav() {
    }

    /**
     * From (row, col) in rows of {@code sizes[row]} items (empty rows are skipped); returns {row, col}, or null to stay.
     * dir is 'L', 'R', 'U' or 'D'.
     */
    public static int[] move(int[] sizes, int row, int col, char dir) {
        switch (dir) {
            case 'L': {
                if (col > 0) return new int[] {row, col - 1};
                for (int r = row - 1; r >= 0; r--) if (sizes[r] > 0) return new int[] {r, sizes[r] - 1};
                return null;
            }
            case 'R': {
                if (col + 1 < sizes[row]) return new int[] {row, col + 1};
                for (int r = row + 1; r < sizes.length; r++) if (sizes[r] > 0) return new int[] {r, 0};
                return null;
            }
            case 'U': {
                for (int r = row - 1; r >= 0; r--) if (sizes[r] > 0) return new int[] {r, Math.min(col, sizes[r] - 1)};
                return null;
            }
            case 'D': {
                for (int r = row + 1; r < sizes.length; r++) if (sizes[r] > 0) return new int[] {r, Math.min(col, sizes[r] - 1)};
                return null;
            }
            default:
                return null;
        }
    }
}
