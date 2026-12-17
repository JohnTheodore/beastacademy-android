package com.example.beast_academy_apk

import java.net.URI

/** Only committed school pages and their same-document history can become restart targets. */
internal class BrowserNavigation {
    var restartUrl = "https://beastacademy.com/school"
        private set
    private var committed = false
    private var failed = false

    fun started() {
        committed = false
        failed = false
    }
    fun failed() {
        failed = true
        committed = false
    }
    fun committed(url: String?) {
        committed = !failed && trusted(url)
        history(url)
    }

    fun history(url: String?) {
        if (!committed || url == null || !trusted(url)) return
        val path = URI(url).rawPath
        if (path == "/school" || path.startsWith("/school/classroom/")) restartUrl = url
    }

    companion object {
        // Sign-in redirects cross origins. The login page gets no native bridge or recovery privileges.
        fun openInApp(url: String?) = when (httpsHost(url)) {
            "beastacademy.com", "login.artofproblemsolving.com",
            "sso.beastacademy.com", "sso.aopsacademy.org" -> true
            else -> false
        }

        fun trusted(url: String?): Boolean = httpsHost(url) == "beastacademy.com"

        fun httpsHost(url: String?): String? = runCatching {
            val uri = URI(url ?: return null)
            uri.host?.lowercase()?.takeIf {
                uri.scheme.equals("https", true) && uri.userInfo == null &&
                    (uri.port == -1 || uri.port == 443)
            }
        }.getOrNull()
    }
}
