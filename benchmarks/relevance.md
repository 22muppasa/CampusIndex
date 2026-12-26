# Does the right page appear?

Each query has one intended destination in the 18-page demo. Compare the same BM25 index with typo correction off and on. Reciprocal rank gives the first result 1 point, the second 1/2 and so on. A miss in the first five earns zero. MRR@5 averages those scores.

| Query | Target | Raw rank | Correction enabled |
| --- | --- | ---: | ---: |
| libary | University Library | miss | 1 |
| study spaces | University Library | 1 | 1 |
| borrow a book | University Library | miss | miss |
| degree requirements | Academic Catalog | 1 | 1 |
| majors and minors | Academic Catalog | 1 | 1 |
| final exam dates | Academic Calendars | 1 | 1 |
| academic calender | Academic Calendars | 2 | 1 |
| class schedule | Course Explorer | 1 | 1 |
| course sections | Course Explorer | 1 | 1 |
| find a class | Course Explorer | 1 | 1 |
| scholarships | Office of Student Financial Aid | 1 | 1 |
| financal aid | Office of Student Financial Aid | 1 | 1 |
| meal plans | University Housing | 1 | 1 |
| dorms | University Housing | miss | miss |
| housng | University Housing | miss | 1 |
| intramural sports | Campus Recreation | 1 | 1 |
| gym hours | Campus Recreation | 1 | 1 |
| pharmcy | McKinley Health Center | miss | 1 |
| doctor | McKinley Health Center | miss | miss |
| transfer applicants | Undergraduate Admissions | 1 | 1 |
| admssions | Undergraduate Admissions | miss | 1 |
| data structures | CS 225 | 1 | 1 |
| trees graphs | CS 225 | 1 | 1 |
| computer scence | Illinois Computer Science | 1 | 1 |

MRR@5 was 0.688 without correction and 0.875 with correction. The intended page ranked first for 21 of 24 queries with correction.

A misspelling like `libary` can be repaired from the vocabulary. A synonym like `dorms` has no near-spelling match for residence halls. The same problem appears with `doctor` and `borrow a book`. A next test could evaluate synonyms on independently collected queries.

These 24 hand-authored cases target known pages and intentionally include misspellings. They measure regressions in the fixture. They cannot estimate relevance for the campus population.

After `sh scripts/build.sh` run `java -cp build/classes:build/test-classes edu.illinois.campusindex.Relevance`. On Windows use `./scripts/build.ps1` and quote the classpath with a semicolon separator.
