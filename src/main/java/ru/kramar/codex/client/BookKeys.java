package ru.kramar.codex.client;

import java.util.HashSet;
import java.util.Set;

/** Одно действие до отпускания клавиши, в том числе при переходе между экранами книги. */
public final class BookKeys {
    private static final Set<Integer> HELD = new HashSet<>();
    private BookKeys() { }
    public static boolean accept(int key) { return HELD.add(key); }
    public static void release(int key) { HELD.remove(key); }
    public static void clear() { HELD.clear(); }
}
