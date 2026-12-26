package edu.illinois.campusindex;

import edu.illinois.campusindex.app.DemoCorpus;
import edu.illinois.campusindex.search.InvertedIndex;
import java.util.List;
import java.util.Locale;

/** Small regression fixture. One intended destination per query. */
public final class Relevance {
    private Relevance() {}
    private record Intent(String target, String query) {}
    private static final List<Intent> CASES = List.of(
        new Intent("University Library", "libary"),
        new Intent("University Library", "study spaces"),
        new Intent("University Library", "borrow a book"),
        new Intent("Academic Catalog", "degree requirements"),
        new Intent("Academic Catalog", "majors and minors"),
        new Intent("Academic Calendars", "final exam dates"),
        new Intent("Academic Calendars", "academic calender"),
        new Intent("Course Explorer", "class schedule"),
        new Intent("Course Explorer", "course sections"),
        new Intent("Course Explorer", "find a class"),
        new Intent("Office of Student Financial Aid", "scholarships"),
        new Intent("Office of Student Financial Aid", "financal aid"),
        new Intent("University Housing", "meal plans"),
        new Intent("University Housing", "dorms"),
        new Intent("University Housing", "housng"),
        new Intent("Campus Recreation", "intramural sports"),
        new Intent("Campus Recreation", "gym hours"),
        new Intent("McKinley Health Center", "pharmcy"),
        new Intent("McKinley Health Center", "doctor"),
        new Intent("Undergraduate Admissions", "transfer applicants"),
        new Intent("Undergraduate Admissions", "admssions"),
        new Intent("CS 225", "data structures"),
        new Intent("CS 225", "trees graphs"),
        new Intent("Illinois Computer Science", "computer scence")
    );

    private static int rank(InvertedIndex index, Intent intent, boolean correct) {
        var hits = index.search(intent.query(), 5, correct).hits();
        for (int i = 0; i < hits.size(); i++) {
            if (hits.get(i).document().title().startsWith(intent.target())) return i + 1;
        }
        return 0;
    }

    public static void main(String[] args) {
        var index = InvertedIndex.build(DemoCorpus.documents());
        double raw = 0, corrected = 0;
        int first = 0;
        System.out.println("| Query | Target | Raw rank | Correction enabled |");
        System.out.println("| --- | --- | ---: | ---: |");
        for (Intent q : CASES) {
            if (index.documents().stream().filter(d -> d.title().startsWith(q.target())).count() != 1) {
                throw new IllegalStateException(q.target());
            }
            int a = rank(index, q, false), b = rank(index, q, true);
            if (a > 0) raw += 1.0 / a;
            if (b > 0) corrected += 1.0 / b;
            if (b == 1) first++;
            System.out.printf("| %s | %s | %s | %s |%n", q.query(), q.target(),
                a == 0 ? "miss" : a, b == 0 ? "miss" : b);
        }
        System.out.printf(Locale.ROOT, "%nMRR@5 was %.3f without correction and %.3f with correction. "
            + "The intended page ranked first for %d of %d queries with correction.%n",
            raw / CASES.size(), corrected / CASES.size(), first, CASES.size());
    }
}
