package com.almonium.lexicon.service;

/**
 * How many slips of a typing hand lie between two spellings: a letter left out, put in or mistaken, or two
 * neighbours changed about, which counts once (the optimal string alignment distance).
 */
final class EditDistance {
    private EditDistance() {}

    static int between(String typed, String meant) {
        int[] a = typed.codePoints().toArray();
        int[] b = meant.codePoints().toArray();
        int[][] edits = new int[a.length + 1][b.length + 1];
        for (int i = 0; i <= a.length; i++) {
            edits[i][0] = i;
        }
        for (int j = 0; j <= b.length; j++) {
            edits[0][j] = j;
        }
        for (int i = 1; i <= a.length; i++) {
            for (int j = 1; j <= b.length; j++) {
                int mistaken = a[i - 1] == b[j - 1] ? 0 : 1;
                int best = Math.min(Math.min(edits[i - 1][j] + 1, edits[i][j - 1] + 1), edits[i - 1][j - 1] + mistaken);
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = Math.min(best, edits[i - 2][j - 2] + 1);
                }
                edits[i][j] = best;
            }
        }
        return edits[a.length][b.length];
    }
}
