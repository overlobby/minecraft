package com.overlobby.core.impl;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** What the gate says about a world (PROTOCOL 9.2 and 10), checked as it is read. */
final class WorldState {
    private WorldState() {}

    /** Somebody known by their member id; {@code name} for showing. */
    record Who(String member, String key, String name) {}

    /** The lock of PROTOCOL 10. Times are the gate's Unix seconds; -1 where it has none. */
    record Lock(long rev, long term, Who holder, long since, boolean opened, String reservedFor, long reservedUntil,
            boolean finished, long lostS, String head, String whole, long nextSeq, long savedAt, long syncedAt,
            Who lastHost, String modsHash, String gameVersion, long size, Line deleted, List<Line> recent) {

        boolean heldBy(String key) {
            return holder != null && holder.key.equals(key);
        }

        boolean free() {
            return holder == null;
        }

        static Lock read(Map<?, ?> m) {
            if (m == null) return null;
            long rev = Fields.number(m, "rev");
            long term = Fields.number(m, "term");
            long nextSeq = Fields.number(m, "next_seq");
            if (rev < 0 || term < 0 || nextSeq < 1) return null;
            Map<?, ?> reserved = Fields.map(m, "reserved");
            Map<?, ?> deleted = Fields.map(m, "deleted");
            List<Line> recent = new ArrayList<>();
            for (Map<?, ?> l : Fields.maps(m, "recent", 64)) {
                Line line = Line.read(l);
                if (line != null) recent.add(line);
            }
            return new Lock(rev, term, who(Fields.map(m, "holder")), Fields.number(m, "since"), Fields.yes(m, "opened"),
                    reserved == null ? "" : Fields.text(reserved, "member", 64), reserved == null ? -1 : Fields.number(reserved, "until"),
                    Fields.yes(m, "finished"), Fields.number(m, "lost_s"), Fields.pack(m, "head"), Fields.pack(m, "whole"), nextSeq,
                    Fields.number(m, "saved_at"), Fields.number(m, "synced_at"), who(Fields.map(m, "last_host")),
                    Fields.text(m, "mods_hash", 64), Fields.text(m, "game_version", 64), Math.max(0, Fields.number(m, "size")),
                    deleted == null ? null : new Line(0, 0, Fields.pack(deleted, "head"), null, 0, null, false, Fields.number(deleted, "at"), false, false, "", 0),
                    List.copyOf(recent));
        }
    }

    static Who who(Map<?, ?> m) {
        if (m == null) return null;
        String member = Fields.text(m, "member", 64);
        if (member.isEmpty()) return null;
        return new Who(member, Fields.text(m, "key", 64), Fields.shown(m, "name", 64));
    }

    /** A line of the index (13.2). {@code size}: the world's after that save; -1 or 0 unknown. */
    record Line(long seq, long term, String pack, String prev, long length, byte[] sha, boolean checked, long at,
            boolean base, boolean continues, String by, long size) {
        static Line read(Map<?, ?> m) {
            String pack = Fields.pack(m, "pack");
            long seq = Fields.number(m, "seq");
            long length = Fields.number(m, "length");
            byte[] sha = Fields.sha(m, "sha256");
            String prev = Fields.has(m, "prev") ? Fields.pack(m, "prev") : null;
            if (pack == null || seq < 1 || Fields.seqOf(pack) != seq || length < 1 || length > Pack.MAX_BYTES || sha == null) return null;
            if (Fields.has(m, "prev") && prev == null) return null;
            Map<?, ?> flags = Fields.map(m, "flags");
            return new Line(seq, Fields.number(m, "term"), pack, prev, length, sha, Fields.yes(m, "checked"),
                    Fields.number(m, "at"), Fields.yes(flags, "base"), Fields.yes(flags, "continues"), Fields.text(m, "by", 64),
                    Fields.number(m, "size"));
        }
    }

    /** A request from the website (13.8). */
    record Request(String id, String kind, String by, long at, long mark, String player, String to, long before) {
        static Request read(Map<?, ?> m) {
            String id = Fields.text(m, "id", 64);
            String kind = Fields.text(m, "kind", 32);
            if (id.isEmpty() || kind.isEmpty()) return null;
            return new Request(id, kind, Fields.text(m, "by", 64), Fields.number(m, "at"), Fields.number(m, "mark"),
                    Fields.text(m, "player", 36), Fields.text(m, "to", 64), Fields.number(m, "before"));
        }

        static List<Request> all(Object m) {
            List<Request> out = new ArrayList<>();
            for (Map<?, ?> r : Fields.maps(m, "requests", 16)) {
                Request q = Request.read(r);
                if (q != null) out.add(q);
            }
            return out;
        }
    }

    /** {@code minecraft}: the accounts of 13.6, lowercase with dashes. */
    record Member(String member, String name, String role, int order, List<String> minecraft) {}

    /** The answer of {@code GET} (9.2). */
    record State(long now, String id, long game, String address, String name, String worldState, long deleteAt,
            Member you, List<Member> members, long forcedSaveS, long sizeLimit, long stored, String modsHash,
            String gameVersion, Lock lock, Pointer summary, List<Request> requests, byte[] permission) {

        static State read(Map<?, ?> m) {
            Map<?, ?> world = Fields.map(m, "world");
            Lock lock = Lock.read(Fields.map(m, "lock"));
            if (world == null || lock == null) return null;
            Member you = member(Fields.map(m, "you"));
            List<Member> members = new ArrayList<>();
            for (Map<?, ?> x : Fields.maps(m, "members", 11)) {
                Member mem = member(x);
                if (mem != null) members.add(mem);
            }
            Map<?, ?> limits = Fields.map(m, "limits");
            String game = Fields.text(world, "game", 20);
            byte[] permission = null;
            String p = Fields.text(m, "permission", 400);
            if (!p.isEmpty()) {
                try {
                    permission = Base64.getDecoder().decode(p);
                } catch (IllegalArgumentException e) {
                    permission = null;
                }
            }
            return new State(Fields.number(m, "now"), Fields.text(world, "id", 32), game.matches("[0-9]{1,19}") ? Long.parseUnsignedLong(game) : 0,
                    Text.address(Fields.text(world, "address", 253)), Fields.shown(world, "name", 64), Fields.text(world, "state", 16),
                    Fields.number(world, "delete_at"), you, List.copyOf(members),
                    Fields.number(Fields.map(m, "settings"), "forced_save_s"), Fields.number(limits, "size"),
                    Fields.number(limits, "stored"), Fields.text(m, "mods_hash", 64), Fields.text(m, "game_version", 64), lock,
                    Pointer.read(Fields.map(m, "summary")), Request.all(m), permission);
        }

        /**
         * How large a copy of the world may be, 0 unknown: its limit, or its size when that is over a limit
         * that fell since (PROTOCOL 9.2).
         */
        long copyLimit() {
            return sizeLimit <= 0 ? 0 : Math.max(sizeLimit, lock.size());
        }

        /** The same state with the lock as an answer of the gate gave it since. */
        State withLock(Lock l) {
            return new State(now, id, game, address, name, worldState, deleteAt, you, members, forcedSaveS, sizeLimit, stored,
                    modsHash, gameVersion, l, summary, requests, permission);
        }

        String nameOf(String member) {
            for (Member x : members) if (x.member.equals(member)) return x.name;
            return "";
        }

        /** The member's name, else the one they had then; "" for nobody. */
        String nameOf(Who who) {
            if (who == null) return "";
            String n = nameOf(who.member());
            return n.isEmpty() ? who.name() : n;
        }
    }

    static Member member(Map<?, ?> m) {
        if (m == null) return null;
        String member = Fields.text(m, "member", 64);
        if (member.isEmpty()) return null;
        List<String> mc = new ArrayList<>();
        for (Object o : Fields.list(m, "minecraft", 2)) if (o instanceof String s && s.length() <= 36) mc.add(s.toLowerCase(java.util.Locale.ROOT));
        long order = Fields.number(m, "order");
        return new Member(member, Fields.shown(m, "name", 64), Fields.text(m, "role", 16), (int) Math.min(Math.max(order, 0), 100), List.copyOf(mc));
    }

    /** Who may join (13.9); null if the answer breaks it. At most 1,000 accounts in each list. */
    static com.overlobby.core.Worlds.Access access(Map<?, ?> m) {
        if (m == null) return null;
        long version = Fields.number(m, "version");
        if (version < 0 || Fields.list(m, "removed", 1001).size() > 1000 || Fields.list(m, "blocked", 1001).size() > 1000) return null;
        List<java.util.UUID> removed = uuids(Fields.list(m, "removed", 1000));
        List<java.util.UUID> blocked = uuids(Fields.list(m, "blocked", 1000));
        if (removed == null || blocked == null) return null;
        return new com.overlobby.core.Worlds.Access(version, Fields.yes(m, "ask_to_join"), removed, blocked);
    }

    private static List<java.util.UUID> uuids(List<?> l) {
        List<java.util.UUID> out = new ArrayList<>();
        for (Object o : l) {
            if (!(o instanceof String s) || !s.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) return null;
            java.util.UUID u = java.util.UUID.fromString(s);
            if (!out.contains(u)) out.add(u);
        }
        return List.copyOf(out);
    }

    /** As the gate takes it: accounts lowercase with dashes. */
    static Map<String, Object> accessBody(long term, com.overlobby.core.Worlds.Access a) {
        Map<String, Object> b = new java.util.LinkedHashMap<>();
        b.put("term", term);
        b.put("version", a.version());
        b.put("ask_to_join", a.askToJoin());
        b.put("removed", a.removed().stream().map(java.util.UUID::toString).toList());
        b.put("blocked", a.blocked().stream().map(java.util.UUID::toString).toList());
        return b;
    }

    /** Where the newest summary is: {@code summary:<seq16>}. */
    record Pointer(long seq, String pack, long length, byte[] sha) {
        static Pointer read(Map<?, ?> m) {
            if (m == null) return null;
            long seq = Fields.number(m, "seq");
            String pack = Fields.pack(m, "pack");
            long length = Fields.number(m, "length");
            byte[] sha = Fields.sha(m, "sha256");
            if (seq < 1 || pack == null || length < 1 || sha == null) return null;
            return new Pointer(seq, pack, length, sha);
        }
    }
}
