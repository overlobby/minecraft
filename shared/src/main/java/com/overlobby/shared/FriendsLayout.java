package com.overlobby.shared;

/**
 * Where things go on the Friends screen, on any screen from 320 by 240, the smallest the game makes: one box
 * for who joins, and once the world has co-hosts a second one beside it for them.
 *
 * @param share  null: only the first box
 * @param offer  under the only box, whether a friend becomes a co-host; null: not asked, or no room for it
 * @param row    the y of the row between the boxes and the buttons, for a guest's address
 * @param bottom the y of the buttons under the boxes
 */
public record FriendsLayout(Box join, Box share, Box offer, int row, int bottom) {
    public static final int HEAD = 32;
    public static final int SMALL_HEAD = 20;
    /** From a box's top to its people: the picture, the title and the line under it. */
    public static final int HEADER = 36;
    /** From a box's bottom up to its people: the button. */
    public static final int FOOTER = 30;

    /** One line of the address, over the button. */
    public static final int ADDRESS_LINE = 10;

    private static final int MAX_WIDTH = 196;
    /** Of a box that stands alone. */
    private static final int MAX_ALONE = 240;
    private static final int MAX_HEIGHT = 190;
    /** The offer: its question, a line under that where there is room, and two buttons. */
    private static final int OFFER = 60;
    private static final int SMALL_OFFER = 44;
    /** What the box over the offer needs for its line under the question. */
    private static final int ROOMY = 150;
    /** What it needs to still show who plays, by pages: with less there is no offer. */
    private static final int LEAST = 124;
    /** Above the boxes: the title and the state. */
    private static final int ABOVE = 32;
    private static final int ROW = 24;
    private static final int BUTTON = 20;
    private static final int MARGIN = 6;
    /** A head, its name and what it does now. */
    private static final int HEAD_CELL = 52;
    private static final int LINE_CELL = 23;
    private static final int PAGER = 15;
    private static final int MOST_HEADS = 6;
    private static final int MOST_LINES = 4;

    public record Box(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        /** Where a box's people go. */
        public Box people() {
            return people(0);
        }

        /** The same, over so many lines of address. */
        public Box people(int lines) {
            return new Box(x + MARGIN, y + HEADER, width - 2 * MARGIN, height - HEADER - FOOTER - lines * ADDRESS_LINE);
        }

        /** The y of the button at its bottom. */
        public int button() {
            return bottom() - BUTTON - 5;
        }

        /** Without this much of its top. */
        public Box below(int used) {
            return new Box(x, y + used, width, Math.max(0, height - used));
        }

        /** Too narrow for two columns of names, or for two buttons beside one. */
        public boolean narrow() {
            return width < 170;
        }
    }

    /**
     * @param withRow   a row is needed for a guest's address
     * @param coHosts   the second box is there
     * @param withOffer a friend is offered as a co-host; never beside the second box
     */
    public static FriendsLayout of(int width, int height, boolean withRow, boolean coHosts, boolean withOffer) {
        int below = MARGIN + (withRow ? ROW : 0) + BUTTON + 8;
        int room = height - ABOVE - below;
        if (!coHosts) return alone(width, room, withRow, withOffer);
        int gap = width >= 2 * (MAX_WIDTH + MARGIN) + 2 * MARGIN ? 2 * MARGIN : MARGIN;
        int boxWidth = Math.min(MAX_WIDTH, (width - 2 * MARGIN - gap) / 2);
        int boxHeight = Math.min(MAX_HEIGHT, room);
        // On a large screen all of it stands in the middle.
        int top = ABOVE + (room - boxHeight) / 2;
        int left = (width - 2 * boxWidth - gap) / 2;
        int under = top + boxHeight + MARGIN;
        return new FriendsLayout(new Box(left, top, boxWidth, boxHeight), new Box(left + boxWidth + gap, top, boxWidth, boxHeight), null,
                under, under + (withRow ? ROW : 0));
    }

    private static FriendsLayout alone(int width, int room, boolean withRow, boolean withOffer) {
        int boxWidth = Math.min(MAX_ALONE, width - 2 * MARGIN);
        int offer = !withOffer || room - SMALL_OFFER - MARGIN < LEAST ? 0 : room - OFFER - MARGIN >= ROOMY ? OFFER : SMALL_OFFER;
        int used = offer == 0 ? 0 : offer + MARGIN;
        int boxHeight = Math.min(MAX_HEIGHT, room - used);
        int top = ABOVE + (room - used - boxHeight) / 2;
        int left = (width - boxWidth) / 2;
        int under = top + boxHeight + MARGIN;
        Box asks = offer == 0 ? null : new Box(left, under, boxWidth, offer);
        under += used;
        return new FriendsLayout(new Box(left, top, boxWidth, boxHeight), null, asks, under, under + (withRow ? ROW : 0));
    }

    /** Whether the offer has its second line. */
    public boolean roomyOffer() {
        return offer != null && offer.height() == OFFER;
    }

    /**
     * How a number of people fill their place: large heads with names while they fit, up to 6; else lines of a
     * small head and a name, by pages.
     */
    public record Crowd(Box in, int count, boolean heads, int columns, int perPage) {
        public static Crowd of(Box in, int count) {
            int columns = Math.max(1, Math.min(3, in.width() / 50));
            if (count <= MOST_HEADS && count <= columns * (in.height() / HEAD_CELL)) {
                return new Crowd(in, count, true, columns, Math.max(1, count));
            }
            columns = in.narrow() ? 1 : 2;
            int fits = columns * Math.min(MOST_LINES, in.height() / LINE_CELL);
            if (count > fits) fits = columns * Math.min(MOST_LINES, (in.height() - PAGER) / LINE_CELL);
            return new Crowd(in, count, false, columns, Math.max(0, fits));
        }

        /** 0: there is no room for anybody. */
        public int pages() {
            return perPage == 0 ? 0 : Math.max(1, (count + perPage - 1) / perPage);
        }

        /** The place of the one at {@code index} on its page. */
        public Box cell(int index) {
            int row = index / columns;
            int column = index % columns;
            int cell = in.width() / columns;
            if (!heads) return new Box(in.x() + column * cell, in.y() + row * LINE_CELL, cell - (columns > 1 ? 2 : 0), LINE_CELL - 1);
            int rows = (count + columns - 1) / columns;
            // The last row stands in the middle.
            int inRow = Math.min(columns, count - row * columns);
            int left = in.x() + (in.width() - inRow * cell) / 2;
            int top = in.y() + (in.height() - rows * HEAD_CELL) / 2;
            return new Box(left + column * cell, top + row * HEAD_CELL, cell, HEAD_CELL);
        }

        /** The y of the page buttons, when there is more than one page. */
        public int pager() {
            return in.y() + perPage / columns * LINE_CELL + 1;
        }
    }

    /** The height of one who waits to be let in: two buttons beside the name, or under it. */
    public static int waitingHeight(Box people) {
        return people.narrow() ? 44 : ROW;
    }

    /** How many who wait are shown at once; the others follow as these are answered. */
    public static int waitingShown(Box people, int waiting) {
        return Math.min(waiting, people.height() / waitingHeight(people));
    }

    /**
     * How many who got no answer are shown under {@code shown} who wait: as many as fit, but while others
     * ({@code playing} of them) only what leaves those a place, and at most two.
     */
    public static int missedShown(Box people, int shown, int missed, int playing) {
        int height = waitingHeight(people);
        int more = Math.min(missed, Math.max(0, people.height() / height - shown));
        if (playing == 0) return more;
        more = Math.min(more, 2);
        while (more > 0 && Crowd.of(people.below((shown + more) * height), playing).pages() == 0) more--;
        return more;
    }
}
