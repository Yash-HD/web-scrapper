package com.yash.crawler.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PageRankCalculatorTest {

    @Test
    @DisplayName("Matches the exact solution for a small graph")
    void matchesExactSolution() {
        // A links to B and C, B links to C, C links to A. Solving the three equations by hand:
        // A = 0.05 + 0.85 C,  B = 0.05 + 0.425 A,  C = 0.05 + 0.425 A + 0.85 B
        double[] ranks = PageRankCalculator.calculate(new int[][]{{1, 2}, {2}, {0}});

        assertArrayEquals(new double[]{0.387790, 0.214811, 0.397400}, ranks, 1e-5);
    }

    @Test
    @DisplayName("Ranks still add up to 1 when some pages have no links")
    void pagesWithoutLinksLoseNoRank() {
        double[] ranks = PageRankCalculator.calculate(new int[][]{{1}, {}, {1}, {}});

        assertEquals(1.0, Arrays.stream(ranks).sum(), 1e-9);
        assertTrue(ranks[1] > ranks[0], "The page that others link to ranks higher");
    }

    @Test
    @DisplayName("A link from an important page is worth more than one from an unimportant page")
    void importantPagesPassOnMoreRank() {
        // Pages 3-6 link to page 0, which links to page 1. Page 6 also links to page 2.
        double[] ranks = PageRankCalculator.calculate(new int[][]{{1}, {}, {}, {0}, {0}, {0}, {0, 2}});

        assertTrue(ranks[1] > ranks[2], "Both have one link, but page 1 has it from the important page 0");
    }

    @Test
    @DisplayName("Works without any pages")
    void emptyGraph() {
        assertEquals(0, PageRankCalculator.calculate(new int[0][]).length);
    }
}
