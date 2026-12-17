package com.example.beast_academy_apk

import org.junit.Assert.*
import org.junit.Test

class BrowserNavigationTest {
    private val school = "https://beastacademy.com/school"

    @Test fun trustRequiresCanonicalHttpsOrigin() {
        assertTrue(BrowserNavigation.trusted(school))
        assertTrue(BrowserNavigation.trusted("https://BEASTACADEMY.com:443/"))
        for (url in listOf(null, "bad url", "file:///school", "http://beastacademy.com/",
            "https://beastacademy.com:444/", "https://beastacademy.com.example.org/",
            "https://other.example@beastacademy.com/", "https://example.com/")) {
            assertFalse(url, BrowserNavigation.trusted(url))
        }
    }

    @Test fun signInCanRedirectInAppWithoutBecomingASchoolPage() {
        val login = "https://login.artofproblemsolving.com/login"
        assertTrue(BrowserNavigation.openInApp(login))
        assertFalse(BrowserNavigation.trusted(login))
        assertFalse(BrowserNavigation.openInApp("https://login.artofproblemsolving.com.example.org"))
        val nav = BrowserNavigation()
        nav.committed("$school/classroom/3/3")
        nav.history("$school/signin-redirect/%2Fschool")
        nav.committed(login)
        assertEquals("$school/classroom/3/3", nav.restartUrl)
    }

    @Test fun studentSsoOnlyAllowsTheExactHttpsOriginForNavigation() {
        for (host in listOf("sso.beastacademy.com", "sso.aopsacademy.org")) {
            val sso = "https://$host"
            val url = "$sso/sso/set-session"
            assertTrue(BrowserNavigation.openInApp(url))
            assertFalse(BrowserNavigation.trusted(url))
            for (other in listOf("http://$host", "$sso:8443/", "$sso.example.org/",
                "https://other.beastacademy.com", "https://user@$host")) {
                assertFalse(other, BrowserNavigation.openInApp(other))
            }
            val nav = BrowserNavigation()
            nav.committed("$sso/school")
            assertEquals(school, nav.restartUrl)
        }
    }

    @Test fun onlyCommittedSchoolHistoryReplacesLastGoodLesson() {
        val nav = BrowserNavigation()
        nav.started()
        nav.history("$school/loading")
        assertEquals(school, nav.restartUrl)
        nav.committed("$school/classroom/3/3")
        assertEquals("$school/classroom/3/3", nav.restartUrl)
        val lesson = "$school/classroom/3/3/342/5"
        nav.history(lesson)
        nav.history("https://example.org/school")
        nav.history("https://beastacademy.com/login")
        nav.started()
        nav.failed()
        nav.committed("$school/broken")
        assertEquals(lesson, nav.restartUrl)
    }
}
