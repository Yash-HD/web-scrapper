package com.yash.crawler.service;

import java.util.Arrays;

/**
 * Calculates PageRank by power iteration.
 *
 * Imagine someone clicking links forever. With probability DAMPING they follow a random link on the
 * current page, otherwise they jump to any page at random. A page's rank is the share of time they
 * spend on it, so a page ranks high when many pages, or important pages, link to it.
 *
 * Each round, every page splits its rank equally between the pages it links to. The ranks settle
 * after a few dozen rounds.
 */
public final class PageRankCalculator {

    private static final double DAMPING = 0.85;
    private static final double TOLERANCE = 1e-8;
    private static final int MAX_ROUNDS = 100;

    private PageRankCalculator() {
    }

    /**
     * @param links links[i] holds the indexes of the pages that page i links to
     * @return the rank of every page. All ranks together add up to 1.
     */
    public static double[] calculate(int[][] links) {
        int pages = links.length;
        if (pages == 0) {
            return new double[0];
        }
        double[] ranks = new double[pages];
        Arrays.fill(ranks, 1.0 / pages);

        for (int round = 0; round < MAX_ROUNDS; round++) {
            double[] next = new double[pages];
            double rankWithoutLinks = 0;
            for (int page = 0; page < pages; page++) {
                if (links[page].length == 0) {
                    rankWithoutLinks += ranks[page];
                    continue;
                }
                double share = ranks[page] / links[page].length;
                for (int target : links[page]) {
                    next[target] += share;
                }
            }

            // Pages without links would swallow rank, so theirs is shared between all pages
            double base = (1 - DAMPING + DAMPING * rankWithoutLinks) / pages;
            double change = 0;
            for (int page = 0; page < pages; page++) {
                next[page] = base + DAMPING * next[page];
                change += Math.abs(next[page] - ranks[page]);
            }
            ranks = next;
            if (change < TOLERANCE) {
                break;
            }
        }
        return ranks;
    }
}
