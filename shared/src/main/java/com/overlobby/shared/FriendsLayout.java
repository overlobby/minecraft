package com.overlobby.shared;

/**
 * Where things go on the Friends screen, on any screen from 320 by 240, the smallest the game makes: one
 * column, only as tall as what is in it, in the middle. What doesn't fit is taken from the people, who then
 * come in pages.
 *
 * @param title   the y of the world's name
 * @param lines   the y of the lines under it
 * @param people  the place of who waits and who plays; its height is 0 when there is nobody
 * @param size    the y of the world's size
 * @param button  the y of the wide button
 * @param address the y of the address
 * @param guest   the y of how long a guest's address lasts
 * @param bottom  the y of the buttons at the bottom
 */
public record FriendsLayout(int title, int lines, Box people, int size, int button, int address, int guest, int bottom) {
    /** The wide button, and the two at the bottom together. */
    public static final int WIDTH = 200;
    public static final int HEAD = 32;
    public static final int SMALL_HEAD = 20;
    public static final int LINE = 11;
    /** One who waits to be let in, with two buttons beside the name. */
    public static final int ROW = 24;
    /** How wide such a row is. */
    public static final int ROW_WIDTH = 240;
    /** The world's size, with its bar and what makes room. */
    public static final int SIZE = 27;

    private static final int MAX_WIDTH = 310;
    private static final int BUTTON = 20;
    private static final int MARGIN = 6;
    private static final int GAP = 8;
    /** A head, its name and what they do now. */
    private static final int HEAD_CELL = 52;
    private static final int MAX_HEAD_CELL = 66;
    private static final int MIN_HEAD_CELL = 50;
    private static final int LINE_CELL = 23;
    private static final int PAGER = 15;
    private static final int MOST_HEADS = 6;
    private static final int MOST_LINES = 4;
    private static final int LINE_COLUMNS = 2;

    public record Box(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        /** Without this much of its top. */
        public Box below(int used) {
            return new Box(x, y + used, width, Math.max(0, height - used));
        }

        /** A part so wide, in the middle. */
        Box middle(int wide) {
            return wide >= width ? this : new Box(x + (width - wide) / 2, y, wide, height);
        }
    }

    /**
     * @param lines   how many there are under the world's name
     * @param people  the height they would like, from {@link #wanted}
     * @param size    the world's size is shown
     * @param address lines of the address
     * @param guest   lines of how long a guest's address lasts
     */
    public static FriendsLayout of(int width, int height, int lines, int people, boolean size, int address, int guest) {
        int title = 14 + (lines == 0 ? 0 : lines * LINE + 2) + 6;
        int under = (size ? SIZE + GAP : 0) + BUTTON + GAP + address * LINE + (guest == 0 ? 0 : 2 + guest * LINE) + (address + guest == 0 ? 0 : 7) + BUTTON;
        int room = Math.max(0, height - 2 * MARGIN - title - under);
        int given = people == 0 ? 0 : Math.min(people, Math.max(0, room - GAP));
        int used = title + (given == 0 ? 0 : given + GAP) + under;
        int y = Math.max(MARGIN, (height - used) / 2);
        int wide = Math.min(MAX_WIDTH, width - 2 * MARGIN);
        Box box = new Box((width - wide) / 2, y + title, wide, given);
        int sizeY = given == 0 ? box.y() : box.bottom() + GAP;
        int button = sizeY + (size ? SIZE + GAP : 0);
        int addressY = button + BUTTON + GAP;
        int guestY = addressY + address * LINE + 2;
        int bottom = y + used - BUTTON;
        return new FriendsLayout(y + 2, y + 16, box, sizeY, button, addressY, guestY, bottom);
    }

    /** The height that shows everybody, or a full page of them. {@code rows}: who waits, and who got no answer. */
    public static int wanted(int rows, int playing) {
        int crowd = 0;
        if (playing > MOST_HEADS) {
            int lines = (playing + LINE_COLUMNS - 1) / LINE_COLUMNS;
            crowd = lines > MOST_LINES ? MOST_LINES * LINE_CELL + PAGER : lines * LINE_CELL;
        } else if (playing > 0) {
            crowd = HEAD_CELL;
        }
        return rows * ROW + crowd;
    }

    /**
     * How a number of people fill their place: large heads with names, up to 6 in a row; else lines of a
     * small head and a name, by pages.
     */
    public record Crowd(Box in, int count, boolean heads, int columns, int perPage) {
        public static Crowd of(Box in, int count) {
            if (count <= Math.min(MOST_HEADS, in.width() / MIN_HEAD_CELL) && in.height() >= HEAD_CELL) {
                return new Crowd(in, count, true, Math.max(1, count), Math.max(1, count));
            }
            Box lines = in.middle(ROW_WIDTH);
            int fits = LINE_COLUMNS * Math.min(MOST_LINES, in.height() / LINE_CELL);
            if (count > fits) fits = LINE_COLUMNS * Math.min(MOST_LINES, Math.max(0, in.height() - PAGER) / LINE_CELL);
            return new Crowd(lines, count, false, LINE_COLUMNS, fits);
        }

        /** 0: there is no room for anybody. */
        public int pages() {
            return perPage == 0 ? 0 : Math.max(1, (count + perPage - 1) / perPage);
        }

        /** The place of the one at {@code index} on its page. */
        public Box cell(int index) {
            if (heads) {
                int cell = Math.min(MAX_HEAD_CELL, in.width() / columns);
                int left = in.x() + (in.width() - columns * cell) / 2;
                return new Box(left + index * cell, in.y() + (in.height() - HEAD_CELL) / 2, cell, HEAD_CELL);
            }
            int cell = in.width() / columns;
            return new Box(in.x() + index % columns * cell, in.y() + index / columns * LINE_CELL, cell - 2, LINE_CELL - 1);
        }

        /** The y of the page buttons, when there is more than one page. */
        public int pager() {
            return in.y() + perPage / columns * LINE_CELL + 1;
        }
    }

    /** How many who wait are shown at once; the others follow as these are answered. */
    public static int waitingShown(Box people, int waiting) {
        return Math.min(waiting, people.height() / ROW);
    }

    /**
     * How many who got no answer are shown under {@code shown} who wait: as many as fit, but while others
     * ({@code playing} of them) only what leaves those a place, and at most two.
     */
    public static int missedShown(Box people, int shown, int missed, int playing) {
        int more = Math.min(missed, Math.max(0, people.height() / ROW - shown));
        if (playing == 0) return more;
        more = Math.min(more, 2);
        while (more > 0 && Crowd.of(people.below((shown + more) * ROW), playing).pages() == 0) more--;
        return more;
    }
}
