package edu.illinois.campusindex.app;

import edu.illinois.campusindex.model.Document;

import java.util.List;

/** Small, hand-authored offline fixture so the application is useful before a crawl. */
public final class DemoCorpus {
    private DemoCorpus() {}

    public static List<Document> documents() {
        return List.of(
                document(
                        "https://illinois.edu/",
                        "University of Illinois Urbana-Champaign",
                        "The UIUC university homepage links visitors to academics, research, admissions, campus life, news, events, and resources for students, faculty, staff, alumni, and visitors."),
                document(
                        "https://catalog.illinois.edu/",
                        "Academic Catalog",
                        "The University of Illinois Urbana-Champaign academic catalog describes undergraduate and graduate programs, colleges, majors, minors, degree requirements, courses, and academic policies."),
                document(
                        "https://registrar.illinois.edu/academic-calendars/",
                        "Academic Calendars — Office of the Registrar",
                        "The academic calendar publishes semester dates and deadlines, including instruction, registration, breaks, final examinations, degree dates, and university holidays."),
                document(
                        "https://courses.illinois.edu/",
                        "Course Explorer",
                        "Course Explorer provides official class schedule and course information. Students can browse subjects, course descriptions, sections, meeting times, instructors, and availability."),
                document(
                        "https://www.admissions.illinois.edu/",
                        "Undergraduate Admissions",
                        "Undergraduate Admissions explains majors, applying to Illinois, visits, college preparation, costs, financial aid, requirements for first-year and transfer applicants, and admitted-student next steps."),
                document(
                        "https://osfa.illinois.edu/",
                        "Office of Student Financial Aid",
                        "The Office of Student Financial Aid provides information about applying for aid, FAFSA, scholarships, grants, loans, student employment, eligibility, forms, deadlines, and cost of attendance."),
                document(
                        "https://housing.illinois.edu/",
                        "University Housing",
                        "University Housing has information about residence halls, university apartments, dining, meal plans, contracts, rates, move-in, living-learning communities, and resident resources."),
                document(
                        "https://www.library.illinois.edu/",
                        "University Library",
                        "The University Library offers catalog and database search, research help, subject guides, borrowing, study spaces, library locations, services, workshops, and information about opening hours."),
                document(
                        "https://campusrec.illinois.edu/",
                        "Campus Recreation",
                        "Campus Recreation publishes facility hours and information about the Activities and Recreation Center, programs, aquatics, group fitness, intramural sports, clubs, memberships, and wellness."),
                document(
                        "https://mckinley.illinois.edu/",
                        "McKinley Health Center",
                        "McKinley Health Center provides student health information, appointment guidance, medical services, immunization requirements, wellness resources, pharmacy information, and after-hours options."),
                document(
                        "https://grainger.illinois.edu/",
                        "The Grainger College of Engineering",
                        "The Grainger College of Engineering presents undergraduate and graduate programs, academic departments, research, admissions, student resources, news, and events in engineering."),
                document(
                        "https://cs.illinois.edu/",
                        "Illinois Computer Science",
                        "Illinois Computer Science describes degree programs, courses, research areas, faculty, admissions, student organizations, news, events, and opportunities in computing."),
                document(
                        "https://catalog.illinois.edu/courses-of-instruction/cs/",
                        "CS 225 — Data Structures",
                        "CS 225 Data Structures introduces data representations and algorithms, including trees, graphs, sequences, object-oriented design, and program analysis. Consult the official catalog and current Course Explorer for requirements and section details."),
                document(
                        "https://las.illinois.edu/",
                        "College of Liberal Arts & Sciences",
                        "The College of Liberal Arts and Sciences provides information about majors, minors, advising, student opportunities, academic units, research, alumni, news, and events."),
                document(
                        "https://giesbusiness.illinois.edu/",
                        "Gies College of Business",
                        "Gies College of Business presents undergraduate, graduate, and online programs along with admissions, academics, experiential learning, research, faculty, and student resources."),
                document(
                        "https://studentaffairs.illinois.edu/",
                        "Student Affairs",
                        "Student Affairs connects students with health and wellness, housing and dining, involvement, cultural and resource centers, career development, support services, and campus experiences."),
                document(
                        "https://www.careercenter.illinois.edu/",
                        "The Career Center",
                        "The Career Center offers career coaching, resume and cover-letter guidance, interview preparation, job and internship search resources, career fairs, workshops, and pre-professional advising."),
                document(
                        "https://police.illinois.edu/",
                        "Division of Public Safety",
                        "The Division of Public Safety shares emergency information, safety resources, crime prevention services, police contacts, campus alerts, reports, and guidance for the university community."));
    }

    private static Document document(String url, String title, String text) {
        return new Document(url, title, text, 0L);
    }
}
